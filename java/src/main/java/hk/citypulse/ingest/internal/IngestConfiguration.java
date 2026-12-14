package hk.citypulse.ingest.internal;

import hk.citypulse.ingest.internal.support.SourceLimiter;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(IngestProperties.class)
class IngestConfiguration {

    @Bean
    SourceLimiter sourceLimiter() {
        return new SourceLimiter();
    }
}
