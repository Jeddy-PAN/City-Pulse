/**
 * 采集层：调度、Connector、重试与熔断（D02）。
 */
@ApplicationModule(displayName = "Ingest", allowedDependencies = {"catalog :: api", "rawstore :: api", "shared"})
package hk.citypulse.ingest;

import org.springframework.modulith.ApplicationModule;
