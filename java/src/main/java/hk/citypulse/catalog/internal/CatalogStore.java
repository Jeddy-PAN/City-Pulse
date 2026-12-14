package hk.citypulse.catalog.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.catalog.api.SourceConfig;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 内存中的注册表视图：创建这个 bean 时读取并校验 YAML，<b>配置不合法则应用启动失败</b>。
 * 数据库中的 catalog 表只是它的副本（ADR-005），由 {@link CatalogDbSync} 写入。
 */
@Component
class CatalogStore implements CatalogQuery {

    private static final Logger log = LoggerFactory.getLogger(CatalogStore.class);

    private final CatalogSnapshot snapshot;
    private final Map<String, SourceConfig> sources;
    private final Map<String, ResourceConfig> resources;
    private final Set<String> activeDatasets;

    CatalogStore(CatalogProperties properties) {
        this.snapshot = new CatalogConfigReader(properties.contractsRootPath()).read(properties.rootPath());
        this.sources = snapshot.sources().stream()
                .map(CatalogSnapshot.SourceEntry::config)
                .collect(Collectors.toUnmodifiableMap(SourceConfig::id, Function.identity()));
        this.resources = snapshot.resources().stream()
                .map(CatalogSnapshot.ResourceEntry::config)
                .collect(Collectors.toUnmodifiableMap(ResourceConfig::id, Function.identity()));
        this.activeDatasets = snapshot.datasets().stream()
                .filter(d -> "active".equals(d.status()))
                .map(CatalogSnapshot.DatasetEntry::id)
                .collect(Collectors.toUnmodifiableSet());
        log.info("Catalog loaded from {}: {} sources, {} datasets, {} resources, hash={}",
                properties.rootPath().toAbsolutePath().normalize(),
                sources.size(), snapshot.datasets().size(), resources.size(), snapshot.contentHash());
    }

    CatalogSnapshot snapshot() {
        return snapshot;
    }

    @Override
    public List<SourceConfig> sources() {
        return sources.values().stream().sorted(Comparator.comparing(SourceConfig::id)).toList();
    }

    @Override
    public Optional<SourceConfig> source(String sourceId) {
        return Optional.ofNullable(sources.get(sourceId));
    }

    @Override
    public List<ResourceConfig> activeResources() {
        return resources.values().stream()
                .filter(r -> activeDatasets.contains(r.datasetId()))
                .sorted(Comparator.comparing(ResourceConfig::id))
                .toList();
    }

    @Override
    public Optional<ResourceConfig> resource(String resourceId) {
        return Optional.ofNullable(resources.get(resourceId));
    }

    @Override
    public String configHash() {
        return snapshot.contentHash();
    }
}
