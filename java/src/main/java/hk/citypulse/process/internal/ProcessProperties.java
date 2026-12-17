package hk.citypulse.process.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 处理层配置项（P02 §2.5）。
 *
 * @param enabled  是否启用事件监听自动处理（默认 true）
 * @param adminApi 是否暴露无鉴权的 /admin/process 运维接口（仅 local profile 打开）
 */
@ConfigurationProperties("citypulse.process")
record ProcessProperties(Boolean enabled, Boolean adminApi) {

    ProcessProperties {
        enabled = enabled == null ? Boolean.TRUE : enabled;
        adminApi = adminApi == null ? Boolean.FALSE : adminApi;
    }

    boolean isEnabled() {
        return enabled;
    }
}
