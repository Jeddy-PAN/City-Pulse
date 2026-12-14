package hk.citypulse;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.DockerClientFactory;

/** 启动完整应用 + 真实数据库。没有 Docker 时自动跳过。 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@EnabledIf("dockerAvailable")
class ApplicationIntegrationTests {

    static boolean dockerAvailable() {
        return DockerClientFactory.instance().isDockerAvailable();
    }

    @Autowired
    JdbcClient jdbc;

    @Test
    void migrationCreatesExtensionsAndSchemas() {
        var extensions = jdbc.sql("select extname from pg_extension").query(String.class).list();
        assertThat(extensions).contains("timescaledb", "postgis");

        var schemas = jdbc.sql("select schema_name from information_schema.schemata").query(String.class).list();
        assertThat(schemas).contains("catalog", "raw", "ops");
    }
}
