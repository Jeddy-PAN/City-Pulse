package hk.citypulse.process.api;

import java.util.Locale;

/** 单个原始文件在 process.file_status 中的处理状态。 */
public enum ProcessStatus {
    SUCCEEDED("succeeded"),
    FAILED("failed"),
    SKIPPED("skipped");

    private final String dbValue;

    ProcessStatus(String dbValue) {
        this.dbValue = dbValue;
    }

    public String dbValue() {
        return dbValue;
    }

    public static ProcessStatus fromDb(String value) {
        return ProcessStatus.valueOf(value.toUpperCase(Locale.ROOT));
    }
}
