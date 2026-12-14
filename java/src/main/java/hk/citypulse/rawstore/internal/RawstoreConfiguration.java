package hk.citypulse.rawstore.internal;

import hk.citypulse.rawstore.internal.blob.BlobStore;
import hk.citypulse.rawstore.internal.blob.LocalFsBlobStore;
import java.nio.file.Path;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RawstoreProperties.class)
class RawstoreConfiguration {

    @Bean
    BlobStore blobStore(RawstoreProperties properties) {
        if (!"local-fs".equals(properties.backend())) {
            throw new IllegalStateException("不支持的 citypulse.rawstore.backend: " + properties.backend());
        }
        return new LocalFsBlobStore(Path.of(properties.localFs().root()));
    }
}
