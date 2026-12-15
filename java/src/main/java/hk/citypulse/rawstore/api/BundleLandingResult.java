package hk.citypulse.rawstore.api;

import java.util.UUID;

/**
 * @param alreadyComplete 同一个包（相同 sha256）之前已经落地完成，这次没有做任何事
 */
public record BundleLandingResult(UUID bundleId, String sha256, boolean alreadyComplete, BundleCounts counts) {
}
