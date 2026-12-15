package hk.citypulse.rawstore.internal.manifest;

import hk.citypulse.rawstore.api.BundleCounts;
import hk.citypulse.rawstore.api.QuarantineRequest;
import hk.citypulse.rawstore.api.RawFileView;
import hk.citypulse.rawstore.api.RawMode;
import hk.citypulse.rawstore.api.VersionKey;
import hk.citypulse.rawstore.internal.codec.Codec;
import hk.citypulse.rawstore.internal.timeline.VersionRow;
import hk.citypulse.shared.hash.Sha256;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * raw.* 表访问（D03 §5）。只有 rawstore 写这些表（D00 §5.4）。调用方负责事务。
 */
@Repository
public class RawRepository {

    private static final String KEY = "resource_id = :r and variant = :v and partition_key = :p";
    /** 时间线上的版本：不含 redundant 和 conflict（D03 §4.1）。 */
    private static final String ON_TIMELINE = KEY + " and not redundant and not conflict";
    private static final String VERSION_COLS = "file_id, change_hash, first_seen_at, last_seen_at";

    private final JdbcClient jdbc;

    public RawRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    // ---------------------------------------------------------------- 锁与时间线查询

    /** 同一版本键的落地串行（D03 §4.6）。事务结束时自动释放。 */
    public void lock(VersionKey key) {
        long k = Sha256.leadingLong(key.resourceId() + "|" + key.variant() + "|" + key.partitionKey());
        jdbc.sql("select pg_advisory_xact_lock(:k)").param("k", k).query(rs -> { });
    }

    public Optional<VersionRow> findPrevious(VersionKey key, Instant t) {
        return keyed("select " + VERSION_COLS + " from raw.file where " + ON_TIMELINE
                + " and first_seen_at <= :t order by first_seen_at desc, file_id desc limit 1", key)
                .param("t", odt(t))
                .query(RawRepository::versionRow)
                .optional();
    }

    public Optional<VersionRow> findNext(VersionKey key, Instant t) {
        return keyed("select " + VERSION_COLS + " from raw.file where " + ON_TIMELINE
                + " and first_seen_at > :t order by first_seen_at, file_id limit 1", key)
                .param("t", odt(t))
                .query(RawRepository::versionRow)
                .optional();
    }

    public Optional<VersionRow> findLatest(VersionKey key) {
        return keyed("select " + VERSION_COLS + " from raw.file where " + ON_TIMELINE
                + " order by first_seen_at desc, file_id desc limit 1", key)
                .query(RawRepository::versionRow)
                .optional();
    }

    public boolean otherContentSeenAt(VersionKey key, Instant t, String changeHash) {
        return keyed("select exists (select 1 from raw.sighting where " + KEY
                + " and seen_at = :t and change_hash <> :h)", key)
                .param("t", odt(t))
                .param("h", changeHash)
                .query(Boolean.class)
                .single();
    }

    /** 某内容在 [from, to] 内的确认时间（D03 §4.5 拆分用）。 */
    public List<Instant> confirmations(VersionKey key, String changeHash, Instant from, Instant to) {
        return keyed("select seen_at from raw.sighting where " + KEY
                + " and change_hash = :h and seen_at between :from and :to order by seen_at", key)
                .param("h", changeHash)
                .param("from", odt(from))
                .param("to", odt(to))
                .query((rs, i) -> ts(rs, "seen_at"))
                .list();
    }

    public List<RawFileView> versions(VersionKey key, Instant from, Instant to) {
        return keyed("""
                        select * from (
                            select f.*, lead(first_seen_at) over (order by first_seen_at, file_id) as next_first
                            from raw.file f where %s
                        ) x
                        where first_seen_at < :to and (next_first is null or next_first > :from)
                        order by first_seen_at, file_id""".formatted(ON_TIMELINE), key)
                .param("from", odt(from))
                .param("to", odt(to))
                .query(RawRepository::mapView)
                .list();
    }

    // ---------------------------------------------------------------- 时间线更新

    public void extendLastSeen(UUID fileId, Instant t) {
        jdbc.sql("update raw.file set last_seen_at = greatest(last_seen_at, :t) where file_id = :id")
                .param("t", odt(t)).param("id", fileId).update();
    }

    public void setLastSeen(UUID fileId, Instant t) {
        jdbc.sql("update raw.file set last_seen_at = :t where file_id = :id")
                .param("t", odt(t)).param("id", fileId).update();
    }

    public void setFirstSeen(UUID fileId, Instant t) {
        jdbc.sql("update raw.file set first_seen_at = :t where file_id = :id")
                .param("t", odt(t)).param("id", fileId).update();
    }

    public void insertSighting(VersionKey key, Instant t, String changeHash, RawMode mode) {
        keyed("""
                        insert into raw.sighting (resource_id, variant, partition_key, seen_at, change_hash, mode)
                        values (:r, :v, :p, :t, :h, :m)
                        on conflict do nothing""", key)
                .param("t", odt(t))
                .param("h", changeHash)
                .param("m", db(mode))
                .update();
    }

    // ---------------------------------------------------------------- blob

    public Optional<UUID> findBlobId(String resourceId, String sha256) {
        return jdbc.sql("select blob_id from raw.blob where resource_id = :r and sha256 = :s")
                .param("r", resourceId).param("s", sha256)
                .query(UUID.class)
                .optional();
    }

    /** 同一资源同一内容已登记时返回 empty（并发写入时由调用方再查一次）。 */
    public Optional<UUID> insertBlobIfAbsent(UUID blobId, String resourceId, String sha256, String storageKey,
                                             long sizeOriginal, long sizeStored, Codec codec, String mediaType) {
        return jdbc.sql("""
                        insert into raw.blob (blob_id, resource_id, sha256, storage_key, size_original, size_stored, codec, media_type)
                        values (:id, :r, :s, :k, :so, :ss, :c, :mt)
                        on conflict (resource_id, sha256) do nothing
                        returning blob_id""")
                .param("id", blobId).param("r", resourceId).param("s", sha256).param("k", storageKey)
                .param("so", sizeOriginal).param("ss", sizeStored).param("c", codec.dbValue()).param("mt", mediaType)
                .query(UUID.class)
                .optional();
    }

    // ---------------------------------------------------------------- file

    public void insertFile(NewFile f) {
        keyed("""
                        insert into raw.file (file_id, resource_id, variant, partition_key, version_time, sha256, change_hash,
                                              location_kind, blob_id, mode, fetched_at, published_at, request_url, final_url,
                                              http_status, headers, bom, sniffed_type, first_seen_at, last_seen_at,
                                              conflict, config_revision)
                        values (:id, :r, :v, :p, :t, :sha, :h, 'blob', :blob, :m, :fetched, :published, :req, :fin,
                                :status, cast(:headers as jsonb), :bom, :sniffed, :t, :t, :conflict, :rev)""", f.key())
                .param("id", f.fileId())
                .param("t", odt(f.at()))
                .param("sha", f.sha256())
                .param("h", f.changeHash())
                .param("blob", f.blobId())
                .param("m", db(f.mode()))
                .param("fetched", odt(f.fetchedAt()))
                .param("published", odt(f.publishedAt()))
                .param("req", f.requestUrl())
                .param("fin", f.finalUrl())
                .param("status", f.httpStatus())
                .param("headers", f.headersJson())
                .param("bom", f.bom())
                .param("sniffed", f.sniffedType())
                .param("conflict", f.conflict())
                .param("rev", f.configRevision())
                .update();
    }

    /** 拆分时为原版本的内容重建一个版本 p′：继承抓取元信息和 Blob（D03 §4.5）。 */
    public void insertResumed(UUID sourceFileId, UUID newFileId, Instant first, Instant last, boolean startUncertain) {
        jdbc.sql("""
                        insert into raw.file (file_id, resource_id, variant, partition_key, version_time, sha256, change_hash,
                                              location_kind, blob_id, bundle_id, member_path, mode, fetched_at, archived_at,
                                              published_at, request_url, final_url, http_status, headers, bom, sniffed_type,
                                              first_seen_at, last_seen_at, start_uncertain, derived_from, config_revision)
                        select :id, resource_id, variant, partition_key, :first, sha256, change_hash,
                               location_kind, blob_id, bundle_id, member_path, mode, fetched_at, archived_at,
                               published_at, request_url, final_url, http_status, headers, bom, sniffed_type,
                               :first, :last, :uncertain, file_id, config_revision
                        from raw.file where file_id = :src""")
                .param("id", newFileId)
                .param("first", odt(first))
                .param("last", odt(last))
                .param("uncertain", startUncertain)
                .param("src", sourceFileId)
                .update();
    }

    public Optional<RawFileView> view(UUID fileId) {
        return jdbc.sql("select * from raw.file where file_id = :id")
                .param("id", fileId)
                .query(RawRepository::mapView)
                .optional();
    }

    /** 单文件版本：Blob 的 key；包内成员：整包 Blob 的 key + member_path。 */
    public Optional<OpenTarget> openTarget(UUID fileId) {
        return jdbc.sql("""
                        select f.*, coalesce(b.storage_key, bb.storage_key) as target_key, b.codec, b.size_original
                        from raw.file f
                        left join raw.blob b on b.blob_id = f.blob_id
                        left join raw.bundle bd on bd.bundle_id = f.bundle_id
                        left join raw.blob bb on bb.blob_id = bd.blob_id
                        where f.file_id = :id""")
                .param("id", fileId)
                .query((rs, i) -> new OpenTarget(mapView(rs, i), rs.getString("location_kind"),
                        rs.getString("target_key"), rs.getString("codec"), rs.getLong("size_original"),
                        rs.getString("member_path")))
                .optional();
    }

    // ---------------------------------------------------------------- 存档包（D03 §5.3、§5.4、§6）

    public Optional<String> blobStorageKey(UUID blobId) {
        return jdbc.sql("select storage_key from raw.blob where blob_id = :id").param("id", blobId)
                .query(String.class).optional();
    }

    public void insertBundleIfAbsent(UUID bundleId, VersionKey key, String sha256, String period, String timestamp,
                                     UUID blobId, long size, Instant fetchedAt, String requestUrl, String configRevision) {
        keyed("""
                        insert into raw.bundle (bundle_id, resource_id, variant, partition_key, sha256, period,
                                                bundle_timestamp, blob_id, size, fetched_at, request_url, status,
                                                config_revision)
                        values (:id, :r, :v, :p, :sha, :period, :ts, :blob, :size, :fetched, :req, 'landing', :rev)
                        on conflict (resource_id, sha256) do nothing""", key)
                .param("id", bundleId).param("sha", sha256).param("period", period).param("ts", timestamp)
                .param("blob", blobId).param("size", size).param("fetched", odt(fetchedAt))
                .param("req", requestUrl).param("rev", configRevision)
                .update();
    }

    public Optional<BundleRow> findBundle(String resourceId, String sha256) {
        return jdbc.sql("""
                        select bd.*, b.storage_key from raw.bundle bd join raw.blob b on b.blob_id = bd.blob_id
                        where bd.resource_id = :r and bd.sha256 = :sha""")
                .param("r", resourceId).param("sha", sha256)
                .query(RawRepository::bundleRow)
                .optional();
    }

    public Optional<BundleRow> findBundle(UUID bundleId) {
        return jdbc.sql("""
                        select bd.*, b.storage_key from raw.bundle bd join raw.blob b on b.blob_id = bd.blob_id
                        where bd.bundle_id = :id""")
                .param("id", bundleId)
                .query(RawRepository::bundleRow)
                .optional();
    }

    public boolean hasCompleteBundle(String resourceId, String period, String timestamp) {
        return jdbc.sql("""
                        select exists (select 1 from raw.bundle where resource_id = :r and period = :p
                                          and bundle_timestamp = :ts and status = 'complete')""")
                .param("r", resourceId).param("p", period).param("ts", timestamp)
                .query(Boolean.class).single();
    }

    /** 提交一批：累加计数和受影响区间，推进断点。{@code expectedSeq} 不符（被别的进程推进过）时返回 false。 */
    public boolean addBundleProgress(UUID bundleId, int expectedSeq, int newSeq, BundleCounts c,
                                     Instant affectedFrom, Instant affectedTo) {
        return jdbc.sql("""
                        update raw.bundle set
                            data_files = data_files + :df, new_versions = new_versions + :nv, extended = extended + :ex,
                            split = split + :sp, conflict = conflict + :cf, seen = seen + :sn, invalid = invalid + :inv,
                            dictionary = dictionary + :dic, unknown = unknown + :unk,
                            affected_from = least(affected_from, cast(:af as timestamptz)),
                            affected_to = greatest(affected_to, cast(:at as timestamptz)),
                            last_committed_seq = :seq
                        where bundle_id = :id and status = 'landing' and last_committed_seq = :expected""")
                .param("df", c.dataFiles()).param("nv", c.newVersions()).param("ex", c.extended())
                .param("sp", c.split()).param("cf", c.conflict()).param("sn", c.seen()).param("inv", c.invalid())
                .param("dic", c.dictionary()).param("unk", c.unknown())
                .param("af", odt(affectedFrom)).param("at", odt(affectedTo))
                .param("seq", newSeq).param("id", bundleId).param("expected", expectedSeq)
                .update() == 1;
    }

    public boolean completeBundle(UUID bundleId, Instant timeFrom, Instant timeTo) {
        return jdbc.sql("""
                        update raw.bundle set status = 'complete', time_from = :tf, time_to = :tt, completed_at = now()
                        where bundle_id = :id and status = 'landing'""")
                .param("tf", odt(timeFrom)).param("tt", odt(timeTo)).param("id", bundleId)
                .update() == 1;
    }

    public void insertMember(UUID bundleId, String path, String kind, Instant archivedAt, String sha256, Long size,
                             UUID fileId, String reason) {
        jdbc.sql("""
                        insert into raw.bundle_member (bundle_id, member_path, kind, archived_at, sha256, size, file_id, reason)
                        values (:b, :path, :kind, :at, :sha, :size, :file, :reason)
                        on conflict do nothing""")
                .param("b", bundleId).param("path", path).param("kind", kind).param("at", odt(archivedAt))
                .param("sha", sha256).param("size", size).param("file", fileId).param("reason", reason)
                .update();
    }

    /** 包内成员产生的版本：内容留在包里，不单独存 Blob（D03 §5.2 location_kind = bundle_member）。 */
    public void insertBundleFile(UUID fileId, VersionKey key, Instant at, String sha256, String changeHash,
                                 UUID bundleId, String memberPath, Instant fetchedAt, String requestUrl,
                                 boolean bom, boolean conflict, String configRevision) {
        keyed("""
                        insert into raw.file (file_id, resource_id, variant, partition_key, version_time, sha256, change_hash,
                                              location_kind, bundle_id, member_path, mode, fetched_at, archived_at,
                                              request_url, bom, first_seen_at, last_seen_at, conflict, config_revision)
                        values (:id, :r, :v, :p, :t, :sha, :h, 'bundle_member', :b, :path, 'archive', :fetched, :t,
                                :req, :bom, :t, :t, :conflict, :rev)""", key)
                .param("id", fileId).param("t", odt(at)).param("sha", sha256).param("h", changeHash)
                .param("b", bundleId).param("path", memberPath).param("fetched", odt(fetchedAt))
                .param("req", requestUrl).param("bom", bom).param("conflict", conflict).param("rev", configRevision)
                .update();
    }

    /** 包产生的新版本，按 (archived_at, member_path) 排序。 */
    public List<NewMember> newMembers(UUID bundleId) {
        return jdbc.sql("""
                        select bm.member_path, bm.file_id from raw.bundle_member bm
                        where bm.bundle_id = :b and bm.kind = 'data' and bm.file_id is not null
                        order by bm.archived_at, bm.member_path""")
                .param("b", bundleId)
                .query((rs, i) -> new NewMember(rs.getString("member_path"), rs.getObject("file_id", UUID.class)))
                .list();
    }

    private static BundleRow bundleRow(ResultSet rs, int rowNum) throws SQLException {
        return new BundleRow(
                rs.getObject("bundle_id", UUID.class),
                new VersionKey(rs.getString("resource_id"), rs.getString("variant"), rs.getString("partition_key")),
                rs.getString("sha256"),
                rs.getString("period"),
                rs.getString("bundle_timestamp"),
                rs.getString("storage_key"),
                rs.getString("status"),
                rs.getInt("last_committed_seq"),
                new BundleCounts(rs.getInt("data_files"), rs.getInt("new_versions"), rs.getInt("extended"),
                        rs.getInt("split"), rs.getInt("conflict"), rs.getInt("seen"), rs.getInt("invalid"),
                        rs.getInt("dictionary"), rs.getInt("unknown")),
                ts(rs, "time_from"), ts(rs, "time_to"), ts(rs, "affected_from"), ts(rs, "affected_to"));
    }

    // ---------------------------------------------------------------- quarantine

    public void insertQuarantine(UUID id, QuarantineRequest req, String sha256, String storageKey) {
        jdbc.sql("""
                        insert into raw.quarantine (quarantine_id, resource_id, reason, sniffed_type, storage_key, sha256,
                                                    size, request_url, http_status, fetched_at)
                        values (:id, :r, :reason, :sniffed, :k, :sha, :size, :req, :status, :fetched)""")
                .param("id", id)
                .param("r", req.resourceId())
                .param("reason", req.reason())
                .param("sniffed", req.sniffedType())
                .param("k", storageKey)
                .param("sha", sha256)
                .param("size", (long) req.content().length)
                .param("req", req.requestUrl())
                .param("status", req.httpStatus())
                .param("fetched", odt(req.fetchedAt()))
                .update();
    }

    // ---------------------------------------------------------------- 工具

    private JdbcClient.StatementSpec keyed(String sql, VersionKey key) {
        return jdbc.sql(sql)
                .param("r", key.resourceId())
                .param("v", key.variant())
                .param("p", key.partitionKey());
    }

    private static VersionRow versionRow(ResultSet rs, int rowNum) throws SQLException {
        return new VersionRow(rs.getObject("file_id", UUID.class), rs.getString("change_hash"),
                ts(rs, "first_seen_at"), ts(rs, "last_seen_at"));
    }

    private static RawFileView mapView(ResultSet rs, int rowNum) throws SQLException {
        return new RawFileView(
                rs.getObject("file_id", UUID.class),
                new VersionKey(rs.getString("resource_id"), rs.getString("variant"), rs.getString("partition_key")),
                rs.getString("sha256"),
                rs.getString("change_hash"),
                ts(rs, "version_time"),
                ts(rs, "first_seen_at"),
                ts(rs, "last_seen_at"),
                RawMode.valueOf(rs.getString("mode").toUpperCase(Locale.ROOT)),
                rs.getBoolean("start_uncertain"),
                rs.getObject("derived_from", UUID.class));
    }

    /** PostgreSQL JDBC 不直接支持 Instant，统一转成 UTC 的 OffsetDateTime。 */
    private static OffsetDateTime odt(Instant t) {
        return t == null ? null : OffsetDateTime.ofInstant(t, ZoneOffset.UTC);
    }

    private static Instant ts(ResultSet rs, String column) throws SQLException {
        OffsetDateTime o = rs.getObject(column, OffsetDateTime.class);
        return o == null ? null : o.toInstant();
    }

    private static String db(RawMode mode) {
        return mode.name().toLowerCase(Locale.ROOT);
    }

    /** 新建版本需要的字段。 */
    public record NewFile(
            UUID fileId,
            VersionKey key,
            Instant at,
            String sha256,
            String changeHash,
            UUID blobId,
            RawMode mode,
            Instant fetchedAt,
            Instant publishedAt,
            String requestUrl,
            String finalUrl,
            Integer httpStatus,
            String headersJson,
            boolean bom,
            String sniffedType,
            boolean conflict,
            String configRevision) {
    }

    /** @param memberPath 包内成员时有值，storageKey 是整包的 key */
    public record OpenTarget(RawFileView view, String locationKind, String storageKey, String codec, long sizeOriginal,
                             String memberPath) {
    }

    public record BundleRow(UUID bundleId, VersionKey key, String sha256, String period, String bundleTimestamp,
                            String storageKey, String status, int lastCommittedSeq, BundleCounts counts,
                            Instant timeFrom, Instant timeTo, Instant affectedFrom, Instant affectedTo) {

        public boolean complete() {
            return "complete".equals(status);
        }
    }

    public record NewMember(String memberPath, UUID fileId) {
    }
}
