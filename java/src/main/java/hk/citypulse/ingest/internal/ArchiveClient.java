package hk.citypulse.ingest.internal;

import hk.citypulse.catalog.api.SourceConfig;
import hk.citypulse.ingest.internal.support.SourceLimiter;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** DATA.GOV.HK 历史存档 API（D02 §9.1）。 */
@Component
class ArchiveClient {

    private static final Logger log = LoggerFactory.getLogger(ArchiveClient.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;   // yyyyMMdd

    private final HttpFetcher http;
    private final SourceLimiter limiter;
    private final IngestProperties props;
    private final JsonMapper json = new JsonMapper();

    ArchiveClient(HttpFetcher http, SourceLimiter limiter, IngestProperties props) {
        this.http = http;
        this.limiter = limiter;
        this.props = props;
    }

    /** 一个存档包。 */
    record Pkg(String period, String timestamp) {
    }

    /** 某一天的版本落在哪些包里（按天查询，避免超过 1 万条上限）。 */
    List<Pkg> packages(SourceConfig source, String resourceUrl, LocalDate day) throws IOException, InterruptedException {
        String d = DAY.format(day);
        URI uri = URI.create(props.archiveBaseUrl() + "/list-file-versions?url=" + enc(resourceUrl)
                + "&start=" + d + "&end=" + d);
        HttpFetcher.Response r;
        try (SourceLimiter.Permit p = limiter.acquire(source.id(), source.rps(), source.concurrency())) {
            r = http.get(uri, userAgent(source), Map.of());
        }
        if (r.status() != 200) {
            // 404 也算接口异常（D02 §6.1）：存档"没有版本"表现为空列表，不是 404
            throw new IOException("list-file-versions HTTP " + r.status() + " for " + d);
        }
        JsonNode root = json.readTree(r.body());
        Set<String> zips = new HashSet<>();
        for (JsonNode t : root.path("timestamps-zip").values()) {
            zips.add(t.asString());
        }
        List<Pkg> out = new ArrayList<>();
        for (JsonNode f : root.path("data-files").values()) {
            String ts = f.path("timestamp").asString();
            String period = f.path("period").asString();
            if (zips.contains(ts) && ("D".equals(period) || "M".equals(period))) {
                out.add(new Pkg(period, ts));
                zips.remove(ts);
            }
        }
        for (String ts : zips) {
            log.warn("Archive package {} for {} has no period in data-files; assuming D", ts, d);
            out.add(new Pkg("D", ts));
        }
        return out;
    }

    /** 下载一个包到本地文件；返回请求 URL。 */
    String download(SourceConfig source, String resourceUrl, Pkg pkg, Path target)
            throws IOException, InterruptedException {
        String url = props.archiveBaseUrl() + "/get-file?url=" + enc(resourceUrl) + "&time=" + pkg.timestamp();
        int status;
        try (SourceLimiter.Permit p = limiter.acquire(source.id(), source.rps(), source.concurrency())) {
            status = http.download(URI.create(url), userAgent(source), target);
        }
        if (status != 200) {
            throw new IOException("get-file HTTP " + status + " for " + pkg);
        }
        return url;
    }

    private String userAgent(SourceConfig source) {
        return source.userAgent() != null ? source.userAgent() : props.userAgent();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
