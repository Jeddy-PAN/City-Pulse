package hk.citypulse.catalog.internal;

import static org.assertj.core.api.Assertions.assertThat;

import hk.citypulse.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.DockerClientFactory;

/** 注册表写入数据库（D01 §6.2）。需要 Docker，没有时自动跳过。 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@EnabledIf("dockerAvailable")
class CatalogSyncIntegrationTests {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Autowired
    CatalogStore store;

    @Autowired
    CatalogRepository repository;

    @Autowired
    JdbcClient jdbc;

    @Test
    void startupSyncsRepositoryConfig() {
        assertThat(count("select count(*) from catalog.source where not retired")).isEqualTo(6);
        assertThat(count("select count(*) from catalog.dataset where status = 'active'")).isEqualTo(1);
        assertThat(count("select count(*) from catalog.resource where not retired")).isEqualTo(5);
        assertThat(count("select count(*) from catalog.config_revision")).isPositive();
    }

    @Test
    void resyncingSameConfigChangesNothing() {
        SyncResult r = repository.sync(store.snapshot(), null);

        assertThat(r.changed()).isFalse();
        assertThat(r.resources().unchanged()).isEqualTo(5);
    }

    @Test
    void removedResourceIsRetiredAndRestoredWhenItComesBack() {
        String id = "hko.regional_weather.visibility";

        SyncResult removed = repository.sync(store.snapshot().withoutResource(id), null);
        assertThat(removed.resources().retired()).isEqualTo(1);
        assertThat(retired(id)).isTrue();

        SyncResult restored = repository.sync(store.snapshot(), null);
        assertThat(restored.resources().updated()).isEqualTo(1);
        assertThat(retired(id)).isFalse();
    }

    private long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    private boolean retired(String resourceId) {
        return jdbc.sql("select retired from catalog.resource where resource_id = :id")
                .param("id", resourceId).query(Boolean.class).single();
    }
}
