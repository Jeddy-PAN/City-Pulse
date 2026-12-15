package hk.citypulse.ingest.internal;

import hk.citypulse.ingest.api.BackfillReport;
import hk.citypulse.ingest.api.IngestFacade;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 本机开发用的运维接口。<b>没有鉴权</b>，只在 {@code citypulse.ingest.admin-api=true}（local profile）时注册。
 * <pre>
 * curl -X POST localhost:8080/admin/ingest/{resourceId}/run-now
 * curl -X POST localhost:8080/admin/ingest/{resourceId}/resume
 * curl -X POST 'localhost:8080/admin/ingest/{resourceId}/backfill?from=2026-12-07&amp;to=2026-12-13'
 * </pre>
 */
@RestController
@RequestMapping("/admin/ingest")
@ConditionalOnProperty(name = "citypulse.ingest.admin-api", havingValue = "true")
class IngestAdminController {

    private final IngestFacade facade;

    IngestAdminController(IngestFacade facade) {
        this.facade = facade;
    }

    @PostMapping("/{resourceId}/run-now")
    Map<String, UUID> runNow(@PathVariable String resourceId) {
        return Map.of("taskId", facade.runNow(resourceId));
    }

    @PostMapping("/{resourceId}/resume")
    ResponseEntity<Void> resume(@PathVariable String resourceId) {
        facade.resume(resourceId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{resourceId}/backfill")
    BackfillReport backfill(@PathVariable String resourceId,
                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return facade.backfill(resourceId, from, to);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }
}
