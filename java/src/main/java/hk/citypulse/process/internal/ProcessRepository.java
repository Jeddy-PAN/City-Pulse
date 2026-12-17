package hk.citypulse.process.internal;

import hk.citypulse.process.api.ProcessStatus;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** process.file_status 表访问（P02 §2.4）。 */
@Repository
class ProcessRepository {

    record FileStatusRow(
            UUID fileId,
            String resourceId,
            String variant,
            ProcessStatus status,
            int rowsRead,
            int rowsWritten,
            String error,
            int durationMs,
            Instant processedAt) {
    }

    private final JdbcClient jdbc;

    ProcessRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void upsertStatus(UUID fileId, String resourceId, String variant, ProcessStatus status,
                      int rowsRead, int rowsWritten, String error, int durationMs, Instant processedAt) {
        jdbc.sql("""
                        insert into process.file_status (
                            file_id, resource_id, variant, status, rows_read, rows_written, error, duration_ms, processed_at
                        ) values (
                            :fileId, :resourceId, :variant, :status, :rowsRead, :rowsWritten, :error, :durationMs, :processedAt
                        )
                        on conflict (file_id) do update set
                            resource_id = excluded.resource_id,
                            variant = excluded.variant,
                            status = excluded.status,
                            rows_read = excluded.rows_read,
                            rows_written = excluded.rows_written,
                            error = excluded.error,
                            duration_ms = excluded.duration_ms,
                            processed_at = excluded.processed_at""")
                .param("fileId", fileId)
                .param("resourceId", resourceId)
                .param("variant", variant)
                .param("status", status.dbValue())
                .param("rowsRead", rowsRead)
                .param("rowsWritten", rowsWritten)
                .param("error", error)
                .param("durationMs", durationMs)
                .param("processedAt", OffsetDateTime.ofInstant(processedAt, ZoneOffset.UTC))
                .update();
    }

    Optional<FileStatusRow> findStatus(UUID fileId) {
        return jdbc.sql("""
                        select file_id, resource_id, variant, status, rows_read, rows_written, error, duration_ms, processed_at
                        from process.file_status
                        where file_id = :fileId""")
                .param("fileId", fileId)
                .query((rs, i) -> new FileStatusRow(
                        rs.getObject("file_id", UUID.class),
                        rs.getString("resource_id"),
                        rs.getString("variant"),
                        ProcessStatus.fromDb(rs.getString("status")),
                        rs.getInt("rows_read"),
                        rs.getInt("rows_written"),
                        rs.getString("error"),
                        rs.getInt("duration_ms"),
                        rs.getObject("processed_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    Set<UUID> findSucceededFileIds(String resourceId) {
        return new HashSet<>(jdbc.sql("""
                        select file_id
                        from process.file_status
                        where resource_id = :resourceId and status = 'succeeded'""")
                .param("resourceId", resourceId)
                .query(UUID.class)
                .list());
    }
}
