package hk.citypulse.rawstore.internal.bundle;

import hk.citypulse.rawstore.api.BundleCounts;
import hk.citypulse.rawstore.api.BundleLandingRequest;
import hk.citypulse.rawstore.api.BundleLandingResult;
import hk.citypulse.rawstore.api.ContentInspector;
import hk.citypulse.rawstore.api.RawBundleLanded;
import hk.citypulse.rawstore.api.RawContent;
import hk.citypulse.rawstore.api.RawIntegrityException;
import hk.citypulse.rawstore.api.VersionKey;
import hk.citypulse.rawstore.internal.blob.BlobStore;
import hk.citypulse.rawstore.internal.bundle.MemberClassifier.Kind;
import hk.citypulse.rawstore.internal.bundle.MemberClassifier.Member;
import hk.citypulse.rawstore.internal.codec.Codec;
import hk.citypulse.rawstore.internal.layout.KeyLayout;
import hk.citypulse.rawstore.internal.manifest.RawRepository;
import hk.citypulse.rawstore.internal.manifest.RawRepository.BundleRow;
import hk.citypulse.rawstore.internal.timeline.TimelineAction;
import hk.citypulse.rawstore.internal.timeline.TimelineDecider;
import hk.citypulse.rawstore.internal.timeline.VersionRow;
import hk.citypulse.shared.hash.Sha256;
import hk.citypulse.shared.id.Uuid7;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 存档包落地（D03 §6.1）。分批提交，每批一个事务；断点记在 {@code raw.bundle.last_committed_seq}。
 * 一次只解压一个成员，整包只以文件形式打开（{@link ZipFile} 随机读取），不读进内存。
 */
@Component
public class BundleLander {

    private static final Logger log = LoggerFactory.getLogger(BundleLander.class);

    private final RawRepository repo;
    private final BlobStore blobs;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate tx;
    private final int batchSize;

    public BundleLander(RawRepository repo, BlobStore blobs, ApplicationEventPublisher events,
                        PlatformTransactionManager txManager, hk.citypulse.rawstore.internal.RawstoreProperties props) {
        this.repo = repo;
        this.blobs = blobs;
        this.events = events;
        this.tx = new TransactionTemplate(txManager);
        this.batchSize = props.bundleBatchSize();
    }

    // ---------------------------------------------------------------- 落地

    public BundleLandingResult land(BundleLandingRequest req, ContentInspector inspector) {
        String sha = Sha256.hex(req.file());
        String resourceId = req.key().resourceId();
        BundleRow bundle = repo.findBundle(resourceId, sha).orElse(null);
        if (bundle != null && bundle.complete()) {
            log.info("Bundle {} {} of {} already complete; skipped", req.period(), req.bundleTimestamp(), resourceId);
            return new BundleLandingResult(bundle.bundleId(), sha, true, bundle.counts());
        }
        if (bundle == null) {
            bundle = register(req, sha);
        } else {
            log.info("Resuming bundle {} of {} from seq {}", bundle.bundleId(), resourceId, bundle.lastCommittedSeq());
        }

        try (ZipHandle z = openZip(bundle.storageKey())) {
            List<Member> data = new ArrayList<>();
            List<Member> others = new ArrayList<>();
            for (Enumeration<? extends ZipEntry> e = z.zip().entries(); e.hasMoreElements(); ) {
                Member m = MemberClassifier.classify(e.nextElement().getName(), req.expectedFilenames());
                if (m != null) {
                    (m.kind() == Kind.DATA ? data : others).add(m);
                }
            }
            data.sort(MemberClassifier.ORDER);

            final BundleRow b = bundle;
            for (int from = b.lastCommittedSeq(); from < data.size(); from += batchSize) {
                final int start = from;
                final int end = Math.min(from + batchSize, data.size());
                tx.executeWithoutResult(s -> landBatch(req, b, z.zip(), data.subList(start, end), start, end, inspector));
            }
            Instant timeFrom = data.isEmpty() ? null : data.getFirst().archivedAt();
            Instant timeTo = data.isEmpty() ? null : data.getLast().archivedAt();
            BundleRow done = tx.execute(s -> complete(req, b, z.zip(), others, data.size(), timeFrom, timeTo));
            log.info("Bundle {} {} of {} landed: {}", req.period(), req.bundleTimestamp(), resourceId, done.counts());
            return new BundleLandingResult(done.bundleId(), sha, false, done.counts());
        }
    }

    /** 整包存为 Blob（不再压缩，D03 §8.3），登记 raw.bundle(status = landing)。 */
    private BundleRow register(BundleLandingRequest req, String sha) {
        String resourceId = req.key().resourceId();
        long size;
        try {
            size = Files.size(req.file());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String key = KeyLayout.bundle(req.datasetId(), resourceId, req.period(), req.bundleTimestamp(), sha);
        UUID existingBlob = repo.findBlobId(resourceId, sha).orElse(null);
        if (existingBlob == null) {
            blobs.put(key, req.file(), sha);
        }
        return tx.execute(s -> {
            UUID blobId = existingBlob != null ? existingBlob
                    : repo.insertBlobIfAbsent(Uuid7.next(), resourceId, sha, key, size, size, Codec.NONE, "zip")
                            .orElseGet(() -> repo.findBlobId(resourceId, sha).orElseThrow());
            repo.insertBundleIfAbsent(Uuid7.next(), req.key(), sha, req.period(), req.bundleTimestamp(), blobId, size,
                    micros(req.fetchedAt()), req.requestUrl(), req.configRevision());
            return repo.findBundle(resourceId, sha).orElseThrow();
        });
    }

    private void landBatch(BundleLandingRequest req, BundleRow b, ZipFile zip, List<Member> batch, int start, int end,
                           ContentInspector inspector) {
        Acc acc = new Acc();
        VersionKey key = req.key();
        for (Member m : batch) {
            byte[] bytes = read(zip, m.path());
            String sha = Sha256.hex(bytes);
            acc.dataFiles++;
            ContentInspector.Inspection in = inspector.inspect(bytes);
            if (!in.valid()) {
                repo.insertMember(b.bundleId(), m.path(), "invalid", m.archivedAt(), sha, (long) bytes.length, null,
                        in.reason());
                acc.invalid++;
                continue;
            }
            landMember(req, b, key, m, bytes, sha, in.changeHash() != null ? in.changeHash() : sha, acc);
        }
        if (!repo.addBundleProgress(b.bundleId(), start, end, acc.counts(), acc.affectedFrom, acc.affectedTo)) {
            throw new IllegalStateException("bundle " + b.bundleId() + " 的断点已被其他进程推进（期望 " + start + "）");
        }
    }

    /** 按 D03 §4.2 落地一个数据成员。存档成员不记 raw.sighting（D03 §5.7）。 */
    private void landMember(BundleLandingRequest req, BundleRow b, VersionKey key, Member m, byte[] bytes, String sha,
                            String h, Acc acc) {
        Instant t = micros(m.archivedAt());
        repo.lock(key);
        VersionRow previous = repo.findPrevious(key, t).orElse(null);
        VersionRow next = repo.findNext(key, t).orElse(null);
        boolean otherAtT = repo.otherContentSeenAt(key, t, h);
        TimelineAction action = TimelineDecider.decide(t, h, previous, next, otherAtT,
                p -> repo.confirmations(key, p.changeHash(), p.firstSeen(), p.lastSeen()));
        switch (action) {
            case TimelineAction.Conflict c -> {
                insertFile(req, b, key, m, t, bytes, sha, h, true);
                acc.conflict++;
                log.warn("Same-instant conflict on {} at {} from bundle member {}", key, t, m.path());
            }
            case TimelineAction.Seen s -> {
                repo.extendLastSeen(s.previous().fileId(), t);
                acc.seen++;
            }
            case TimelineAction.Split s -> {
                Instant oldLast = s.previous().lastSeen();
                repo.setLastSeen(s.previous().fileId(), s.truncatedLastSeen());
                UUID v = insertFile(req, b, key, m, t, bytes, sha, h, false);
                repo.insertResumed(s.previous().fileId(), Uuid7.next(), s.resumedFirstSeen(), oldLast,
                        s.resumedStartUncertain());
                repo.insertMember(b.bundleId(), m.path(), "data", t, sha, (long) bytes.length, v, null);
                acc.split++;
                acc.affect(s.truncatedLastSeen(), oldLast);
            }
            case TimelineAction.Extend e -> {
                Instant oldFirst = e.next().firstSeen();
                repo.setFirstSeen(e.next().fileId(), t);
                acc.extended++;
                acc.affect(t, oldFirst);
            }
            case TimelineAction.NewVersion n -> {
                UUID v = insertFile(req, b, key, m, t, bytes, sha, h, false);
                repo.insertMember(b.bundleId(), m.path(), "data", t, sha, (long) bytes.length, v, null);
                acc.newVersions++;
                acc.affect(t, t);
            }
        }
    }

    private UUID insertFile(BundleLandingRequest req, BundleRow b, VersionKey key, Member m, Instant t, byte[] bytes,
                            String sha, String h, boolean conflict) {
        UUID id = Uuid7.next();
        repo.insertBundleFile(id, key, t, sha, h, b.bundleId(), m.path(), micros(req.fetchedAt()), req.requestUrl(),
                hasBom(bytes), conflict, req.configRevision());
        return id;
    }

    /** 最后一个事务：登记字典 / 无法识别的成员，标记 complete，发一个 RawBundleLanded。 */
    private BundleRow complete(BundleLandingRequest req, BundleRow b, ZipFile zip, List<Member> others, int dataCount,
                               Instant timeFrom, Instant timeTo) {
        Acc acc = new Acc();
        for (Member m : others) {
            byte[] bytes = read(zip, m.path());
            String kind = m.kind() == Kind.DICTIONARY ? "dictionary" : "unknown";
            repo.insertMember(b.bundleId(), m.path(), kind, m.archivedAt(), Sha256.hex(bytes), (long) bytes.length,
                    null, null);
            if (m.kind() == Kind.DICTIONARY) {
                acc.dictionary++;
            } else {
                acc.unknown++;
                log.warn("Unknown member in bundle {} of {}: {}", req.bundleTimestamp(), req.key().resourceId(),
                        m.path());
            }
        }
        if (!repo.addBundleProgress(b.bundleId(), dataCount, dataCount, acc.counts(), null, null)
                || !repo.completeBundle(b.bundleId(), timeFrom, timeTo)) {
            throw new IllegalStateException("bundle " + b.bundleId() + " 无法标记完成（断点不一致）");
        }
        BundleRow done = repo.findBundle(b.bundleId()).orElseThrow();
        VersionKey key = req.key();
        events.publishEvent(new RawBundleLanded(done.bundleId(), key.resourceId(), key.variant(), key.partitionKey(),
                done.period(), done.bundleTimestamp(), done.counts(), timeFrom, timeTo, done.affectedFrom(),
                done.affectedTo()));
        return done;
    }

    // ---------------------------------------------------------------- 读取

    public void forEachNewMember(UUID bundleId, Consumer<RawContent> consumer) {
        BundleRow b = repo.findBundle(bundleId)
                .orElseThrow(() -> new java.util.NoSuchElementException("raw.bundle 不存在: " + bundleId));
        List<RawRepository.NewMember> members = repo.newMembers(bundleId);
        if (members.isEmpty()) {
            return;
        }
        try (ZipHandle z = openZip(b.storageKey())) {
            for (RawRepository.NewMember nm : members) {
                RawRepository.OpenTarget o = repo.openTarget(nm.fileId()).orElseThrow();
                consumer.accept(new RawContent(o.view(), verified(read(z.zip(), nm.memberPath()), o)));
            }
        }
    }

    public RawContent openMember(RawRepository.OpenTarget o) {
        try (ZipHandle z = openZip(o.storageKey())) {
            return new RawContent(o.view(), verified(read(z.zip(), o.memberPath()), o));
        }
    }

    private static byte[] verified(byte[] bytes, RawRepository.OpenTarget o) {
        if (!Sha256.hex(bytes).equals(o.view().sha256())) {
            throw new RawIntegrityException("sha256 不一致: " + o.storageKey() + " ! " + o.memberPath());
        }
        return bytes;
    }

    // ---------------------------------------------------------------- 工具

    private ZipHandle openZip(String storageKey) {
        try {
            Optional<Path> local = blobs.localPath(storageKey);
            if (local.isPresent()) {
                return new ZipHandle(new ZipFile(local.get().toFile()), null);
            }
            if (!blobs.exists(storageKey)) {
                throw new RawIntegrityException("对象缺失: " + storageKey);
            }
            Path tmp = Files.createTempFile("citypulse-bundle-", ".zip");
            blobs.copyTo(storageKey, tmp);
            return new ZipHandle(new ZipFile(tmp.toFile()), tmp);
        } catch (IOException e) {
            throw new UncheckedIOException("无法打开存档包: " + storageKey, e);
        }
    }

    private static byte[] read(ZipFile zip, String path) {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null) {
            throw new RawIntegrityException("包内成员不存在: " + path);
        }
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("解压失败: " + path, e);
        }
    }

    private static Instant micros(Instant t) {
        return t == null ? null : t.truncatedTo(ChronoUnit.MICROS);
    }

    private static boolean hasBom(byte[] b) {
        return b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF;
    }

    private record ZipHandle(ZipFile zip, Path tempFile) implements AutoCloseable {
        @Override
        public void close() {
            try {
                zip.close();
                if (tempFile != null) {
                    Files.deleteIfExists(tempFile);
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    /** 一批的计数和受影响区间。 */
    private static final class Acc {
        int dataFiles, newVersions, extended, split, conflict, seen, invalid, dictionary, unknown;
        Instant affectedFrom, affectedTo;

        void affect(Instant from, Instant to) {
            if (affectedFrom == null || from.isBefore(affectedFrom)) {
                affectedFrom = from;
            }
            if (affectedTo == null || to.isAfter(affectedTo)) {
                affectedTo = to;
            }
        }

        BundleCounts counts() {
            return new BundleCounts(dataFiles, newVersions, extended, split, conflict, seen, invalid, dictionary,
                    unknown);
        }
    }
}
