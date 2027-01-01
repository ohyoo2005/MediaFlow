package io.github.ohyoo2005.mediaflow.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * What the owner signs in with. In order of precedence: the token fixed in the configuration file; the
 * password the owner chose (only its salted hash is stored); the generated initial password, which may
 * do nothing but be replaced.
 */
public final class AdminCredential {

    private static final String FILE = "admin-password";
    private static final String SCHEME = "pbkdf2";
    private static final int ITERATIONS = 210_000;
    private static final int MINIMUM = 8;
    private static final int MAXIMUM = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Path data;
    private final String configured;
    /** The generated password while it is still in force, else empty. */
    private String initial = "";
    /** Digest of the last password that matched: pages poll, and hashing is deliberately slow. */
    private byte[] verified;

    /**
     * @param configured the token from the configuration file, or empty
     * @param generate   create an initial password when there is none
     */
    public AdminCredential(Path data, String configured, boolean generate) throws IOException {
        this.data = data;
        this.configured = configured;
        if (!configured.isEmpty()) return;
        if (Files.exists(file())) {
            Files.deleteIfExists(data.resolve("admin-token")); // left over if a change was interrupted
        } else {
            initial = generate ? Desktop.adminToken(data) : Desktop.readToken(data).orElse("");
        }
    }

    private Path file() {
        return data.resolve(FILE);
    }

    /** False when nothing protects the management interface, which is then for this machine only. */
    public synchronized boolean enabled() {
        return !configured.isEmpty() || !initial.isEmpty() || Files.exists(file());
    }

    /** False when the configuration file fixes it. */
    public synchronized boolean changeable() {
        return configured.isEmpty() && enabled();
    }

    public synchronized Optional<String> initialPassword() {
        return initial.isEmpty() ? Optional.empty() : Optional.of(initial);
    }

    public synchronized boolean matches(String presented) {
        if (presented == null || presented.isEmpty() || presented.length() > MAXIMUM) return false;
        if (!configured.isEmpty()) return same(configured, presented);
        if (!initial.isEmpty()) return same(initial, presented);
        byte[] digest = digest(presented);
        if (verified != null && MessageDigest.isEqual(verified, digest)) return true;
        if (!matchesStored(presented)) return false;
        verified = digest;
        return true;
    }

    /**
     * @throws IllegalArgumentException when the password is not acceptable
     * @throws IOException              when it cannot be stored; the previous one stays in force
     */
    public synchronized void choose(String password) throws IOException {
        if (!changeable()) throw new IllegalStateException("the token is set in the configuration file");
        if (password == null || password.length() < MINIMUM || password.length() > MAXIMUM) {
            throw new IllegalArgumentException("the password needs " + MINIMUM + " to " + MAXIMUM + " characters");
        }
        if (!password.matches("[\\x21-\\x7e]+")) {
            throw new IllegalArgumentException("the password may use letters, digits and symbols, without spaces");
        }
        if (password.chars().distinct().count() < 3 || password.equals(initial)) {
            throw new IllegalArgumentException("the password is too simple");
        }
        var salt = new byte[16];
        RANDOM.nextBytes(salt);
        var base64 = Base64.getEncoder();
        AtomicFiles.writePrivate(file(), SCHEME + "$" + ITERATIONS + "$" + base64.encodeToString(salt) + "$"
                + base64.encodeToString(hash(password, salt, ITERATIONS)));
        initial = "";
        verified = digest(password);
        Files.deleteIfExists(data.resolve("admin-token"));
    }

    /** For a forgotten password, from this machine only: a new initial one replaces it. */
    public synchronized String reset() throws IOException {
        if (!configured.isEmpty()) throw new IllegalStateException("the token is set in the configuration file");
        String created = Desktop.replaceAdminToken(data);
        Files.deleteIfExists(file());
        initial = created;
        verified = null;
        return created;
    }

    /** A damaged file matches nothing: it must never turn into a weaker password. */
    private boolean matchesStored(String presented) {
        try {
            var parts = Files.readString(file(), StandardCharsets.UTF_8).strip().split("\\$");
            if (parts.length != 4 || !parts[0].equals(SCHEME)) return false;
            int iterations = Integer.parseInt(parts[1]);
            if (iterations < ITERATIONS || iterations > 10 * ITERATIONS) return false;
            var base64 = Base64.getDecoder();
            return MessageDigest.isEqual(base64.decode(parts[3]),
                    hash(presented, base64.decode(parts[2]), iterations));
        } catch (IOException | IllegalArgumentException e) {
            return false;
        }
    }

    private static byte[] hash(String password, byte[] salt, int iterations) {
        var spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 is part of every Java runtime", e);
        } finally {
            spec.clearPassword();
        }
    }

    private static byte[] digest(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is part of every Java runtime", e);
        }
    }

    private static boolean same(String expected, String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
