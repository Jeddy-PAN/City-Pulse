package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import hk.citypulse.shared.time.Hkt;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 每晚补齐（D02 §4）：每天 HKT {@code nightlyHour} 点之后，为每个 {@code backfill: archive} 的资源补前一天的日包。
 * 锁名含日期、锁两天：多实例只跑一次，当天重启也不重跑；当天 02:00 时没在运行，启动后第一次 tick 补上。
 */
@Component
class NightlyArchive {

    private static final Logger log = LoggerFactory.getLogger(NightlyArchive.class);

    private final CatalogQuery catalog;
    private final Backfiller backfiller;
    private final TaskRepository repo;
    private final IngestProperties props;
    private volatile LocalDate attempted;

    NightlyArchive(CatalogQuery catalog, Backfiller backfiller, TaskRepository repo, IngestProperties props) {
        this.catalog = catalog;
        this.backfiller = backfiller;
        this.repo = repo;
        this.props = props;
    }

    /** 到时间且今天还没跑过时返回 true（不加锁、不访问数据库，调度循环每次 tick 调用）。 */
    boolean due(Instant now) {
        ZonedDateTime local = now.atZone(Hkt.ZONE);
        return props.nightlyHour() >= 0 && local.getHour() >= props.nightlyHour()
                && !local.toLocalDate().equals(attempted);
    }

    /** @return 这次是否真的执行了（拿到了当天的锁） */
    boolean run(Instant now) {
        LocalDate today = now.atZone(Hkt.ZONE).toLocalDate();
        attempted = today;
        if (!repo.tryLock("nightly-archive:" + today, now, now.plus(Duration.ofDays(2)), host())) {
            return false;
        }
        LocalDate day = today.minusDays(1);
        for (ResourceConfig r : catalog.activeResources()) {
            if (!Backfiller.archived(r)) {
                continue;
            }
            try {
                backfiller.backfill(r.id(), day, day);
            } catch (RuntimeException e) {
                log.error("Nightly archive backfill of {} for {} failed", r.id(), day, e);
            }
        }
        return true;
    }

    private static String host() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
