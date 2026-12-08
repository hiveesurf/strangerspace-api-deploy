package com.strangerspace.admin;

import java.io.BufferedReader;
import java.io.Console;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

/**
 * Operator accounts live only in the admin_users table. This command manages them without starting the web
 * application, so it needs nothing but the database: {@code java -jar app.jar admin <command> ...}.
 */
public final class AdminCli {

    private static final String USAGE = """
            Usage: java -jar app.jar admin <command> [username] [options]

              list                              Show operator accounts
              create <username> [--moderator] [--no-mfa]
                                                Add an operator (asks for the password; issues an
                                                authenticator secret unless --no-mfa, for local dev)
              password <username>               Set a new password
              mfa <username>                    Issue a new authenticator secret
              mfa-off <username>                Remove the authenticator secret
              disable <username>                Block sign in
              enable <username>                 Allow sign in again

            Connection: DATABASE_URL (jdbc:postgresql://... or postgresql://user:pass@host/db),
            DATABASE_USERNAME, DATABASE_PASSWORD. Password input: ADMIN_NEW_PASSWORD or the terminal prompt.
            """;
    private static final int MIN_PASSWORD = 12;

    private final Map<String, String> env;
    private final PrintStream out;

    AdminCli(Map<String, String> env, PrintStream out) {
        this.env = env;
        this.out = out;
    }

    public static int main(String[] args, Map<String, String> env) {
        try {
            return new AdminCli(env, System.out).run(Arrays.copyOfRange(args, 1, args.length));
        } catch (CliError error) {
            System.err.println("error: " + error.getMessage());
            return 1;
        } catch (Exception error) {
            System.err.println("error: " + error);
            return 1;
        }
    }

    int run(String[] args) throws Exception {
        if (args.length == 0 || args[0].equals("help") || args[0].equals("--help")) {
            out.print(USAGE);
            return args.length == 0 ? 1 : 0;
        }
        String command = args[0];
        if (command.equals("list")) {
            try (Connection db = connect()) {
                list(db);
            }
            return 0;
        }
        if (args.length < 2) {
            throw new CliError("'" + command + "' needs a username.\n\n" + USAGE);
        }
        String username = args[1].trim();
        if (!username.matches("[A-Za-z0-9._@-]{3,80}")) {
            throw new CliError("Usernames are 3-80 letters, digits, dot, underscore, @ or dash.");
        }
        try (Connection db = connect()) {
            switch (command) {
                case "create" -> create(db, username, Arrays.asList(args).contains("--moderator") ? "MODERATOR" : "ADMIN",
                        !Arrays.asList(args).contains("--no-mfa"));
                case "password" -> update(db, username, "password_hash", new BCryptPasswordEncoder().encode(readPassword()), "Password updated");
                case "mfa" -> {
                    String secret = Totp.newSecret();
                    update(db, username, "totp_secret", secret, "Authenticator secret replaced");
                    printSecret(username, secret);
                }
                case "mfa-off" -> update(db, username, "totp_secret", null, "Authenticator secret removed");
                case "disable" -> update(db, username, "status", "DISABLED", "Sign in disabled");
                case "enable" -> update(db, username, "status", "ACTIVE", "Sign in enabled");
                default -> throw new CliError("Unknown command '" + command + "'.\n\n" + USAGE);
            }
        }
        return 0;
    }

    private void list(Connection db) throws Exception {
        try (PreparedStatement query = db.prepareStatement(
                "SELECT username, role, status, totp_secret IS NOT NULL, last_login_at FROM admin_users ORDER BY created_at");
             ResultSet rows = query.executeQuery()) {
            out.printf("%-24s %-10s %-9s %-4s %s%n", "USERNAME", "ROLE", "STATUS", "MFA", "LAST SIGN IN");
            boolean any = false;
            while (rows.next()) {
                any = true;
                Timestamp last = rows.getTimestamp(5);
                out.printf("%-24s %-10s %-9s %-4s %s%n", rows.getString(1), rows.getString(2), rows.getString(3),
                        rows.getBoolean(4) ? "yes" : "no", last == null ? "never" : last.toInstant());
            }
            if (!any) {
                out.println("(no operators yet - run: admin create <username>)");
            }
        }
    }

    private void create(Connection db, String username, String role, boolean mfa) throws Exception {
        if (exists(db, username)) {
            throw new CliError("'" + username + "' already exists. Use 'password' to change its password.");
        }
        String hash = new BCryptPasswordEncoder().encode(readPassword());
        String secret = mfa ? Totp.newSecret() : null;
        try (PreparedStatement insert = db.prepareStatement(
                "INSERT INTO admin_users (id, username, password_hash, role, status, totp_secret, created_at) VALUES (?, ?, ?, ?, 'ACTIVE', ?, ?)")) {
            insert.setObject(1, UUID.randomUUID());
            insert.setString(2, username);
            insert.setString(3, hash);
            insert.setString(4, role);
            insert.setString(5, secret);
            insert.setTimestamp(6, Timestamp.from(Instant.now()));
            insert.executeUpdate();
        }
        out.println("Created " + role.toLowerCase() + " '" + username + "'.");
        if (secret != null) {
            printSecret(username, secret);
        }
    }

    private void update(Connection db, String username, String column, String value, String message) throws Exception {
        try (PreparedStatement update = db.prepareStatement("UPDATE admin_users SET " + column + " = ? WHERE username = ?")) {
            update.setString(1, value);
            update.setString(2, username);
            if (update.executeUpdate() == 0) {
                throw new CliError("No operator named '" + username + "'.");
            }
        }
        out.println(message + " for '" + username + "'.");
    }

    private boolean exists(Connection db, String username) throws Exception {
        try (PreparedStatement query = db.prepareStatement("SELECT 1 FROM admin_users WHERE username = ?")) {
            query.setString(1, username);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next();
            }
        }
    }

    private void printSecret(String username, String secret) {
        String label = URLEncoder.encode("LateTalk:" + username, StandardCharsets.UTF_8).replace("+", "%20");
        out.println();
        out.println("Add this to an authenticator app (Google Authenticator, 1Password, Authy):");
        out.println("  secret: " + secret);
        out.println("  otpauth://totp/" + label + "?secret=" + secret + "&issuer=LateTalk");
        out.println("Sign in asks for the 6-digit code when the production profile is on or a secret is set.");
    }

    private String readPassword() throws Exception {
        String password = env.get("ADMIN_NEW_PASSWORD");
        if (password == null || password.isEmpty()) {
            Console console = System.console();
            if (console != null) {
                char[] first = console.readPassword("New password (min %d chars): ", MIN_PASSWORD);
                char[] second = console.readPassword("Repeat password: ");
                if (first == null || second == null || !Arrays.equals(first, second)) {
                    throw new CliError("The passwords did not match.");
                }
                password = new String(first);
            } else {
                out.print("New password (min " + MIN_PASSWORD + " chars): ");
                out.flush();
                password = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8)).readLine();
            }
        }
        if (password == null || password.length() < MIN_PASSWORD) {
            throw new CliError("Passwords need at least " + MIN_PASSWORD + " characters.");
        }
        if (password.length() > 72) {
            throw new CliError("Passwords can be at most 72 characters.");
        }
        return password;
    }

    private Connection connect() throws Exception {
        String url = env.getOrDefault("DATABASE_URL", "jdbc:postgresql://localhost:5432/strangerspace");
        String user = env.getOrDefault("DATABASE_USERNAME", "strangerspace");
        String password = env.getOrDefault("DATABASE_PASSWORD", "strangerspace");
        if (url.startsWith("postgres://") || url.startsWith("postgresql://")) {
            URI uri = URI.create(url);
            if (uri.getRawUserInfo() != null) {
                String[] parts = uri.getRawUserInfo().split(":", 2);
                user = URLDecoder.decode(parts[0], StandardCharsets.UTF_8);
                password = parts.length > 1 ? URLDecoder.decode(parts[1], StandardCharsets.UTF_8) : "";
            }
            String query = uri.getRawQuery() == null ? "sslmode=require" : uri.getRawQuery();
            url = "jdbc:postgresql://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "") + uri.getRawPath() + "?" + query;
        }
        Connection db = DriverManager.getConnection(url, user, password);
        try (PreparedStatement check = db.prepareStatement("SELECT to_regclass('admin_users') IS NOT NULL");
             ResultSet rows = check.executeQuery()) {
            if (!rows.next() || !rows.getBoolean(1)) {
                db.close();
                throw new CliError("The admin_users table does not exist yet. Start the backend once so migrations run.");
            }
        }
        return db;
    }

    static final class CliError extends RuntimeException {
        CliError(String message) {
            super(message);
        }
    }
}
