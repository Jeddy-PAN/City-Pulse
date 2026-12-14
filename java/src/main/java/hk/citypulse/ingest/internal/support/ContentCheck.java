package hk.citypulse.ingest.internal.support;

import hk.citypulse.catalog.api.Validators;
import java.util.Optional;

/** 采集时的内容校验（D02 §7）。返回不通过的原因；通过时为空。 */
public final class ContentCheck {

    private ContentCheck() {
    }

    public static Optional<String> check(byte[] body, String sniffed, String format, Validators v) {
        if (body.length == 0) {
            return Optional.of("正文为空");
        }
        if (v.minSize() != null && body.length < v.minSize()) {
            return Optional.of("正文 " + body.length + " 字节，少于 min_size " + v.minSize());
        }
        if (v.expectContent() != null && !v.expectContent().equals(sniffed)) {
            return Optional.of("期望 " + v.expectContent() + "，实际是 " + sniffed);
        }
        if (v.minRecords() != null) {
            Integer n = "csv".equals(format) ? Integer.valueOf(RecordCounter.csvRecords(body))
                    : "json".equals(format) && v.recordsPath() != null
                    ? Integer.valueOf(RecordCounter.jsonRecords(body, v.recordsPath())) : null;
            if (n != null && n < v.minRecords()) {
                return Optional.of("只有 " + n + " 条数据，少于 min_records " + v.minRecords());
            }
        }
        return Optional.empty();
    }
}
