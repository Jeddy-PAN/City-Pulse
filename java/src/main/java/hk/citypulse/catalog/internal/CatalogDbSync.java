package hk.citypulse.catalog.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/** 启动完成后（Flyway 迁移之后）把注册表同步进数据库。 */
@Component
class CatalogDbSync implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(CatalogDbSync.class);

    private final CatalogStore store;
    private final CatalogRepository repository;
    private final CatalogProperties properties;

    CatalogDbSync(CatalogStore store, CatalogRepository repository, CatalogProperties properties) {
        this.store = store;
        this.repository = repository;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        SyncResult r = repository.sync(store.snapshot(), properties.gitCommit());
        log.info("Catalog synced to database: revision={}, sources={}, datasets={}, resources={}",
                r.revisionId(), r.sources(), r.datasets(), r.resources());
    }
}
