package hk.citypulse.catalog.api;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * 资源：采集的最小单位（D01 §2.3）。
 * <p>
 * 只放采集层需要的字段；{@code hash_scope}、{@code finalize} 等
 * 已在配置和 JSON Schema 中定义，用到时再加类型化字段。
 *
 * @param url         {@code access = STATIC_FILE} 时有值
 * @param urlTemplate {@code access = PARAM_API} 时有值
 * @param backfill    {@code backfill} 为 SELF_CONTAINED / NONE 时为 null
 */
public record ResourceConfig(
        String id,
        String datasetId,
        String sourceId,
        String ckanId,
        String url,
        String urlTemplate,
        String format,
        String encoding,
        Classification classification,
        Schedule schedule,
        Duration expectedInterval,
        BackfillConfig backfill,
        List<Variant> variants,
        Validators validators,
        Path mappingFile) {

    public ResourceConfig {
        variants = List.copyOf(variants);
        validators = validators == null ? Validators.NONE : validators;
    }

    /** 主变体的语言；没有声明变体时为 {@code default}（D01 §2.3）。 */
    public String primaryVariant() {
        return variants.stream().filter(Variant::primary).map(Variant::lang).findFirst().orElse("default");
    }
}
