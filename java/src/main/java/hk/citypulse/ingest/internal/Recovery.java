package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.Classification;
import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.ingest.internal.Model.NewTask;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 挂起与恢复（D02 §6.5）。 */
@Component
class Recovery {

    private static final Logger log = LoggerFactory.getLogger(Recovery.class);

    private final TaskRepository repo;
    private final CatalogQuery catalog;
    private final TransactionTemplate tx;

    Recovery(TaskRepository repo, CatalogQuery catalog, PlatformTransactionManager txManager) {
        this.repo = repo;
        this.catalog = catalog;
        this.tx = new TransactionTemplate(txManager);
    }

    /** 探针成功：只放行 blocked(SOURCE)；资源级暂停不受影响。 */
    void recoverSource(String sourceId, Instant now) {
        tx.executeWithoutResult(status -> {
            repo.healthUp(sourceId, now);
            int released = repo.releaseSourceBlocked(sourceId, now);
            Map<String, String> paused = repo.pausedResources();
            for (ResourceConfig r : catalog.activeResources()) {
                if (r.sourceId().equals(sourceId) && !paused.containsKey(r.id()) && fetchable(r)) {
                    ensureOpenTask(r, now);
                }
            }
            log.info("Source {} recovered; {} blocked task(s) released", sourceId, released);
        });
    }

    /** 资源级恢复：手动 resume，或配置变了自动解除。 */
    void resumeResource(String resourceId, Instant now) {
        ResourceConfig r = catalog.resource(resourceId)
                .orElseThrow(() -> new IllegalArgumentException("未知资源: " + resourceId));
        tx.executeWithoutResult(status -> {
            repo.unpause(resourceId);
            repo.supersedeResourceBlocked(resourceId);
            ensureOpenTask(r, now);
        });
        log.info("Resource {} resumed", resourceId);
    }

    private void ensureOpenTask(ResourceConfig r, Instant now) {
        if (!repo.hasOpenTask(r.id())) {
            repo.insertTask(NewTask.adhoc("recover", r, now, now.plus(r.expectedInterval())));
        }
    }

    static boolean fetchable(ResourceConfig r) {
        return r.classification().access() == Classification.Access.STATIC_FILE && r.url() != null;
    }
}
