package hk.citypulse.process.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

/** 加载并缓存所有已声明 mappingFile 的资源映射规范，启动时即校验映射文件合法性。 */
@Component
class MappingRegistry {

    private final Map<String, MappingSpec> specs = new ConcurrentHashMap<>();

    MappingRegistry(CatalogQuery catalog) {
        for (ResourceConfig r : catalog.activeResources()) {
            if (r.mappingFile() != null) {
                specs.put(r.id(), MappingLoader.load(r.mappingFile()));
            }
        }
    }

    Optional<MappingSpec> find(ResourceConfig resource) {
        MappingSpec cached = specs.get(resource.id());
        if (cached != null) {
            return Optional.of(cached);
        }
        if (resource.mappingFile() == null) {
            return Optional.empty();
        }
        return Optional.of(specs.computeIfAbsent(resource.id(), id -> MappingLoader.load(resource.mappingFile())));
    }
}
