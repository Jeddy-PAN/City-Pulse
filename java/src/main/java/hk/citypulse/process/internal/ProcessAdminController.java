package hk.citypulse.process.internal;

import hk.citypulse.process.api.FileProcessResult;
import hk.citypulse.process.api.ProcessFacade;
import hk.citypulse.process.api.ResourceProcessReport;
import java.time.Instant;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 本机开发用的处理层运维接口。<b>没有鉴权</b>，只在 {@code citypulse.process.admin-api=true}（local profile）时注册。
 * <pre>
 * curl -X POST 'localhost:8080/admin/process/resource/hko.regional_weather.temperature'
 * curl -X POST 'localhost:8080/admin/process/resource/hko.regional_weather.temperature?from=2026-12-15T00:00:00Z&amp;to=2026-12-17T00:00:00Z&amp;force=true'
 * curl -X POST localhost:8080/admin/process/file/{fileId}
 * </pre>
 */
@RestController
@RequestMapping("/admin/process")
@ConditionalOnProperty(name = "citypulse.process.admin-api", havingValue = "true")
class ProcessAdminController {

    private static final Instant DEFAULT_FROM = Instant.parse("2020-01-01T00:00:00Z");

    private final ProcessFacade facade;

    ProcessAdminController(ProcessFacade facade) {
        this.facade = facade;
    }

    @PostMapping("/resource/{resourceId}")
    ResourceProcessReport processResource(
            @PathVariable String resourceId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "false") boolean force) {
        Instant effectiveFrom = from != null ? from : DEFAULT_FROM;
        Instant effectiveTo = to != null ? to : Instant.now().plusSeconds(60);
        return facade.processResource(resourceId, effectiveFrom, effectiveTo, force);
    }

    @PostMapping("/file/{fileId}")
    FileProcessResult processFile(@PathVariable UUID fileId) {
        return facade.processFile(fileId);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(NoSuchElementException.class)
    ResponseEntity<Map<String, String>> notFound(NoSuchElementException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", e.getMessage()));
    }
}
