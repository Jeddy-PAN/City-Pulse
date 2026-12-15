package hk.citypulse.ingest.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 采集层配置（P01 §2.3、§2.8）。
 *
 * @param enabled          是否启动调度循环；默认 false，local profile 打开，测试里关闭
 * @param tick             调度循环间隔：生成任务、回收租约、派发
 * @param concurrency      同时执行的任务数上限（每次领取不超过空闲槽）
 * @param slotOffset       every 资源的触发偏移（网格点 + offset 之后才生成该格任务）
 * @param cronLookback     cron 资源回看窗口：只为 (now − lookback, now] 内的 cron 时刻生成任务
 * @param leaseLive        live 任务的租期
 * @param leaseRenew       执行中续租的间隔
 * @param failureThreshold 连续瞬时错误多少次后源站 down
 * @param probeInterval    源站 down 时探针间隔
 * @param archiveBaseUrl   DATA.GOV.HK 历史存档 API（D02 §9.1）
 * @param archiveReadTimeout 存档包下载的读取超时（D02 §8.1）
 * @param nightlyHour      每晚补齐前一天存档的时刻（HKT 整点，D02 §4）；负数表示不跑
 * @param adminApi         是否开放 /admin/ingest 接口（只在本机开发打开，没有鉴权）
 */
@ConfigurationProperties("citypulse.ingest")
public record IngestProperties(
        boolean enabled,
        Duration tick,
        int concurrency,
        Duration slotOffset,
        Duration cronLookback,
        Duration leaseLive,
        Duration leaseRenew,
        Duration connectTimeout,
        Duration readTimeout,
        String userAgent,
        Duration retryBase,
        Duration retryMax,
        int maxRetries,
        int failureThreshold,
        Duration probeInterval,
        String archiveBaseUrl,
        Duration archiveReadTimeout,
        Integer nightlyHour,
        boolean adminApi) {

    public IngestProperties {
        tick = or(tick, Duration.ofSeconds(5));
        concurrency = concurrency > 0 ? concurrency : 4;
        slotOffset = or(slotOffset, Duration.ZERO);
        cronLookback = or(cronLookback, Duration.ofMinutes(2));
        leaseLive = or(leaseLive, Duration.ofMinutes(10));
        leaseRenew = or(leaseRenew, Duration.ofSeconds(60));
        connectTimeout = or(connectTimeout, Duration.ofSeconds(10));
        readTimeout = or(readTimeout, Duration.ofSeconds(60));
        userAgent = userAgent == null || userAgent.isBlank()
                ? "CityPulse/0.1 (+https://github.com/Jeddy-PAN/City-Pulse)" : userAgent;
        retryBase = or(retryBase, Duration.ofSeconds(30));
        retryMax = or(retryMax, Duration.ofMinutes(30));
        maxRetries = maxRetries > 0 ? maxRetries : 6;
        failureThreshold = failureThreshold > 0 ? failureThreshold : 10;
        probeInterval = or(probeInterval, Duration.ofMinutes(15));
        archiveBaseUrl = archiveBaseUrl == null || archiveBaseUrl.isBlank()
                ? "https://app.data.gov.hk/v1/historical-archive" : archiveBaseUrl;
        archiveReadTimeout = or(archiveReadTimeout, Duration.ofSeconds(300));
        nightlyHour = nightlyHour == null ? 2 : nightlyHour;
    }

    private static Duration or(Duration value, Duration fallback) {
        return value == null ? fallback : value;
    }
}
