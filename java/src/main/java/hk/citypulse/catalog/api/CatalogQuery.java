package hk.citypulse.catalog.api;

import java.util.List;
import java.util.Optional;

/**
 * 查询当前生效的注册表配置（D01）。配置以 Git 中的 YAML 为准，启动时加载并校验（ADR-005）。
 */
public interface CatalogQuery {

    List<SourceConfig> sources();

    Optional<SourceConfig> source(String sourceId);

    /** 所属数据集状态为 {@code active} 的资源，按 ID 排序。 */
    List<ResourceConfig> activeResources();

    /** 任意状态的资源（含 draft）。 */
    Optional<ResourceConfig> resource(String resourceId);

    /** 当前配置的整体内容哈希（D00 §13.1）。 */
    String configHash();
}
