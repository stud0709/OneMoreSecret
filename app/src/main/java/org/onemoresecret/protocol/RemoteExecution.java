package org.onemoresecret.protocol;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.*;
import javax.crypto.Cipher;

/** Shared remote-action enrollment and release codec. Enrollment MUST be inside an OMS RSA envelope. */
public final class RemoteExecution {
    public static final int APPLICATION_ENROLLMENT = 14;
    public static final int MAX_SCRIPT = 1024 * 1024;
    private RemoteExecution() {}

    public static final class Enrollment {
        public final String id, name, machine, topic, receiver;
        public final List<String> relays;
        public final byte[] psk, senderKey, receiverRsa, digest, scriptKey;
        public Enrollment(String id, String name, String machine, String topic, String receiver,
                          List<String> relays, byte[] psk, byte[] senderKey, byte[] receiverRsa, byte[] digest, byte[] scriptKey) {
            this.id = id; this.name = name; this.machine = machine; this.topic = topic; this.receiver = receiver;
            this.relays = List.copyOf(relays); this.psk = psk; this.senderKey = senderKey;
            this.receiverRsa = receiverRsa; this.digest = digest; this.scriptKey = scriptKey;
        }
        public void wipe() { Arrays.fill(scriptKey, (byte) 0); Arrays.fill(senderKey, (byte) 0); Arrays.fill(psk, (byte) 0); }
    }

    public static boolean validId(String id) {
        return id != null && id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    }
    public static void validate(Enrollment e) throws IOException {
        if (!validId(e.id) || e.name.trim().isEmpty() || e.name.length() > 128 || e.machine.trim().isEmpty() || e.machine.length() > 128
                || !e.topic.matches("[0-9a-f]{64}") || !e.receiver.matches("[0-9a-f]{64}")
                || e.psk.length != 32 || e.senderKey.length != 32 || e.digest.length != 32 || e.scriptKey.length != 32)
            throw new IOException("Invalid remote-action enrollment");
        // Reuse the strict relay URL/count validation of the pairing codec.
        NostrPairing.create(e.topic, e.psk, 60, 86400, e.relays);
        try { publicKey(e.receiverRsa); } catch (GeneralSecurityException ex) { throw new IOException("Invalid receiver key", ex); }
    }
    public static RSAPublicKey publicKey(byte[] encoded) throws GeneralSecurityException {
        RSAPublicKey key = (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(encoded));
        if (key.getModulus().bitLength() < 2048 || key.getModulus().bitLength() > 4096) throw new InvalidKeyException("Invalid RSA key size");
        return key;
    }
    private static void string(DataOutputStream out, String s) throws IOException { OmsProtocol.writeBlob(out, s.getBytes(StandardCharsets.UTF_8)); }
    private static String string(DataInputStream in, int max) throws IOException { return new String(OmsProtocol.readBlob(in, max), StandardCharsets.UTF_8); }
    public static byte[] encode(Enrollment e) throws IOException {
        validate(e);
        ByteArrayOutputStream b = new ByteArrayOutputStream(); DataOutputStream d = new DataOutputStream(b);
        string(d, e.id); string(d, e.name); string(d, e.machine); string(d, e.topic); string(d, e.receiver);
        d.writeShort(e.relays.size()); for (String relay : e.relays) string(d, relay);
        for (byte[] value : List.of(e.psk, e.senderKey, e.receiverRsa, e.digest, e.scriptKey)) OmsProtocol.writeBlob(d, value);
        return b.toByteArray();
    }
    public static Enrollment decode(byte[] bytes) throws IOException {
        if (bytes.length > 65536) throw new IOException("Enrollment too large");
        DataInputStream d = new DataInputStream(new ByteArrayInputStream(bytes));
        String id = string(d, 36), name = string(d, 512), machine = string(d, 512), topic = string(d, 64), receiver = string(d, 64);
        int count = d.readUnsignedShort(); if (count < 1 || count > 32) throw new IOException("Invalid relay count");
        List<String> relays = new ArrayList<>(); for (int i = 0; i < count; i++) relays.add(string(d, 2048));
        Enrollment e = new Enrollment(id, name, machine, topic, receiver, relays, OmsProtocol.readBlob(d, 32),
                OmsProtocol.readBlob(d, 32), OmsProtocol.readBlob(d, 1024), OmsProtocol.readBlob(d, 32), OmsProtocol.readBlob(d, 32));
        try { validate(e); if (d.read() != -1) throw new IOException("Trailing enrollment data"); return e; }
        catch (Exception ex) { e.wipe(); throw ex; }
    }
    public static byte[] capsule(Enrollment e) throws GeneralSecurityException {
        byte[] plain = new byte[100];
        System.arraycopy(e.id.getBytes(StandardCharsets.US_ASCII), 0, plain, 0, 36);
        System.arraycopy(e.digest, 0, plain, 36, 32); System.arraycopy(e.scriptKey, 0, plain, 68, 32);
        try { return OmsProtocol.rsa(Cipher.ENCRYPT_MODE, publicKey(e.receiverRsa), plain); }
        finally { Arrays.fill(plain, (byte) 0); }
    }
    public static byte[] openCapsule(PrivateKey receiver, String id, byte[] digest, byte[] capsule) throws IOException {
        byte[] plain = OmsProtocol.rsa(Cipher.DECRYPT_MODE, receiver, capsule);
        try {
            if (plain.length != 100 || !id.equals(new String(plain, 0, 36, StandardCharsets.US_ASCII))
                    || !MessageDigest.isEqual(digest, Arrays.copyOfRange(plain, 36, 68))) throw new IOException("Capsule does not match armed action");
            return Arrays.copyOfRange(plain, 68, 100);
        } finally { Arrays.fill(plain, (byte) 0); }
    }
    public static byte[] digest(byte[] encryptedScript, String interpreter, List<String> arguments, String cwd, int timeout) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream(); DataOutputStream d = new DataOutputStream(b);
        string(d, "OMS remote execution"); d.writeInt(encryptedScript.length); d.write(encryptedScript); string(d, interpreter);
        d.writeInt(arguments.size()); for (String argument : arguments) string(d, argument);
        string(d, cwd); d.writeInt(timeout);
        try { return MessageDigest.getInstance("SHA-256").digest(b.toByteArray()); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    /** Authorizations cannot extend the transport's freshness window. */
    public static void validateAuthorization(String id, String executionId, long createdAt, long expiresAt, long now) throws IOException {
        if (!validId(id) || !validId(executionId) || createdAt < now - 60 || createdAt > now + 30
                || expiresAt <= now || expiresAt <= createdAt || expiresAt > createdAt + 60) throw new IOException("Invalid or expired execution authorization");
    }
}
