package app.chack;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONException;
import org.json.JSONObject;

/** Format shared with mac/Sources/Core.swift. Change both together. */
final class Vault {
    static final int MAX_BYTES = 200_000;
    static final int MAX_IMAGE = 6_000_000;  // base64 of this fits Lan.MAX_FRAME
    final byte[] enc;  // both stay on the device; only someone with the same email and password can make them
    final byte[] id;

    Vault(byte[] enc, byte[] id) { this.enc = enc; this.id = id; }

    static String normalizeEmail(String email) { return email.trim().toLowerCase(Locale.ROOT); }

    /** Slow on purpose (about a second or more). Call off the main thread. */
    static Vault derive(String email, String password) throws GeneralSecurityException {
        byte[] pw = Normalizer.normalize(password, Normalizer.Form.NFC).getBytes(StandardCharsets.UTF_8);
        byte[] salt = ("chack:v1:" + normalizeEmail(email)).getBytes(StandardCharsets.UTF_8);
        // PBKDF2-HMAC-SHA256, single 32-byte block. Written out because providers disagree on non-ASCII passwords.
        Mac mac = hmac(pw);
        mac.update(salt);
        byte[] u = mac.doFinal(new byte[] {0, 0, 0, 1});
        byte[] master = u.clone();
        for (int i = 1; i < 600_000; i++) {
            mac.update(u);
            mac.doFinal(u, 0);
            for (int j = 0; j < 32; j++) master[j] ^= u[j];
        }
        return new Vault(sub(master, "enc"), sub(master, "id"));
    }

    private static Mac hmac(byte[] key) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac;
    }

    private static byte[] sub(byte[] master, String label) throws GeneralSecurityException {
        return hmac(master).doFinal(label.getBytes(StandardCharsets.UTF_8));
    }

    /** Same text gives the same id on every device, so re-copying moves a clip up instead of duplicating it. */
    String clipId(String text) throws GeneralSecurityException { return hex(hmac(id).doFinal(text.getBytes(StandardCharsets.UTF_8))); }

    String imageId(byte[] image) throws GeneralSecurityException {
        Mac mac = hmac(id);
        mac.update("image\0".getBytes(StandardCharsets.UTF_8));
        return hex(mac.doFinal(image));
    }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder();
        for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b));
        return s.substring(0, 40);
    }

    /** Payload keys: x text or image label, n device name, i device id, m image type, h image thumbnail. */
    String seal(JSONObject payload, String clipId) throws GeneralSecurityException {
        return seal(payload.toString().getBytes(StandardCharsets.UTF_8), clipId);
    }


    private String seal(byte[] plain, String aad) throws GeneralSecurityException {
        byte[] nonce = new byte[12];
        new SecureRandom().nextBytes(nonce);
        byte[] sealed = cipher(Cipher.ENCRYPT_MODE, nonce, aad).doFinal(plain);
        byte[] out = Arrays.copyOf(nonce, 12 + sealed.length);
        System.arraycopy(sealed, 0, out, 12, sealed.length);
        return Base64.getEncoder().encodeToString(out);
    }

    /** Null when the data wasn't written with this account's password. */
    JSONObject open(String c, String clipId) {
        try {
            return new JSONObject(new String(unseal(c, clipId), StandardCharsets.UTF_8));
        } catch (GeneralSecurityException | JSONException | RuntimeException e) {
            return null;
        }
    }

    private byte[] unseal(String c, String aad) throws GeneralSecurityException {
        byte[] in = Base64.getDecoder().decode(c);
        return cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(in, 12), aad).doFinal(in, 12, in.length - 12);
    }

    private Cipher cipher(int mode, byte[] nonce, String aad) throws GeneralSecurityException {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(mode, new SecretKeySpec(enc, "AES"), new GCMParameterSpec(128, nonce));
        c.updateAAD(aad.getBytes(StandardCharsets.UTF_8));
        return c;
    }
}
