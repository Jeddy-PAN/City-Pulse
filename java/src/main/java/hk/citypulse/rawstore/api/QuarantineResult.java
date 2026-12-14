package hk.citypulse.rawstore.api;

import java.util.UUID;

public record QuarantineResult(UUID quarantineId, String sha256) {
}
