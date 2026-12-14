package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.CatalogQuery;
import hk.citypulse.catalog.api.ResourceConfig;
import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 源站探针（P01 §2.8.5）：down 时对该源站一个固定 URL 资源发 HEAD；
 * DNS、TLS 通过且状态码为 2xx / 3xx / 405（不支持 HEAD 也说明服务活着）→ 恢复。不用业务任务，不消耗重试次数。
 */
@Component
class HealthProbe {

    private static final Logger log = LoggerFactory.getLogger(HealthProbe.class);

    private final CatalogQuery catalog;
    private final HttpFetcher http;
    private final TaskRepository repo;
    private final Recovery recovery;
    private final IngestProperties props;

    HealthProbe(CatalogQuery catalog, HttpFetcher http, TaskRepository repo, Recovery recovery, IngestProperties props) {
        this.catalog = catalog;
        this.http = http;
        this.repo = repo;
        this.recovery = recovery;
        this.props = props;
    }

    /** 探测一次；恢复时返回 true。 */
    boolean probe(String sourceId, Instant now) {
        Optional<ResourceConfig> target = catalog.activeResources().stream()
                .filter(r -> r.sourceId().equals(sourceId) && Recovery.fetchable(r))
                .findFirst();
        if (target.isEmpty()) {
            repo.touchProbe(sourceId, now);
            return false;
        }
        boolean alive;
        try {
            int status = http.head(URI.create(target.get().url()), props.userAgent());
            alive = (status >= 200 && status < 400) || status == 405;
            log.info("Probe {} → HTTP {}", sourceId, status);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            alive = false;
        } catch (IOException | RuntimeException e) {
            log.info("Probe {} failed: {}", sourceId, e.toString());
            alive = false;
        }
        if (alive) {
            recovery.recoverSource(sourceId, now);
        } else {
            repo.touchProbe(sourceId, now);
        }
        return alive;
    }

    void probeDue(Instant now) {
        for (String sourceId : repo.downSourcesDueForProbe(now.minus(props.probeInterval()))) {
            probe(sourceId, now);
        }
    }
}
