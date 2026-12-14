package hk.citypulse.catalog.internal;

import hk.citypulse.catalog.api.Classification;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.catalog.internal.CatalogSnapshot.DatasetEntry;
import hk.citypulse.catalog.internal.CatalogSnapshot.ResourceEntry;
import hk.citypulse.catalog.internal.CatalogSnapshot.SourceEntry;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 把注册表快照同步进 catalog.* 表（D01 §6.2）：
 * 按内容哈希判断变化，只更新有变化的条目；YAML 里删掉的条目不物理删除，标为 retired。
 * 只有 catalog 模块写这些表（D00 §5.4）。
 */
@Repository
class CatalogRepository {

    private final JdbcClient jdbc;

    CatalogRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public SyncResult sync(CatalogSnapshot snapshot, String gitCommit) {
        long revision = jdbc.sql("""
                        insert into catalog.config_revision (git_commit, content_hash)
                        values (:commit, :hash)
                        returning revision_id""")
                .param("commit", gitCommit)
                .param("hash", snapshot.contentHash())
                .query(Long.class)
                .single();
        return new SyncResult(revision,
                syncSources(snapshot, revision),
                syncDatasets(snapshot, revision),
                syncResources(snapshot, revision));
    }

    // ---------------------------------------------------------------- source

    private SyncResult.Counts syncSources(CatalogSnapshot snapshot, long revision) {
        Map<String, Existing> existing = existing("select source_id, content_hash, cast(retired as text) from catalog.source");
        int ins = 0, upd = 0, same = 0, ret = 0;
        for (SourceEntry e : snapshot.sources()) {
            Existing ex = existing.remove(e.config().id());
            if (ex != null && ex.hash().equals(e.contentHash()) && "false".equals(ex.state())) {
                same++;
                continue;
            }
            jdbc.sql("""
                            insert into catalog.source (source_id, tls_profile, definition, content_hash, retired, revision_id, updated_at)
                            values (:id, :tls, cast(:definition as jsonb), :hash, false, :rev, now())
                            on conflict (source_id) do update set
                                tls_profile = excluded.tls_profile, definition = excluded.definition,
                                content_hash = excluded.content_hash, retired = false,
                                revision_id = excluded.revision_id, updated_at = now()""")
                    .param("id", e.config().id())
                    .param("tls", e.config().tlsProfile())
                    .param("definition", e.definitionJson())
                    .param("hash", e.contentHash())
                    .param("rev", revision)
                    .update();
            if (ex == null) {
                ins++;
            } else {
                upd++;
            }
        }
        for (var ex : existing.entrySet()) {
            if ("false".equals(ex.getValue().state())) {
                retire("update catalog.source set retired = true, revision_id = :rev, updated_at = now() where source_id = :id",
                        ex.getKey(), revision);
                ret++;
            }
        }
        return new SyncResult.Counts(ins, upd, same, ret);
    }

    // ---------------------------------------------------------------- dataset

    private SyncResult.Counts syncDatasets(CatalogSnapshot snapshot, long revision) {
        Map<String, Existing> existing = existing("select dataset_id, content_hash, status from catalog.dataset");
        int ins = 0, upd = 0, same = 0, ret = 0;
        for (DatasetEntry e : snapshot.datasets()) {
            Existing ex = existing.remove(e.id());
            if (ex != null && ex.hash().equals(e.contentHash()) && ex.state().equals(e.status())) {
                same++;
                continue;
            }
            jdbc.sql("""
                            insert into catalog.dataset (dataset_id, ckan_id, provider, title_en, status, definition, content_hash, revision_id, updated_at)
                            values (:id, :ckan, :provider, :title, :status, cast(:definition as jsonb), :hash, :rev, now())
                            on conflict (dataset_id) do update set
                                ckan_id = excluded.ckan_id, provider = excluded.provider, title_en = excluded.title_en,
                                status = excluded.status, definition = excluded.definition,
                                content_hash = excluded.content_hash, revision_id = excluded.revision_id, updated_at = now()""")
                    .param("id", e.id())
                    .param("ckan", e.ckanId())
                    .param("provider", e.provider())
                    .param("title", e.titleEn())
                    .param("status", e.status())
                    .param("definition", e.definitionJson())
                    .param("hash", e.contentHash())
                    .param("rev", revision)
                    .update();
            if (ex == null) {
                ins++;
            } else {
                upd++;
            }
        }
        for (var ex : existing.entrySet()) {
            if (!"retired".equals(ex.getValue().state())) {
                retire("update catalog.dataset set status = 'retired', revision_id = :rev, updated_at = now() where dataset_id = :id",
                        ex.getKey(), revision);
                ret++;
            }
        }
        return new SyncResult.Counts(ins, upd, same, ret);
    }

    // ---------------------------------------------------------------- resource

    private SyncResult.Counts syncResources(CatalogSnapshot snapshot, long revision) {
        Map<String, Existing> existing = existing("select resource_id, content_hash, cast(retired as text) from catalog.resource");
        int ins = 0, upd = 0, same = 0, ret = 0;
        for (ResourceEntry e : snapshot.resources()) {
            ResourceConfig r = e.config();
            Existing ex = existing.remove(r.id());
            if (ex != null && ex.hash().equals(e.contentHash()) && "false".equals(ex.state())) {
                same++;
                continue;
            }
            Classification c = r.classification();
            jdbc.sql("""
                            insert into catalog.resource (resource_id, dataset_id, source_id, shape, publication, access, backfill,
                                                          definition, content_hash, retired, revision_id, updated_at)
                            values (:id, :dataset, :source, :shape, :publication, :access, :backfill,
                                    cast(:definition as jsonb), :hash, false, :rev, now())
                            on conflict (resource_id) do update set
                                dataset_id = excluded.dataset_id, source_id = excluded.source_id,
                                shape = excluded.shape, publication = excluded.publication,
                                access = excluded.access, backfill = excluded.backfill,
                                definition = excluded.definition, content_hash = excluded.content_hash,
                                retired = false, revision_id = excluded.revision_id, updated_at = now()""")
                    .param("id", r.id())
                    .param("dataset", r.datasetId())
                    .param("source", r.sourceId())
                    .param("shape", lower(c.shape()))
                    .param("publication", lower(c.publication()))
                    .param("access", lower(c.access()))
                    .param("backfill", lower(c.backfill()))
                    .param("definition", e.definitionJson())
                    .param("hash", e.contentHash())
                    .param("rev", revision)
                    .update();
            if (ex == null) {
                ins++;
            } else {
                upd++;
            }
        }
        for (var ex : existing.entrySet()) {
            if ("false".equals(ex.getValue().state())) {
                retire("update catalog.resource set retired = true, revision_id = :rev, updated_at = now() where resource_id = :id",
                        ex.getKey(), revision);
                ret++;
            }
        }
        return new SyncResult.Counts(ins, upd, same, ret);
    }

    // ---------------------------------------------------------------- 工具

    /** 现有条目：ID → (哈希, 状态)。状态对 source / resource 是 retired 的 "true"/"false"，对 dataset 是 status。 */
    private record Existing(String hash, String state) {
    }

    private Map<String, Existing> existing(String sql) {
        Map<String, Existing> map = new HashMap<>();
        jdbc.sql(sql).query(rs -> {
            map.put(rs.getString(1), new Existing(rs.getString(2), rs.getString(3)));
        });
        return map;
    }

    private void retire(String sql, String id, long revision) {
        jdbc.sql(sql).param("id", id).param("rev", revision).update();
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
