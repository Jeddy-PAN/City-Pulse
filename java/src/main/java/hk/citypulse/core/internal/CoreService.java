package hk.citypulse.core.internal;

import hk.citypulse.core.api.CoreQuery;
import hk.citypulse.core.api.CoreWriter;
import hk.citypulse.core.api.EntityInfo;
import hk.citypulse.core.api.MetricInfo;
import hk.citypulse.core.api.ObservationPoint;
import hk.citypulse.core.api.ObservationQuery;
import hk.citypulse.core.api.ObservationRecord;
import java.util.Collection;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Core 模块服务实现：统一封装写入事务与只读查询。 */
@Service
class CoreService implements CoreWriter, CoreQuery {

    private final CoreRepository repo;

    CoreService(CoreRepository repo) {
        this.repo = repo;
    }

    @Override
    @Transactional
    public void ensureMetric(MetricInfo metric) {
        repo.upsertMetric(metric);
    }

    @Override
    @Transactional
    public void ensureEntities(Collection<EntityInfo> entities) {
        repo.upsertEntities(entities);
    }

    @Override
    @Transactional
    public int upsertObservations(List<ObservationPoint> points) {
        return repo.upsertObservations(points);
    }

    @Override
    @Transactional(readOnly = true)
    public List<MetricInfo> listMetrics() {
        return repo.listMetrics();
    }

    @Override
    @Transactional(readOnly = true)
    public List<EntityInfo> listEntities(String entityType) {
        return repo.listEntities(entityType);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ObservationRecord> queryObservations(ObservationQuery query) {
        return repo.queryObservations(query);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ObservationRecord> latestObservations(String metricId, hk.citypulse.shared.time.Grain grain) {
        return repo.latestObservations(metricId, grain);
    }
}
