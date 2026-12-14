package hk.citypulse.catalog.internal;

import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.catalog.api.SourceConfig;
import java.util.List;

/**
 * 一次加载得到的完整注册表。{@code definitionJson} 是该条目原始配置的 JSON，
 * 写入数据库的 {@code definition} 列；{@code contentHash} 用来判断条目有没有变化。
 */
public record CatalogSnapshot(
        List<SourceEntry> sources,
        List<DatasetEntry> datasets,
        List<ResourceEntry> resources,
        String contentHash) {

    public CatalogSnapshot {
        sources = List.copyOf(sources);
        datasets = List.copyOf(datasets);
        resources = List.copyOf(resources);
    }

    public record SourceEntry(SourceConfig config, String definitionJson, String contentHash) {
    }

    public record DatasetEntry(
            String id,
            String ckanId,
            String provider,
            String titleEn,
            String status,
            String successorId,
            String definitionJson,
            String contentHash) {
    }

    public record ResourceEntry(ResourceConfig config, String definitionJson, String contentHash) {
    }

    /** 去掉一个资源后的快照（用于测试"Git 里删除的条目标为 retired"）。 */
    CatalogSnapshot withoutResource(String resourceId) {
        return new CatalogSnapshot(sources, datasets,
                resources.stream().filter(r -> !r.config().id().equals(resourceId)).toList(), contentHash);
    }
}
