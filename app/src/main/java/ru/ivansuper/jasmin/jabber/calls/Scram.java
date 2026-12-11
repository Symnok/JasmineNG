package ru.ivansuper.jasmin.jabber.calls;

import ru.ivansuper.jasmin.jabber.omemo.XmlStream;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * SASL SCRAM-SHA-1 / SCRAM-SHA-256 client (RFC 5802 / 7677) for the Jabber login, as in QipIM for Windows'
 * sasl.cpp: no channel binding ("n,,"), the server's signature checked at the end.
 */
final class Scram {
    private final String hash;   // "SHA-1" or "SHA-256"
    private final String mac;    // "HmacSHA1" or "HmacSHA256"
    private final String user;
    private final String password;
    private final String nonce;
    private final String bare;
    private byte[] serverSig;

    Scram(boolean sha256, String user, String password, String clientNonce) {
        this.hash = sha256 ? "SHA-256" : "SHA-1";
        this.mac = sha256 ? "HmacSHA256" : "HmacSHA1";
        this.user = user;
        this.password = password;
        if (clientNonce == null || clientNonce.length() == 0) {
            byte[] r = new byte[18];
            new SecureRandom().nextBytes(r);
            clientNonce = XmlStream.base64(r);
        }
        this.nonce = clientNonce;
        this.bare = "n=" + saslName(user) + ",r=" + nonce;
    }

    Scram(boolean sha256, String user, String password) {
        this(sha256, user, password, null);
    }

    String clientFirst() {
        return "n,," + bare;
    }

    /** The client's final message for the server's first one; throws with a readable reason when it is not acceptable. */
    String clientFinal(String serverFirst) throws Exception {
        Map<Character, String> a = attrs(serverFirst);
        if (a.containsKey('m')) {
            throw new Exception("the server wants a SCRAM extension");
        }
        String r = a.containsKey('r') ? a.get('r') : "";
        if (r.length() <= nonce.length() || !r.startsWith(nonce)) {
            throw new Exception("the server's SCRAM nonce is wrong");
        }
        byte[] salt = a.containsKey('s') ? XmlStream.unbase64(a.get('s')) : null;
        if (salt == null || salt.length == 0) {
            throw new Exception("the server sent no SCRAM salt");
        }
        long iters;
        try {
            iters = Long.parseLong(a.containsKey('i') ? a.get('i') : "0");
        } catch (NumberFormatException e) {
            iters = 0;
        }
        if (iters < 1 || iters > 10000000) {
            throw new Exception("the server's SCRAM iteration count is not acceptable");
        }
        byte[] salted = pbkdf2(password.getBytes(StandardCharsets.UTF_8), salt, (int) iters);
        byte[] clientKey = hmac(salted, "Client Key".getBytes(StandardCharsets.US_ASCII));
        byte[] storedKey = MessageDigest.getInstance(hash).digest(clientKey);
        String withoutProof = "c=biws,r=" + r; // biws = base64("n,,")
        byte[] authMessage = (bare + "," + serverFirst + "," + withoutProof).getBytes(StandardCharsets.UTF_8);
        byte[] sig = hmac(storedKey, authMessage);
        byte[] proof = new byte[clientKey.length];
        for (int i = 0; i < proof.length; i++) {
            proof[i] = (byte) (clientKey[i] ^ sig[i]);
        }
        serverSig = hmac(hmac(salted, "Server Key".getBytes(StandardCharsets.US_ASCII)), authMessage);
        return withoutProof + ",p=" + XmlStream.base64(proof);
    }

    boolean serverFinalOk(String serverFinal) {
        Map<Character, String> a = attrs(serverFinal);
        byte[] v = a.containsKey('v') ? XmlStream.unbase64(a.get('v')) : null;
        return serverSig != null && v != null && MessageDigest.isEqual(v, serverSig);
    }

    private byte[] hmac(byte[] key, byte[] data) throws Exception {
        Mac m = Mac.getInstance(mac);
        m.init(new SecretKeySpec(key, mac));
        return m.doFinal(data);
    }

    /** PBKDF2 with one block (the hash's length), i.e. SCRAM's Hi(). */
    private byte[] pbkdf2(byte[] pass, byte[] salt, int iters) throws Exception {
        Mac m = Mac.getInstance(mac);
        m.init(new SecretKeySpec(pass.length == 0 ? new byte[1] : pass, mac));
        if (pass.length == 0) { // an empty HMAC key is valid, but SecretKeySpec refuses it
            m = Mac.getInstance(mac);
            m.init(new SecretKeySpec(new byte[m.getMacLength()], mac));
        }
        m.update(salt);
        m.update(new byte[]{0, 0, 0, 1});
        byte[] u = m.doFinal();
        byte[] out = u.clone();
        for (int i = 1; i < iters; i++) {
            u = m.doFinal(u);
            for (int k = 0; k < out.length; k++) {
                out[k] ^= u[k];
            }
        }
        return out;
    }

    /** SCRAM attribute escaping of the user name: '=' and ',' (RFC 5802 5.1). */
    private static String saslName(String s) {
        return s.replace("=", "=3D").replace(",", "=2C");
    }

    private static Map<Character, String> attrs(String msg) {
        Map<Character, String> m = new HashMap<>();
        int i = 0;
        while (i < msg.length()) {
            int c = msg.indexOf(',', i);
            if (c < 0) {
                c = msg.length();
            }
            if (c - i >= 2 && msg.charAt(i + 1) == '=') {
                m.put(msg.charAt(i), msg.substring(i + 2, c));
            }
            i = c + 1;
        }
        return m;
    }
}
