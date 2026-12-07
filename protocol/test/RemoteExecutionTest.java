import org.junit.Test;
import org.onemoresecret.protocol.*;
import java.io.*;
import java.security.*;
import java.util.*;
import static org.junit.Assert.*;

public class RemoteExecutionTest {
    private RemoteExecution.Enrollment enrollment() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048);
        return new RemoteExecution.Enrollment(UUID.randomUUID().toString(), "Lock", "Desktop", "a".repeat(64), "b".repeat(64),
                List.of("wss://relay.example.com"), OmsProtocol.random(32), OmsProtocol.random(32), generator.generateKeyPair().getPublic().getEncoded(), OmsProtocol.random(32), OmsProtocol.random(32));
    }
    @Test public void enrollmentRoundTripAndStrictBounds() throws Exception {
        var e = enrollment(); byte[] encoded = RemoteExecution.encode(e); var decoded = RemoteExecution.decode(encoded);
        assertEquals(e.id, decoded.id); assertArrayEquals(e.scriptKey, decoded.scriptKey); assertEquals(e.relays, decoded.relays);
        assertThrows(IOException.class, () -> RemoteExecution.decode(Arrays.copyOf(encoded, encoded.length - 1)));
        assertThrows(IOException.class, () -> RemoteExecution.decode(Arrays.copyOf(encoded, encoded.length + 1)));
        assertThrows(IOException.class, () -> RemoteExecution.decode(new byte[65537]));
        decoded.wipe(); assertArrayEquals(new byte[32], decoded.scriptKey);
    }
    @Test public void capsuleIsBoundToActionAndSnapshot() throws Exception {
        var e = enrollment(); KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA"); generator.initialize(2048); var receiver = generator.generateKeyPair();
        e = new RemoteExecution.Enrollment(e.id, e.name, e.machine, e.topic, e.receiver, e.relays, e.psk, e.senderKey, receiver.getPublic().getEncoded(), e.digest, e.scriptKey);
        byte[] capsule = RemoteExecution.capsule(e); var enrollment = e;
        assertArrayEquals(e.scriptKey, RemoteExecution.openCapsule(receiver.getPrivate(), e.id, e.digest, capsule));
        assertThrows(IOException.class, () -> RemoteExecution.openCapsule(receiver.getPrivate(), UUID.randomUUID().toString(), enrollment.digest, capsule));
        assertThrows(IOException.class, () -> RemoteExecution.openCapsule(receiver.getPrivate(), enrollment.id, new byte[32], capsule));
    }
    @Test public void digestBindsAllExecutionSettings() throws Exception {
        byte[] encrypted = new byte[RemoteExecution.MAX_SCRIPT + 4096];
        byte[] baseline = RemoteExecution.digest(encrypted, "/bin/sh", List.of("-e"), "/work", 60);
        assertFalse(Arrays.equals(baseline, RemoteExecution.digest(encrypted, "/bin/bash", List.of("-e"), "/work", 60)));
        assertFalse(Arrays.equals(baseline, RemoteExecution.digest(encrypted, "/bin/sh", List.of(), "/work", 60)));
        assertFalse(Arrays.equals(baseline, RemoteExecution.digest(encrypted, "/bin/sh", List.of("-e"), "/other", 60)));
        assertFalse(Arrays.equals(baseline, RemoteExecution.digest(encrypted, "/bin/sh", List.of("-e"), "/work", 61)));
        encrypted[0] = 1; assertFalse(Arrays.equals(baseline, RemoteExecution.digest(encrypted, "/bin/sh", List.of("-e"), "/work", 60)));
    }
    @Test public void authorizationHasShortBoundedLifetime() throws Exception {
        String action = UUID.randomUUID().toString(), execution = UUID.randomUUID().toString();
        RemoteExecution.validateAuthorization(action, execution, 1000, 1045, 1001);
        assertThrows(IOException.class, () -> RemoteExecution.validateAuthorization(action, execution, 1000, 1045, 1045));
        assertThrows(IOException.class, () -> RemoteExecution.validateAuthorization(action, execution, 1000, 1061, 1001));
        assertThrows(IOException.class, () -> RemoteExecution.validateAuthorization(action, "../../bad", 1000, 1045, 1001));
        assertThrows(IOException.class, () -> RemoteExecution.validateAuthorization(action, execution, 1100, 1145, 1001));
    }
}
