package org.onemoresecret.protocol;

/** Fixed pairing deadline, shared in the authenticated paired acknowledgment. */
public final class NostrSessionExpiry {
    public static final int POLICY_VERSION = 2;
    public static final long DEFAULT_TTL_MS = 43_200_000L;
    public static final long MAX_TTL_MS = DEFAULT_TTL_MS;

    private NostrSessionExpiry() {}

    /** Longer legacy requests are capped; accepting a message never renews this deadline. */
    public static long deadlineFrom(long acceptedAt, long requestedTtlMs) {
        if (requestedTtlMs <= 0) throw new IllegalArgumentException("Invalid pairing lifetime");
        return Math.addExact(acceptedAt, Math.min(requestedTtlMs, MAX_TTL_MS));
    }

    public static boolean isExpired(long expiresAt, long now) {
        return expiresAt <= 0 || now >= expiresAt;
    }

    public static boolean isValidAcknowledgment(long expiresAt, long now) {
        return !isExpired(expiresAt, now) && expiresAt - now <= MAX_TTL_MS + 30_000L;
    }
}
