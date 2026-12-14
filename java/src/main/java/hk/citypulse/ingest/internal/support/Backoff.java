package hk.citypulse.ingest.internal.support;

import java.time.Duration;

/** 指数退避 + 随机抖动（D02 §6.2）：{@code min(base × 2^n, max)} × [0.8, 1.2)，不超过 max。 */
public final class Backoff {

    private Backoff() {
    }

    /**
     * @param retryIndex 第几次重试，从 0 开始
     * @param random     [0, 1) 的随机数
     */
    public static Duration delay(int retryIndex, Duration base, Duration max, double random) {
        double cap = max.toMillis();
        double raw = Math.min(cap, base.toMillis() * Math.pow(2, Math.max(0, retryIndex)));
        double jitter = 0.8 + 0.4 * random;
        return Duration.ofMillis(Math.round(Math.min(cap, raw * jitter)));
    }
}
