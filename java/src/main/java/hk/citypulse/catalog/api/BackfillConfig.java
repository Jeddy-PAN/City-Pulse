package hk.citypulse.catalog.api;

import java.time.LocalDate;
import java.util.List;

/**
 * 补数配置（D01 §7.2）。{@code backfill = ARCHIVE} 时有 via / earliest；
 * {@code API_WINDOW} 时有 window（例如 ["D-91", "D-1"]）。
 */
public record BackfillConfig(String via, LocalDate earliest, List<String> window) {

    public BackfillConfig {
        window = window == null ? List.of() : List.copyOf(window);
    }
}
