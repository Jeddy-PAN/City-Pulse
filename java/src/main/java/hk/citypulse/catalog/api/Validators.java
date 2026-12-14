package hk.citypulse.catalog.api;

/**
 * 采集时的轻量内容校验（D02 §7）。YAML 里 validators 数组的各项合并成一份。
 * {@code shape = snapshot} 且 {@code format = csv} 时，{@code minRecords} 默认 1（RV01 #4.3）。
 *
 * @param expectContent csv / json / xml / zip，按内容开头嗅探比对；为 null 不检查
 * @param minRecords    至少几条数据；CSV 数表头之后的非空行，JSON 数 recordsPath 指向的数组
 * @param minSize       正文至少多少字节
 * @param recordsPath   JSON 记录数组的路径，只支持 {@code $.a.b} 形式
 */
public record Validators(String expectContent, Integer minRecords, Long minSize, String recordsPath) {

    public static final Validators NONE = new Validators(null, null, null, null);
}
