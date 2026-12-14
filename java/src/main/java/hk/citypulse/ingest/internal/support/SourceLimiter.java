package hk.citypulse.ingest.internal.support;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 按源站限速（D01 §2.1）：信号量控制并发，按 rps 均匀放行。
 * 进程内限速：V1 单实例运行；多实例部署时要按实例数下调 rate_limit（P01 §2.8.5）。
 */
public final class SourceLimiter {

    private final ConcurrentHashMap<String, Bucket> buckets = new ConcurrentHashMap<>();

    public Permit acquire(String sourceId, double rps, int concurrency) throws InterruptedException {
        Bucket b = buckets.computeIfAbsent(sourceId, k -> new Bucket(concurrency));
        b.semaphore.acquire();
        try {
            long wait = b.reserve(System.nanoTime(), intervalNanos(rps));
            if (wait > 0) {
                TimeUnit.NANOSECONDS.sleep(wait);
            }
        } catch (InterruptedException e) {
            b.semaphore.release();
            throw e;
        }
        return b.semaphore::release;
    }

    static long intervalNanos(double rps) {
        return (long) (1_000_000_000L / rps);
    }

    /** 拿到的许可；用完关闭。 */
    public interface Permit extends AutoCloseable {
        @Override
        void close();
    }

    static final class Bucket {
        final Semaphore semaphore;
        private long nextFree = Long.MIN_VALUE;

        Bucket(int concurrency) {
            this.semaphore = new Semaphore(Math.max(1, concurrency), true);
        }

        /** 预留一个发送时刻，返回需要等待的纳秒数。 */
        synchronized long reserve(long now, long interval) {
            long start = nextFree == Long.MIN_VALUE ? now : Math.max(now, nextFree);
            nextFree = start + interval;
            return start - now;
        }
    }
}
