package hk.citypulse.ingest.internal.support;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 数据条数（D02 §7 min_records）。 */
public final class RecordCounter {

    private static final JsonMapper JSON = new JsonMapper();

    private RecordCounter() {
    }

    /** CSV：表头之后的非空行数（去掉 BOM 和空白行）。 */
    public static int csvRecords(byte[] body) {
        String s = new String(body, StandardCharsets.UTF_8);
        if (s.startsWith("\uFEFF")) {
            s = s.substring(1);
        }
        long nonBlank = s.lines().filter(l -> !l.isBlank()).count();
        return (int) Math.max(0, nonBlank - 1);
    }

    /** JSON：{@code $.a.b} 指向的数组的元素个数；解析失败或不是数组时为 0。 */
    public static int jsonRecords(byte[] body, String path) {
        try {
            JsonNode node = JSON.readTree(new ByteArrayInputStream(body));
            String p = path.startsWith("$") ? path.substring(1) : path;
            for (String seg : p.split("\\.")) {
                if (!seg.isEmpty()) {
                    node = node.path(seg);
                }
            }
            return node.isArray() ? node.size() : 0;
        } catch (RuntimeException e) {
            return 0;
        }
    }
}
