package hk.citypulse.core.api;

import java.util.Map;

/** 观测实体定义（core.dim_entity）。 */
public record EntityInfo(
        String entityId,
        String entityType,
        String nameEn,
        String nameTc,
        String district,
        Map<String, String> attrs) {

    public EntityInfo {
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }

    public static EntityInfo simple(String entityType, String nameEn) {
        return new EntityInfo(entityType + ":" + nameEn, entityType, nameEn, null, null, Map.of());
    }
}
