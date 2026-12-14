package hk.citypulse.ingest.internal.support;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import javax.net.ssl.SSLException;

/** 异常和状态码 → 结果类型（P01 §2.8.4、D02 §6.1）。沿 cause 链查找。 */
public final class ResultClassifier {

    private ResultClassifier() {
    }

    public static FetchResult ofException(Throwable t) {
        if (has(t, UnresolvedAddressException.class) || has(t, UnknownHostException.class)) {
            return FetchResult.CONFIG_ERROR;
        }
        SSLException ssl = find(t, SSLException.class);
        if (ssl != null) {
            boolean network = has(ssl.getCause(), SocketException.class) || has(ssl.getCause(), EOFException.class);
            return network ? FetchResult.TRANSIENT_ERROR : FetchResult.CONFIG_ERROR;
        }
        // HttpTimeoutException、ConnectException、SocketException、EOFException、ClosedChannelException
        // 以及未预期的异常都按瞬时错误处理（有限重试后进 dead）
        return FetchResult.TRANSIENT_ERROR;
    }

    /** 只用于非 2xx、非 304 的状态码。 */
    public static FetchResult ofStatus(int status) {
        if (status == 401 || status == 403) {
            return FetchResult.ACCESS_DENIED;
        }
        if (status == 404 || status == 410) {
            return FetchResult.RESOURCE_GONE;
        }
        if (status == 408 || status == 429 || status >= 500) {
            return FetchResult.TRANSIENT_ERROR;
        }
        return FetchResult.REQUEST_REJECTED;
    }

    /** 分类时会用到的网络异常类型，列在这里便于查阅。 */
    static final Class<?>[] TRANSIENT_TYPES = {
            HttpTimeoutException.class, ConnectException.class, SocketException.class,
            EOFException.class, ClosedChannelException.class};

    static boolean has(Throwable t, Class<? extends Throwable> type) {
        return find(t, type) != null;
    }

    static <T extends Throwable> T find(Throwable t, Class<T> type) {
        for (Throwable c = t; c != null; c = c.getCause() == c ? null : c.getCause()) {
            if (type.isInstance(c)) {
                return type.cast(c);
            }
        }
        return null;
    }
}
