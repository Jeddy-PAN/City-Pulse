package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.Classification;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.catalog.api.SourceConfig;
import hk.citypulse.ingest.api.BackfillReport;
import hk.citypulse.ingest.internal.ArchiveClient.Pkg;
import hk.citypulse.ingest.internal.support.ContentCheck;
import hk.citypulse.ingest.internal.support.ContentSniffer;
import hk.citypulse.rawstore.api.BundleCounts;
import hk.citypulse.rawstore.api.BundleLandingRequest;
import hk.citypulse.rawstore.api.BundleLandingResult;
import hk.citypulse.rawstore.api.ContentInspector;
import hk.citypulse.rawstore.api.RawStore;
import hk.citypulse.rawstore.api.VersionKey;
import hk.citypulse.shared.hash.Sha256;
import hk.citypulse.shared.time.Hkt;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 存档补数（D02 §9、P01 §3）：按天循环 + raw.bundle 断点，不用 Spring Batch（P01 §4.3）。
 * 同一个包（月包会被一个月里的每一天返回）只下载一次；已完成的包跳过。
 */
@Component
class Backfiller {

    private static final Logger log = LoggerFactory.getLogger(Backfiller.class);
    static final int MAX_DAYS = 366;

    private final CatalogQuery catalog;
    private final ArchiveClient archive;
    private final RawStore raw;
    private final TaskRepository repo;

    Backfiller(CatalogQuery catalog, ArchiveClient archive, RawStore raw, TaskRepository repo) {
        this.catalog = catalog;
        this.archive = archive;
        this.raw = raw;
        this.repo = repo;
    }

    static boolean archived(ResourceConfig r) {
        return r.classification().backfill() == Classification.Backfill.ARCHIVE && r.backfill() != null
                && r.backfill().via() != null && Recovery.fetchable(r);
    }

    BackfillReport backfill(String resourceId, LocalDate from, LocalDate to) {
        ResourceConfig r = catalog.resource(resourceId)
                .orElseThrow(() -> new IllegalArgumentException("未知资源: " + resourceId));
        if (!archived(r)) {
            throw new IllegalArgumentException("资源 " + resourceId + " 没有配置存档补数（backfill: archive）");
        }
        LocalDate today = LocalDate.now(Hkt.ZONE);
        if (from.isAfter(to) || !to.isBefore(today)) {
            throw new IllegalArgumentException("日期范围不合法：需要 from ≤ to < 今天（" + today + "）");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new IllegalArgumentException("一次最多补 " + MAX_DAYS + " 天（D02 §9.5：先补较短的范围）");
        }
        LocalDate earliest = r.backfill().earliest();
        LocalDate start = earliest != null && from.isBefore(earliest) ? earliest : from;
        SourceConfig source = catalog.source(r.backfill().via()).orElseThrow();
        VersionKey key = new VersionKey(r.id(), r.primaryVariant(), "");
        ContentInspector inspector = inspector(r);

        Set<Pkg> handled = new HashSet<>();
        List<String> failures = new ArrayList<>();
        int packages = 0;
        int skipped = 0;
        int emptyDays = 0;
        BundleCounts total = BundleCounts.ZERO;
        for (LocalDate d = start; !d.isAfter(to); d = d.plusDays(1)) {
            List<Pkg> pkgs;
            try {
                pkgs = archive.packages(source, r.url(), d);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                failures.add(d + ": interrupted");
                break;
            } catch (Exception e) {
                failures.add(d + ": " + e.getMessage());
                log.warn("Backfill {} {}: version list failed", resourceId, d, e);
                continue;
            }
            if (pkgs.isEmpty()) {
                emptyDays++;
            }
            for (Pkg pkg : pkgs) {
                if (!handled.add(pkg)) {
                    continue;
                }
                if (raw.hasCompleteBundle(r.id(), pkg.period(), pkg.timestamp())) {
                    skipped++;
                    continue;
                }
                Optional<BundleCounts> c = landOne(r, source, key, pkg, inspector, failures);
                if (c.isPresent()) {
                    packages++;
                    total = total.plus(c.get());
                }
            }
        }
        BackfillReport report = new BackfillReport(r.id(), start, to, packages, skipped, emptyDays,
                total.newVersions(), total.extended(), total.split(), total.conflict(), total.seen(),
                total.invalid(), failures);
        log.info("Backfill done: {}", report);
        return report;
    }

    private Optional<BundleCounts> landOne(ResourceConfig r, SourceConfig source, VersionKey key, Pkg pkg,
                                           ContentInspector inspector, List<String> failures) {
        Path tmp = null;
        try {
            tmp = Files.createTempFile("citypulse-archive-", ".zip");
            Instant fetchedAt = Instant.now().truncatedTo(ChronoUnit.MICROS);
            String url = archive.download(source, r.url(), pkg, tmp);
            BundleLandingResult result = raw.landBundle(new BundleLandingRequest(key, r.datasetId(), pkg.period(),
                    pkg.timestamp(), tmp, fetchedAt, url, Set.of(filenameOf(r.url())), catalog.configHash()), inspector);
            if (result.counts().newVersions() + result.counts().split() > 0) {
                repo.watermarkArchiveNewContent(key, fetchedAt);
            }
            return Optional.of(result.counts());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failures.add(pkg + ": interrupted");
        } catch (Exception e) {
            failures.add(pkg + ": " + e.getMessage());
            log.warn("Backfill {} {}: failed", r.id(), pkg, e);
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (java.io.IOException ignored) {
                    // 临时文件，删不掉无妨
                }
            }
        }
        return Optional.empty();
    }

    /** 存档成员的判断：change_hash = sha256（hash_scope 以后再做）；按 validators 判无效，例如只有表头的空 CSV。 */
    static ContentInspector inspector(ResourceConfig r) {
        return bytes -> {
            String sniffed = ContentSniffer.sniff(bytes);
            Optional<String> problem = ContentCheck.check(bytes, sniffed, r.format(), r.validators());
            return problem.map(ContentInspector.Inspection::invalid)
                    .orElseGet(() -> ContentInspector.Inspection.valid(Sha256.hex(bytes)));
        };
    }

    static String filenameOf(String url) {
        String u = url;
        int q = u.indexOf('?');
        if (q >= 0) {
            u = u.substring(0, q);
        }
        return u.substring(u.lastIndexOf('/') + 1);
    }
}
