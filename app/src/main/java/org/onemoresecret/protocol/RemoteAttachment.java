package org.onemoresecret.protocol;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.*;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** v1 remote-result attachments: raw AES-256-GCM ciphertext/tag, metadata bound as AAD. */
public final class RemoteAttachment {
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    public static final int MAX_COUNT = 4;
    public static final int MAX_RESULT_BYTES = 9000;
    private RemoteAttachment() {}

    public static String name(String value) {
        if (value == null || value.isBlank() || value.equals(".") || value.equals("..") || value.length() > 128
                || value.chars().anyMatch(c -> c < 32 || c == 127 || "\\/:*?\"<>|".indexOf(c) >= 0))
            throw new IllegalArgumentException("Invalid attachment name");
        return value;
    }
    public static String mime(String value) {
        if (value == null || value.length() > 100 || !value.matches("[a-z0-9!#$&^_.+-]+/[a-z0-9!#$&^_.+-]+"))
            throw new IllegalArgumentException("Invalid attachment MIME type");
        return value;
    }
    public static URI url(String value) {
        URI uri = URI.create(value);
        if (value.length() > 1024 || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null)
            throw new IllegalArgumentException("Attachment URLs must use HTTPS without credentials or fragments");
        return uri;
    }
    private static byte[] aad(String execution, String id, String filename, String mimetype, long size) throws IOException {
        if (!RemoteExecution.validId(execution) || !RemoteExecution.validId(id) || size < 0 || size > MAX_BYTES)
            throw new IllegalArgumentException("Invalid attachment metadata");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream out = new DataOutputStream(bytes);
        for (String value : new String[]{"OMS remote attachment v1", execution, id, name(filename), mime(mimetype)})
            OmsProtocol.writeBlob(out, value.getBytes(StandardCharsets.UTF_8));
        out.writeLong(size); return bytes.toByteArray();
    }
    public static byte[] crypt(int mode, byte[] input, byte[] key, byte[] nonce,
                               String execution, String id, String name, String mime, long size) throws IOException, GeneralSecurityException {
        if (key.length != 32 || nonce.length != 12 || input.length != size + (mode == Cipher.DECRYPT_MODE ? 16 : 0))
            throw new IllegalArgumentException("Invalid attachment encryption parameters");
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(aad(execution, id, name, mime, size)); return cipher.doFinal(input);
    }
    public static String sha256(byte[] input) {
        try {
            StringBuilder hex = new StringBuilder(64);
            for (byte b : MessageDigest.getInstance("SHA-256").digest(input)) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
            return hex.toString();
        }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
}
