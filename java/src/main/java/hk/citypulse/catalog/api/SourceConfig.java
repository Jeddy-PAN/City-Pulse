package hk.citypulse.catalog.api;

import java.util.List;

/** 源站（D01 §2.1）。限速、证书、健康状态都按源站管理。 */
public record SourceConfig(
        String id,
        List<String> hosts,
        double rps,
        int concurrency,
        String tlsProfile,
        String userAgent) {

    public SourceConfig {
        hosts = List.copyOf(hosts);
    }
}
