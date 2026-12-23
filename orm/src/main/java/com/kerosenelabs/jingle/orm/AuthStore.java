package com.kerosenelabs.jingle.orm;

import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Table;
import org.jooq.exception.DataAccessException;
import org.jooq.impl.SQLDataType;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.jooq.impl.DSL.*;

/**
 * Built-in user and session store backed by the project's {@link JdbcStorage} database.
 * Uses PBKDF2-HMAC-SHA256 with random per-user salts for passwords and SHA-256 hashes for
 * opaque session tokens—no external dependencies required.
 */
public final class AuthStore {
    static final int ITERATIONS = 600_000;
    private static final int MIN_ITERATIONS = 100_000;
    private static final int MAX_ITERATIONS = 1_000_000;
    private static final int MAX_SESSIONS_PER_USER = 32;
    private static final int KEY_BITS = 256;
    private static final int SALT_BYTES = 16;
    private static final int TOKEN_BYTES = 32;
    public static final int MAX_PASSWORD_LENGTH = 256;
    private static final String HASH_PREFIX = "pbkdf2";

    private static final Table<?> USERS = table(name("_jingle_users"));
    private static final Field<String> USER_ID = field(name("id"), String.class);
    private static final Field<String> USER_EMAIL = field(name("email"), String.class);
    private static final Field<String> USER_PASSWORD_HASH = field(name("password_hash"), String.class);
    private static final Field<String> USER_ROLE = field(name("role"), String.class);
    private static final Field<String> USER_CREATED_AT = field(name("created_at"), String.class);

    private static final Table<?> SESSIONS = table(name("_jingle_sessions"));
    private static final Field<String> SESSION_TOKEN_HASH = field(name("token_hash"), String.class);
    private static final Field<String> SESSION_USER_ID = field(name("user_id"), String.class);
    private static final Field<String> SESSION_EXPIRES_AT = field(name("expires_at"), String.class);

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] DUMMY_SALT = new byte[SALT_BYTES];
    private static final byte[] DUMMY_HASH = new byte[KEY_BITS / 8];

    static {
        RANDOM.nextBytes(DUMMY_SALT);
        RANDOM.nextBytes(DUMMY_HASH);
    }

    private final JdbcStorage storage;

    /**
     * Public user projection—never contains a password hash.
     *
     * @param id    unique user UUID string
     * @param email normalized lowercase email address
     * @param role  normalized lowercase role name (for example {@code "user"} or {@code "admin"})
     */
    public record User(String id, String email, String role) {}

    /**
     * Creates an {@link AuthStore} backed by {@code storage}.
     *
     * @param storage JDBC storage instance owning the auth tables
     */
    AuthStore(JdbcStorage storage) {
        this.storage = storage;
    }

    /**
     * Creates {@code _jingle_users} and {@code _jingle_sessions} if they do not already exist.
     *
     * @throws IOException if the database connection or DDL execution fails
     */
    public void initialize() throws IOException {
        try (var db = storage.openConnection(true)) {
            ensureTables(storage.dsl(db));
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not initialize auth tables.", failure);
        }
    }

    /**
     * Ensures {@code _jingle_users} and {@code _jingle_sessions} tables exist in the database.
     *
     * @param sql active jOOQ context
     */
    static void ensureTables(DSLContext sql) {
        sql.createTableIfNotExists(USERS)
                .column(USER_ID.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(USER_EMAIL.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(USER_PASSWORD_HASH.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(USER_ROLE.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(USER_CREATED_AT.getName(), SQLDataType.VARCHAR.nullable(false))
                .primaryKey(USER_ID)
                .unique(USER_EMAIL)
                .execute();
        sql.createTableIfNotExists(SESSIONS)
                .column(SESSION_TOKEN_HASH.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(SESSION_USER_ID.getName(), SQLDataType.VARCHAR.nullable(false))
                .column(SESSION_EXPIRES_AT.getName(), SQLDataType.VARCHAR.nullable(false))
                .primaryKey(SESSION_TOKEN_HASH)
                .constraint(foreignKey(SESSION_USER_ID).references(USERS, USER_ID).onDeleteCascade())
                .execute();
    }

    /**
     * Checks whether at least one user exists in {@code _jingle_users}.
     *
     * @return {@code true} if one or more users exist, {@code false} if empty or unavailable
     * @throws IOException if the underlying check unexpectedly fails
     */
    public boolean hasUsers() throws IOException {
        try (var db = storage.openConnection(false)) {
            var sql = storage.dsl(db);
            return sql.fetchCount(USERS) > 0;
        } catch (Exception missingOrClosed) {
            return false;
        }
    }

    /**
     * Registers a new user with a normalized email, hashed password, and role.
     *
     * @param email    user email address
     * @param password plaintext password (1 to {@link #MAX_PASSWORD_LENGTH} characters)
     * @param role     user role (defaults to {@code "user"} when blank)
     * @return the newly created public user projection
     * @throws IOException              if the user already exists or cannot be persisted
     * @throws IllegalArgumentException if email or password validation fails
     */
    public User addUser(String email, String password, String role) throws IOException {
        String normalizedEmail = normalizeEmail(email);
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Password must not be empty.");
        }
        if (password.length() > MAX_PASSWORD_LENGTH) {
            throw new IllegalArgumentException("Password must not exceed " + MAX_PASSWORD_LENGTH + " characters.");
        }
        String normalizedRole = (role == null || role.isBlank()) ? "user" : role.strip().toLowerCase(Locale.ROOT);
        String id = UUID.randomUUID().toString();
        String hash = hashPassword(password);
        String createdAt = Instant.now().toString();
        try (var db = storage.openConnection(true)) {
            var sql = storage.dsl(db);
            ensureTables(sql);
            sql.insertInto(USERS)
                    .set(USER_ID, id)
                    .set(USER_EMAIL, normalizedEmail)
                    .set(USER_PASSWORD_HASH, hash)
                    .set(USER_ROLE, normalizedRole)
                    .set(USER_CREATED_AT, createdAt)
                    .execute();
            return new User(id, normalizedEmail, normalizedRole);
        } catch (Exception failure) {
            throw new IOException("Could not add user " + normalizedEmail + " (already exists or database unavailable).", failure);
        }
    }

    /**
     * Lists all registered users ordered alphabetically by email.
     *
     * @return immutable list of public user projections
     * @throws IOException if the user table cannot be queried
     */
    public List<User> listUsers() throws IOException {
        try (var db = storage.openConnection(false)) {
            var sql = storage.dsl(db);
            return sql.select(USER_ID, USER_EMAIL, USER_ROLE)
                    .from(USERS)
                    .orderBy(USER_EMAIL)
                    .fetch(row -> new User(row.get(USER_ID), row.get(USER_EMAIL), row.get(USER_ROLE)));
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not list users.", failure);
        }
    }

    /**
     * Deletes a user by email along with all of their active sessions.
     *
     * @param email user email address
     * @return {@code true} if the user existed and was removed
     * @throws IOException if the deletion fails
     */
    public boolean removeUser(String email) throws IOException {
        String normalizedEmail = normalizeEmail(email);
        try (var db = storage.openConnection(false)) {
            var sql = storage.dsl(db);
            return sql.transactionResult(tx -> {
                var inner = using(tx);
                String id = inner.select(USER_ID).from(USERS).where(USER_EMAIL.eq(normalizedEmail)).fetchOne(USER_ID);
                if (id == null) return false;
                inner.deleteFrom(SESSIONS).where(SESSION_USER_ID.eq(id)).execute();
                return inner.deleteFrom(USERS).where(USER_ID.eq(id)).execute() > 0;
            });
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not remove user " + normalizedEmail + ".", failure);
        }
    }

    /**
     * Verifies credentials against stored PBKDF2 password hashes using constant-time work on misses.
     *
     * @param email    user email address
     * @param password plaintext password
     * @return matching {@link User} if credentials are valid, otherwise empty
     * @throws IOException if the database query fails
     */
    public Optional<User> authenticate(String email, String password) throws IOException {
        if (email == null || password == null || password.isEmpty() || password.length() > MAX_PASSWORD_LENGTH) {
            return Optional.empty();
        }
        String normalizedEmail = tryNormalizeEmail(email);
        if (normalizedEmail == null) {
            dummyVerify(password);
            return Optional.empty();
        }
        try (var db = storage.openConnection(false)) {
            var sql = storage.dsl(db);
            var row = sql.select(USER_ID, USER_EMAIL, USER_PASSWORD_HASH, USER_ROLE)
                    .from(USERS)
                    .where(USER_EMAIL.eq(normalizedEmail))
                    .fetchOptional();
            if (row.isEmpty()) {
                dummyVerify(password);
                return Optional.empty();
            }
            var record = row.get();
            if (!verifyPassword(password, record.get(USER_PASSWORD_HASH))) return Optional.empty();
            return Optional.of(new User(record.get(USER_ID), record.get(USER_EMAIL), record.get(USER_ROLE)));
        } catch (DataAccessException | SQLException failure) {
            if (isMissingAuthTable(failure)) {
                dummyVerify(password);
                return Optional.empty();
            }
            throw new IOException("Could not authenticate user.", failure);
        }
    }

    /**
     * Creates a new opaque session token for {@code user}, evicting expired or oldest excess sessions.
     *
     * @param user authenticated user
     * @param ttl  session lifetime duration
     * @return raw URL-safe Base64 session token to present to the client
     * @throws IOException if the session cannot be persisted
     */
    public String createSession(User user, Duration ttl) throws IOException {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        String rawToken = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String tokenHash = sha256(rawToken);
        Instant now = Instant.now();
        String expiresAt = now.plus(ttl).toString();
        try (var db = storage.openConnection(false)) {
            var sql = storage.dsl(db);
            sql.deleteFrom(SESSIONS).where(SESSION_EXPIRES_AT.lt(now.toString())).execute();
            var existing = sql.select(SESSION_TOKEN_HASH)
                    .from(SESSIONS)
                    .where(SESSION_USER_ID.eq(user.id()))
                    .orderBy(SESSION_EXPIRES_AT.asc())
                    .fetch(SESSION_TOKEN_HASH);
            if (existing.size() >= MAX_SESSIONS_PER_USER) {
                var toEvict = existing.subList(0, existing.size() - MAX_SESSIONS_PER_USER + 1);
                sql.deleteFrom(SESSIONS).where(SESSION_TOKEN_HASH.in(toEvict)).execute();
            }
            sql.insertInto(SESSIONS)
                    .set(SESSION_TOKEN_HASH, tokenHash)
                    .set(SESSION_USER_ID, user.id())
                    .set(SESSION_EXPIRES_AT, expiresAt)
                    .execute();
            return rawToken;
        } catch (DataAccessException | SQLException failure) {
            throw new IOException("Could not create session.", failure);
        }
    }

    /**
     * Looks up a valid, non-expired session by its raw token, deleting it if expired.
     *
     * @param rawToken raw session token
     * @return the owning {@link User}, or empty if missing or expired
     * @throws IOException if the database query fails
     */
    public Optional<User> findSession(String rawToken) throws IOException {
        if (rawToken == null || rawToken.isBlank() || rawToken.length() > MAX_PASSWORD_LENGTH) return Optional.empty();
        String tokenHash = sha256(rawToken);
        try (var db = storage.openConnection(false)) {
            var sql = storage.dsl(db);
            var row = sql.select(USER_ID, USER_EMAIL, USER_ROLE, SESSION_EXPIRES_AT)
                    .from(SESSIONS)
                    .join(USERS).on(SESSION_USER_ID.eq(USER_ID))
                    .where(SESSION_TOKEN_HASH.eq(tokenHash))
                    .fetchOptional();
            if (row.isEmpty()) return Optional.empty();
            var record = row.get();
            if (Instant.parse(record.get(SESSION_EXPIRES_AT)).isBefore(Instant.now())) {
                deleteSessionRow(sql, tokenHash);
                return Optional.empty();
            }
            return Optional.of(new User(record.get(USER_ID), record.get(USER_EMAIL), record.get(USER_ROLE)));
        } catch (DataAccessException | SQLException failure) {
            if (isMissingAuthTable(failure)) return Optional.empty();
            throw new IOException("Could not verify session.", failure);
        }
    }

    /**
     * Revokes the session matching {@code rawToken}, if present.
     *
     * @param rawToken raw session token
     * @throws IOException if the deletion fails
     */
    public void deleteSession(String rawToken) throws IOException {
        if (rawToken == null || rawToken.isBlank() || rawToken.length() > MAX_PASSWORD_LENGTH) return;
        String tokenHash = sha256(rawToken);
        try (var db = storage.openConnection(false)) {
            deleteSessionRow(storage.dsl(db), tokenHash);
        } catch (DataAccessException | SQLException failure) {
            if (isMissingAuthTable(failure)) return;
            throw new IOException("Could not delete session.", failure);
        }
    }

    /**
     * Returns whether {@code failure} or any cause in its chain indicates missing auth tables or an
     * unopened/missing SQLite database file.
     *
     * @param failure exception thrown during a database query
     * @return {@code true} if the failure represents missing auth storage rather than a hard error
     */
    private static boolean isMissingAuthTable(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            String msg = cause.getMessage();
            if (msg != null && (msg.contains("_jingle_users") || msg.contains("_jingle_sessions")
                    || msg.toLowerCase(Locale.ROOT).contains("does not exist")
                    || msg.toLowerCase(Locale.ROOT).contains("no such table")
                    || msg.toLowerCase(Locale.ROOT).contains("cannot open")
                    || msg.toLowerCase(Locale.ROOT).contains("unable to open")
                    || msg.toLowerCase(Locale.ROOT).contains("sqlite_cantopen"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Deletes a single session row matching the SHA-256 token hash.
     *
     * @param sql       active jOOQ context
     * @param tokenHash lowercase hex SHA-256 digest of the raw session token
     */
    private static void deleteSessionRow(DSLContext sql, String tokenHash) {
        sql.deleteFrom(SESSIONS).where(SESSION_TOKEN_HASH.eq(tokenHash)).execute();
    }

    /**
     * Attempts to trim and lowercase an email address, returning {@code null} if invalid.
     *
     * @param email candidate email string
     * @return normalized email, or {@code null} if null, blank, longer than 254 chars, or missing {@code '@'}
     */
    private static String tryNormalizeEmail(String email) {
        if (email == null || email.isBlank() || email.length() > 254 || !email.contains("@")) return null;
        return email.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * Trims and lowercases an email address, throwing if it fails basic validity checks.
     *
     * @param email candidate email string
     * @return normalized email address
     * @throws IllegalArgumentException if {@code email} is null, blank, over 254 characters, or lacks {@code '@'}
     */
    private static String normalizeEmail(String email) {
        String normalized = tryNormalizeEmail(email);
        if (normalized == null) {
            throw new IllegalArgumentException("Enter a valid email address.");
        }
        return normalized;
    }

    /**
     * Runs a PBKDF2 derivation against random dummy salt/hash bytes to equalize timing on unknown
     * users or malformed emails and avoid account-enumeration side channels.
     *
     * @param password plaintext password supplied during authentication
     */
    private static void dummyVerify(String password) {
        byte[] derived = pbkdf2(password, DUMMY_SALT, ITERATIONS, KEY_BITS);
        MessageDigest.isEqual(DUMMY_HASH, derived);
        Arrays.fill(derived, (byte) 0);
    }

    /**
     * Hashes {@code password} using PBKDF2-HMAC-SHA256 with a random 16-byte salt.
     *
     * @param password plaintext password
     * @return encoded {@code pbkdf2$iterations$salt$hash} string
     */
    static String hashPassword(String password) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] derived = pbkdf2(password, salt, ITERATIONS, KEY_BITS);
        var enc = Base64.getEncoder();
        String encoded = HASH_PREFIX + "$" + ITERATIONS + "$" + enc.encodeToString(salt) + "$" + enc.encodeToString(derived);
        Arrays.fill(derived, (byte) 0);
        return encoded;
    }

    /**
     * Verifies {@code password} against an encoded PBKDF2 hash string in constant time.
     *
     * @param password plaintext password
     * @param stored   encoded hash string produced by {@link #hashPassword(String)}
     * @return {@code true} if the password matches
     */
    static boolean verifyPassword(String password, String stored) {
        if (stored == null || password == null || password.length() > MAX_PASSWORD_LENGTH) return false;
        String[] parts = stored.split("\\$");
        if (parts.length != 4 || !parts[0].equals(HASH_PREFIX)) return false;
        try {
            int iterations = Integer.parseInt(parts[1]);
            if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) return false;
            var dec = Base64.getDecoder();
            byte[] salt = dec.decode(parts[2]);
            byte[] expected = dec.decode(parts[3]);
            if (salt.length < 8 || expected.length < 16) return false;
            byte[] actual = pbkdf2(password, salt, iterations, expected.length * 8);
            try {
                return MessageDigest.isEqual(expected, actual);
            } finally {
                Arrays.fill(actual, (byte) 0);
            }
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    /**
     * Derives a key using {@code PBKDF2WithHmacSHA256}, clearing the temporary char buffer and
     * {@link PBEKeySpec} password copy in a {@code finally} block.
     *
     * @param password   plaintext password
     * @param salt       random salt bytes
     * @param iterations PBKDF2 iteration count
     * @param keyBits    derived key length in bits
     * @return derived key bytes
     * @throws IllegalStateException if {@code PBKDF2WithHmacSHA256} is unavailable in the JVM
     */
    private static byte[] pbkdf2(String password, byte[] salt, int iterations, int keyBits) {
        char[] chars = password.toCharArray();
        var spec = new PBEKeySpec(chars, salt, iterations, keyBits);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException("PBKDF2WithHmacSHA256 unavailable.", impossible);
        } finally {
            spec.clearPassword();
            Arrays.fill(chars, '\0');
        }
    }

    /**
     * Computes a lowercase hexadecimal SHA-256 digest of UTF-8 encoded {@code value}.
     *
     * @param value input text (for example a raw opaque session token)
     * @return 64-character lowercase hex digest
     * @throws IllegalStateException if {@code SHA-256} is unavailable in the JVM
     */
    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable.", impossible);
        }
    }
}
