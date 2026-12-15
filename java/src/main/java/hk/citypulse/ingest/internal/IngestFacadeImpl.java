package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.ingest.api.BackfillReport;
import hk.citypulse.ingest.api.IngestFacade;
import hk.citypulse.ingest.internal.Model.NewTask;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class IngestFacadeImpl implements IngestFacade {

    private final CatalogQuery catalog;
    private final TaskRepository repo;
    private final Recovery recovery;
    private final Backfiller backfiller;

    IngestFacadeImpl(CatalogQuery catalog, TaskRepository repo, Recovery recovery, Backfiller backfiller) {
        this.catalog = catalog;
        this.repo = repo;
        this.recovery = recovery;
        this.backfiller = backfiller;
    }

    @Override
    public BackfillReport backfill(String resourceId, LocalDate from, LocalDate to) {
        return backfiller.backfill(resourceId, from, to);
    }

    @Override
    public UUID runNow(String resourceId) {
        ResourceConfig r = catalog.resource(resourceId)
                .orElseThrow(() -> new IllegalArgumentException("未知资源: " + resourceId));
        if (!Recovery.fetchable(r)) {
            throw new IllegalArgumentException("暂不支持的资源: " + resourceId + "（" + r.classification().access() + "）");
        }
        NewTask t = NewTask.adhoc("manual", r, Instant.now(), null);
        repo.insertTask(t);
        return t.taskId();
    }

    @Override
    public void resume(String resourceId) {
        recovery.resumeResource(resourceId, Instant.now());
    }
}
