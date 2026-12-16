package hk.citypulse.core.api;

import java.util.Collection;
import java.util.List;

/** Core 层写入接口（供 process 模块调用，P02 §1.3）。所有写入均幂等。 */
public interface CoreWriter {

    void ensureMetric(MetricInfo metric);

    void ensureEntities(Collection<EntityInfo> entities);

    /** 批量幂等写入观测值（按 metricId + entityId + ts + grain 覆盖更新），返回写入条数。 */
    int upsertObservations(List<ObservationPoint> points);
}
