package org.onemoresecret.protocol;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Durable management is deliberately separate from the 45-second execution authorization. */
public final class RemoteManagement {
    public static final int KIND = 30078;
    public static final long RETENTION_SECONDS = 30L * 24 * 3600;
    private RemoteManagement() {}

    /** RFC 5869 HKDF-SHA256, empty salt, action-scoped info, one output block. */
    public static byte[] key(byte[] psk, String actionId) {
        if (psk.length != 32 || !RemoteExecution.validId(actionId)) throw new IllegalArgumentException("Invalid management identity");
        byte[] prk = null;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(new byte[32], "HmacSHA256")); prk = mac.doFinal(psk);
            mac.init(new SecretKeySpec(prk, "HmacSHA256"));
            mac.update(("OMS remote management v1" + actionId).getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(new byte[]{1});
        } catch (java.security.GeneralSecurityException ex) { throw new IllegalStateException(ex); }
        finally { if (prk != null) Arrays.fill(prk, (byte)0); }
    }

    public static byte[] decrypt(byte[] content, byte[] key, String topic, String author, long createdAt, long now) {
        if (createdAt < now - RETENTION_SECONDS || createdAt > now + 30 || content.length > 8192)
            throw new IllegalArgumentException("Expired or oversized management message");
        // The signed management event has its own bounded lifetime; execution transport is unchanged.
        return NostrTransport.decrypt(content, key, topic, author, createdAt, createdAt);
    }

    public static void validateCommand(String id, String operation, String change, long expectedRevision) {
        if (!RemoteExecution.validId(id) || !RemoteExecution.validId(operation) || expectedRevision < 0 ||
                !("enable".equals(change) || "disable".equals(change) || "delete".equals(change)))
            throw new IllegalArgumentException("Invalid management command");
    }
}
