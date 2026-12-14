package hk.citypulse.rawstore.internal.manifest;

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

    public Optional<OpenTarget> openTarget(UUID fileId) {
        return jdbc.sql("""
                        select f.*, b.storage_key, b.codec, b.size_original
                        from raw.file f left join raw.blob b on b.blob_id = f.blob_id
                        where f.file_id = :id""")
                .param("id", fileId)
                .query((rs, i) -> new OpenTarget(mapView(rs, i), rs.getString("location_kind"),
                        rs.getString("storage_key"), rs.getString("codec"), rs.getLong("size_original")))
                .optional();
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

    public record OpenTarget(RawFileView view, String locationKind, String storageKey, String codec, long sizeOriginal) {
    }
}
