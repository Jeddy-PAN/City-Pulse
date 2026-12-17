package hk.citypulse.core.api;

import hk.citypulse.shared.time.Grain;
import java.util.List;

/** Core 层只读查询接口（供 query 模块调用，P02 §1.3、P03 §1）。 */
public interface CoreQuery {

    List<MetricInfo> listMetrics();

    /** @param entityType 为空或 null 时返回全部类型实体 */
    List<EntityInfo> listEntities(String entityType);

    List<ObservationRecord> queryObservations(ObservationQuery query);

    /** 查询某指标下各实体的最新一条观测记录（按 entity_id 升序返回；grain 为 null 时不限粒度）。 */
    List<ObservationRecord> latestObservations(String metricId, Grain grain);
}
