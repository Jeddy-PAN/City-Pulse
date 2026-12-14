package hk.citypulse.rawstore.api;

import java.util.UUID;

/**
 * @param fileId 新建的版本（NEW_VERSION / SPLIT / CONFLICT）或被更新的版本（SEEN / EXTENDED）
 */
public record LandingResult(LandingOutcome outcome, UUID fileId, String sha256) {
}
