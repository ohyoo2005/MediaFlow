package app.mediaflow.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Seals one log line at a time (AES-256-GCM), so a torn or altered line costs only itself. */
public final class LogCipher {

    static final String PREFIX = "v1:";
    private static final int IV = 12;

    private static final Pattern DEVICE_LINK = Pattern.compile("(/sub/)[A-Za-z0-9._-]+");
    private static final Pattern USER_INFO = Pattern.compile("(?i)([a-z][a-z0-9+.-]*://)[^/\\s@]+@");
    private static final Pattern SECRET = Pattern.compile(
            "(?i)((?:token|secret|password|passwd|auth|auth_key|sign|signature|key)=|bearer\\s+|generated one:\\s*)"
                    + "[^&\\s\"']+");

    private final SecureRandom random = new SecureRandom();
    private final SecretKeySpec key;

    /** Uses the key in the file, creating it on first use; an unusable one is kept aside. */
    public LogCipher(Path file) throws IOException {
        this.key = new SecretKeySpec(load(file), "AES");
    }

    private byte[] load(Path file) throws IOException {
        if (Files.exists(file)) {
            try {
                var stored = Base64.getDecoder().decode(Files.readString(file, StandardCharsets.UTF_8).strip());
                if (stored.length == 32) return stored;
            } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException damaged) {
                // replaced below
            }
            AtomicFiles.setAside(file);
        }
        var created = new byte[32];
        random.nextBytes(created);
        AtomicFiles.writePrivate(file, Base64.getEncoder().encodeToString(created));
        return created;
    }

    /** Removes what must not be kept even encrypted: credentials inside addresses and headers. */
    public static String redact(String text) {
        String links = DEVICE_LINK.matcher(text).replaceAll("$1***");
        return SECRET.matcher(USER_INFO.matcher(links).replaceAll("$1***@")).replaceAll("$1***");
    }

    public String seal(String line) {
        try {
            var iv = new byte[IV];
            random.nextBytes(iv);
            var cipher = cipher(Cipher.ENCRYPT_MODE, iv);
            var sealed = cipher.doFinal(line.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(IV + sealed.length).put(iv).put(sealed).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** @return empty for anything this key did not seal */
    public Optional<String> open(String line) {
        if (!line.startsWith(PREFIX)) return Optional.empty();
        try {
            var bytes = Base64.getDecoder().decode(line.substring(PREFIX.length()));
            if (bytes.length <= IV) return Optional.empty();
            var cipher = cipher(Cipher.DECRYPT_MODE, Arrays.copyOf(bytes, IV));
            return Optional.of(new String(cipher.doFinal(bytes, IV, bytes.length - IV), StandardCharsets.UTF_8));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private Cipher cipher(int mode, byte[] iv) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, iv));
        return cipher;
    }
}
