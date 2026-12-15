package hk.citypulse.ingest.internal;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * HTTP 客户端（D02 §8）：JDK HttpClient，HTTP/1.1，跟随重定向，系统代理，JVM 信任库（tls_profile = default）。
 * 直接用 JDK HttpClient 而不是 RestClient：分类要看原始异常（P01 §2.8.4），RestClient 会再包一层（P01 §4.6）。
 */
@Component
class HttpFetcher {

    private final HttpClient client;
    private final IngestProperties props;

    HttpFetcher(IngestProperties props) {
        this.props = props;
        HttpClient.Builder b = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(props.connectTimeout())
                .followRedirects(HttpClient.Redirect.NORMAL);
        ProxySelector proxy = ProxySelector.getDefault();
        if (proxy != null) {
            b.proxy(proxy);
        }
        this.client = b.build();
    }

    Response get(URI uri, String userAgent, Map<String, String> headers) throws IOException, InterruptedException {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri)
                .timeout(props.readTimeout())
                .header("User-Agent", userAgent)
                .GET();
        headers.forEach(b::header);
        HttpResponse<byte[]> r = client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        return new Response(r.statusCode(), r.headers(), r.body() == null ? new byte[0] : r.body(), r.uri());
    }

    /** 下载到本地文件（存档包，不读进内存）；返回最终状态码。非 200 时文件内容是错误正文。 */
    int download(URI uri, String userAgent, Path target) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(props.archiveReadTimeout())
                .header("User-Agent", userAgent)
                .GET()
                .build();
        return client.send(req, HttpResponse.BodyHandlers.ofFile(target,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)).statusCode();
    }

    int head(URI uri, String userAgent) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(uri)
                .timeout(props.connectTimeout())
                .header("User-Agent", userAgent)
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .build();
        return client.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    record Response(int status, HttpHeaders headers, byte[] body, URI finalUri) {

        String header(String name) {
            return headers.firstValue(name).orElse(null);
        }
    }
}
