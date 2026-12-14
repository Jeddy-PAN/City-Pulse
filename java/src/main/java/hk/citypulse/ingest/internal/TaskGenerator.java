package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.catalog.api.Schedule;
import hk.citypulse.ingest.internal.Model.NewTask;
import hk.citypulse.ingest.internal.support.Slots;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;

/**
 * 生成定时任务（P01 §2.8.1）。调度循环每次调用 {@link #tick}：为每个资源插入"当前格子"的任务，
 * 已存在就靠唯一约束跳过。停机期间的格子不补（D02 §6.5）；挂起的资源和 down 的源站不生成。
 */
@Component
class TaskGenerator {

    private static final Logger log = LoggerFactory.getLogger(TaskGenerator.class);

    private final CatalogQuery catalog;
    private final TaskRepository repo;
    private final Recovery recovery;
    private final IngestProperties props;
    private final Map<String, CronExpression> crons = new ConcurrentHashMap<>();
    private final Set<String> warned = ConcurrentHashMap.newKeySet();

    TaskGenerator(CatalogQuery catalog, TaskRepository repo, Recovery recovery, IngestProperties props) {
        this.catalog = catalog;
        this.repo = repo;
        this.recovery = recovery;
        this.props = props;
    }

    int tick(Instant now) {
        return tick(now, r -> true);
    }

    int tick(Instant now, Predicate<ResourceConfig> filter) {
        Set<String> down = repo.downSources();
        Map<String, String> paused = repo.pausedResources();
        int inserted = 0;
        for (ResourceConfig r : catalog.activeResources()) {
            if (!filter.test(r)) {
                continue;
            }
            if (!Recovery.fetchable(r)) {
                if (warned.add(r.id())) {
                    log.warn("Resource {} is {}; not supported until param_api is implemented", r.id(),
                            r.classification().access());
                }
                continue;
            }
            if (down.contains(r.sourceId())) {
                continue;
            }
            String pausedKey = paused.get(r.id());
            if (pausedKey != null) {
                if (pausedKey.equals(Model.configKey(r))) {
                    continue;
                }
                log.info("Config of paused resource {} changed; resuming", r.id());
                recovery.resumeResource(r.id(), now);
                continue;
            }
            inserted += generate(r, now);
        }
        return inserted;
    }

    private int generate(ResourceConfig r, Instant now) {
        Schedule s = r.schedule();
        int n = 0;
        if (s.every() != null) {
            Instant slot = Slots.everySlot(now, s.every(), props.slotOffset());
            n += repo.insertTask(NewTask.scheduled(r, slot, slot.plus(s.every()))) ? 1 : 0;
        } else {
            CronExpression cron = crons.computeIfAbsent(s.cron(), CronExpression::parse);
            for (Instant slot : Slots.cronSlots(cron, s.zone(), now, props.cronLookback())) {
                n += repo.insertTask(NewTask.scheduled(r, slot, Slots.cronNext(cron, s.zone(), slot))) ? 1 : 0;
            }
        }
        return n;
    }
}
