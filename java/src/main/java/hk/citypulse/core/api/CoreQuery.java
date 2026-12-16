package hk.citypulse.core.api;

import java.util.List;

/** Core 层只读查询接口（供 query 模块调用，P02 §1.3）。 */
public interface CoreQuery {

    List<MetricInfo> listMetrics();

    /** @param entityType 为空或 null 时返回全部类型实体 */
    List<EntityInfo> listEntities(String entityType);

    List<ObservationRecord> queryObservations(ObservationQuery query);
}
