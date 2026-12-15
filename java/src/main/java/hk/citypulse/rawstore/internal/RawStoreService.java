package hk.citypulse.rawstore.internal;

import hk.citypulse.rawstore.api.BundleLandingRequest;
import hk.citypulse.rawstore.api.BundleLandingResult;
import hk.citypulse.rawstore.api.ContentInspector;
import hk.citypulse.rawstore.api.LandingOutcome;
import hk.citypulse.rawstore.api.LandingRequest;
import hk.citypulse.rawstore.api.LandingResult;
import hk.citypulse.rawstore.api.QuarantineRequest;
import hk.citypulse.rawstore.api.QuarantineResult;
import hk.citypulse.rawstore.api.RawContent;
import hk.citypulse.rawstore.api.RawFileLanded;
import hk.citypulse.rawstore.api.RawFileQuarantined;
import hk.citypulse.rawstore.api.RawFileView;
import hk.citypulse.rawstore.api.RawIntegrityException;
import hk.citypulse.rawstore.api.RawMode;
import hk.citypulse.rawstore.api.RawStore;
import hk.citypulse.rawstore.api.RawTimelineAdjusted;
import hk.citypulse.rawstore.api.VersionKey;
import hk.citypulse.rawstore.internal.blob.BlobStore;
import hk.citypulse.rawstore.internal.bundle.BundleLander;
import hk.citypulse.rawstore.internal.codec.Codec;
import hk.citypulse.rawstore.internal.layout.KeyLayout;
import hk.citypulse.rawstore.internal.manifest.RawRepository;
import hk.citypulse.rawstore.internal.timeline.TimelineAction;
import hk.citypulse.rawstore.internal.timeline.TimelineDecider;
import hk.citypulse.rawstore.internal.timeline.VersionRow;
import hk.citypulse.shared.hash.Sha256;
import hk.citypulse.shared.id.Uuid7;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 原始层实现（D03）。
 * <p>
 * 写入顺序（D03 §10）：先写对象，再在同一事务里写清单和事件。事务失败时留下的孤儿对象由维护任务清理（以后实现）。
 */
@Service
class RawStoreService implements RawStore {

    private static final Logger log = LoggerFactory.getLogger(RawStoreService.class);

    private final RawRepository repo;
    private final BlobStore blobs;
    private final ApplicationEventPublisher events;
    private final BundleLander bundles;
    private final JsonMapper json = new JsonMapper();

    RawStoreService(RawRepository repo, BlobStore blobs, ApplicationEventPublisher events, BundleLander bundles) {
        this.repo = repo;
        this.blobs = blobs;
        this.events = events;
        this.bundles = bundles;
    }

    // ---------------------------------------------------------------- land

    @Override
    @Transactional
    public LandingResult land(LandingRequest req) {
        if (req.mode() == RawMode.ARCHIVE) {
            throw new IllegalArgumentException("存档包请用 landBundle（D03 §6）");
        }
        VersionKey key = req.key();
        Instant t = Times.micros(req.fetchedAt());
        String sha = Sha256.hex(req.content());
        String h = req.changeHash() != null ? req.changeHash() : sha;

        repo.lock(key);
        VersionRow previous = repo.findPrevious(key, t).orElse(null);
        VersionRow next = repo.findNext(key, t).orElse(null);
        boolean otherAtT = repo.otherContentSeenAt(key, t, h);
        TimelineAction action = TimelineDecider.decide(t, h, previous, next, otherAtT,
                p -> repo.confirmations(key, p.changeHash(), p.firstSeen(), p.lastSeen()));

        return switch (action) {
            case TimelineAction.Conflict c -> conflict(req, t, sha, h);
            case TimelineAction.Seen s -> {
                repo.extendLastSeen(s.previous().fileId(), t);
                repo.insertSighting(key, t, h, req.mode());
                yield new LandingResult(LandingOutcome.SEEN, s.previous().fileId(), sha);
            }
            case TimelineAction.Split s -> split(req, s, sha, h);
            case TimelineAction.Extend e -> {
                Instant oldFirst = e.next().firstSeen();
                repo.setFirstSeen(e.next().fileId(), t);
                repo.insertSighting(key, t, h, req.mode());
                events.publishEvent(new RawTimelineAdjusted(key.resourceId(), key.variant(), key.partitionKey(),
                        RawTimelineAdjusted.Kind.EXTENDED, t, oldFirst));
                yield new LandingResult(LandingOutcome.EXTENDED, e.next().fileId(), sha);
            }
            case TimelineAction.NewVersion n -> {
                UUID id = insertNew(req, t, sha, h, false);
                repo.insertSighting(key, t, h, req.mode());
                events.publishEvent(new RawFileLanded(id, key.resourceId(), key.variant(), key.partitionKey(),
                        req.mode(), t, sha));
                yield new LandingResult(LandingOutcome.NEW_VERSION, id, sha);
            }
        };
    }

    private LandingResult conflict(LandingRequest req, Instant t, String sha, String h) {
        VersionKey key = req.key();
        UUID id = insertNew(req, t, sha, h, true);
        log.warn("Same-instant conflict on {} at {}: kept existing version, stored new content as conflict {}",
                key, t, id);
        events.publishEvent(new RawFileQuarantined("timeline", "SAME_INSTANT_CONFLICT", id, key.resourceId(),
                req.sniffedType()));
        return new LandingResult(LandingOutcome.CONFLICT, id, sha);
    }

    private LandingResult split(LandingRequest req, TimelineAction.Split s, String sha, String h) {
        VersionKey key = req.key();
        VersionRow p = s.previous();
        Instant oldLast = p.lastSeen();

        repo.setLastSeen(p.fileId(), s.truncatedLastSeen());
        UUID v = insertNew(req, s.at(), sha, h, false);
        UUID resumed = Uuid7.next();
        repo.insertResumed(p.fileId(), resumed, s.resumedFirstSeen(), oldLast, s.resumedStartUncertain());
        repo.insertSighting(key, s.at(), h, req.mode());

        events.publishEvent(new RawFileLanded(v, key.resourceId(), key.variant(), key.partitionKey(),
                req.mode(), s.at(), sha));
        RawFileView r = repo.view(resumed).orElseThrow();
        events.publishEvent(new RawFileLanded(r.fileId(), key.resourceId(), key.variant(), key.partitionKey(),
                r.mode(), r.versionTime(), r.sha256()));
        events.publishEvent(new RawTimelineAdjusted(key.resourceId(), key.variant(), key.partitionKey(),
                RawTimelineAdjusted.Kind.SPLIT, s.at(), oldLast));
        log.info("Split {} at {}: {} -> {} + {} + {}", key, s.at(), p.fileId(), p.fileId(), v, resumed);
        return new LandingResult(LandingOutcome.SPLIT, v, sha);
    }

    private UUID insertNew(LandingRequest req, Instant t, String sha, String h, boolean conflict) {
        UUID blob = ensureBlob(req, sha);
        UUID id = Uuid7.next();
        repo.insertFile(new RawRepository.NewFile(id, req.key(), t, sha, h, blob, req.mode(),
                Times.micros(req.fetchedAt()), Times.micros(req.publishedAt()), req.requestUrl(), req.finalUrl(),
                req.httpStatus(), json.writeValueAsString(req.headers() == null ? Map.of() : req.headers()),
                hasBom(req.content()), req.sniffedType(), conflict, req.configRevision()));
        return id;
    }

    /** 同一资源里相同内容只存一份（D03 §4.8）。 */
    private UUID ensureBlob(LandingRequest req, String sha) {
        String resourceId = req.key().resourceId();
        Optional<UUID> existing = repo.findBlobId(resourceId, sha);
        if (existing.isPresent()) {
            return existing.get();
        }
        Codec codec = Codec.forFormat(req.format());
        byte[] stored = codec.encode(req.content());
        String storageKey = KeyLayout.raw(req.datasetId(), req.key(), req.fetchedAt(), sha, req.format(), codec);
        blobs.put(storageKey, stored);
        return repo.insertBlobIfAbsent(Uuid7.next(), resourceId, sha, storageKey, req.content().length,
                        stored.length, codec, req.format())
                .orElseGet(() -> repo.findBlobId(resourceId, sha).orElseThrow());
    }

    private static boolean hasBom(byte[] b) {
        return b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF;
    }

    // ---------------------------------------------------------------- sighting / quarantine

    @Override
    @Transactional
    public void recordSighting(VersionKey key, Instant seenAt, RawMode mode) {
        Instant t = Times.micros(seenAt);
        repo.lock(key);
        Optional<VersionRow> latest = repo.findLatest(key);
        if (latest.isEmpty()) {
            log.debug("304 for {} but no version yet; ignored", key);
            return;
        }
        VersionRow v = latest.get();
        if (t.isBefore(v.firstSeen()) || repo.otherContentSeenAt(key, t, v.changeHash())) {
            return;
        }
        repo.extendLastSeen(v.fileId(), t);
        repo.insertSighting(key, t, v.changeHash(), mode);
    }

    @Override
    @Transactional
    public QuarantineResult quarantine(QuarantineRequest original) {
        QuarantineRequest req = new QuarantineRequest(original.resourceId(), original.datasetId(), original.reason(),
                original.sniffedType(), original.content(), Times.micros(original.fetchedAt()),
                original.requestUrl(), original.httpStatus());
        String sha = Sha256.hex(req.content());
        String storageKey = KeyLayout.quarantine(req.datasetId(), req.resourceId(), req.fetchedAt(), sha,
                req.sniffedType());
        blobs.put(storageKey, Codec.ZSTD.encode(req.content()));
        UUID id = Uuid7.next();
        repo.insertQuarantine(id, req, sha, storageKey);
        events.publishEvent(new RawFileQuarantined("ingest", req.reason(), id, req.resourceId(), req.sniffedType()));
        log.warn("Quarantined content of {} ({}): {}", req.resourceId(), req.reason(), storageKey);
        return new QuarantineResult(id, sha);
    }

    // ---------------------------------------------------------------- 存档包（D03 §6）

    /** 不加 {@code @Transactional}：由 {@link BundleLander} 分批提交（每批一个事务）。 */
    @Override
    public BundleLandingResult landBundle(BundleLandingRequest request, ContentInspector inspector) {
        return bundles.land(request, inspector);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasCompleteBundle(String resourceId, String period, String bundleTimestamp) {
        return repo.hasCompleteBundle(resourceId, period, bundleTimestamp);
    }

    @Override
    @Transactional(readOnly = true)
    public void forEachNewMember(UUID bundleId, Consumer<RawContent> consumer) {
        bundles.forEachNewMember(bundleId, consumer);
    }

    // ---------------------------------------------------------------- 读取

    @Override
    @Transactional(readOnly = true)
    public RawContent open(UUID fileId) {
        RawRepository.OpenTarget o = repo.openTarget(fileId)
                .orElseThrow(() -> new NoSuchElementException("raw.file 不存在: " + fileId));
        if ("bundle_member".equals(o.locationKind())) {
            return bundles.openMember(o);
        }
        if (!blobs.exists(o.storageKey())) {
            throw new RawIntegrityException("对象缺失: " + o.storageKey());
        }
        byte[] bytes = Codec.fromDb(o.codec()).decode(blobs.get(o.storageKey()), o.sizeOriginal());
        if (!Sha256.hex(bytes).equals(o.view().sha256())) {
            throw new RawIntegrityException("sha256 不一致: " + o.storageKey());
        }
        return new RawContent(o.view(), bytes);
    }

    @Override
    @Transactional(readOnly = true)
    public List<RawFileView> versions(VersionKey key, Instant from, Instant to) {
        Instant f = Times.micros(from);
        Instant t = Times.micros(to);
        if (!f.isBefore(t)) {
            return List.of();   // [from, to) 为空区间（RV03 #5.1）
        }
        return repo.versions(key, f, t);
    }
}
