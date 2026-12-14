package hk.citypulse.catalog.internal;

import java.time.Duration;

/** 解析配置里的时长，如 {@code 30s}、{@code 10m}、{@code 2h}、{@code 35d}（格式已由 JSON Schema 保证）。 */
final class Durations {

    private Durations() {
    }

    static Duration parse(String text) {
        long amount = Long.parseLong(text.substring(0, text.length() - 1));
        return switch (text.charAt(text.length() - 1)) {
            case 's' -> Duration.ofSeconds(amount);
            case 'm' -> Duration.ofMinutes(amount);
            case 'h' -> Duration.ofHours(amount);
            case 'd' -> Duration.ofDays(amount);
            default -> throw new IllegalArgumentException("无法解析时长: " + text);
        };
    }
}
