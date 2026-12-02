import java.io.Console;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import org.springframework.security.crypto.bcrypt.BCrypt;

/** Local demo tool, not an application entry point. */
final class InitializeDemoCredentials {
    private static final String SCHEMA = "MAKER_CHECKER";
    private static final String DEMO_PDB = "MC_LOAD_[A-Z0-9]+";
    private static final List<String> USERS = List.of("DEMO_MAKER", "DEMO_CHECKER");
    private static final String UNINITIALIZED_DEMO = """
            WHERE u.USER_ID = ?
              AND u.USER_STATUS = 'A'
              AND u.PASSWORD_HASH IS NULL
              AND u.TPIN_HASH IS NULL
              AND EXISTS (
                  SELECT 1 FROM USER_ENTITY ue
                  JOIN CORPORATE_ENTITY e ON e.ENTITY_ID = ue.ENTITY_ID
                  WHERE ue.USER_ID = u.USER_ID AND ue.ACTIVE_FLAG = 'Y'
                    AND e.ENTITY_CODE = 'MC_BOOTSTRAP_DEMO'
              )
            """;

    private InitializeDemoCredentials() { }

    public static void main(String[] args) {
        Console console = System.console();
        if (console == null) {
            throw new IllegalStateException("Use a terminal so the credentials can be entered without echo.");
        }
        try {
            initialize(console);
        } catch (SQLException ex) {
            throw new IllegalStateException("Demo credential setup failed (Oracle error "
                    + ex.getErrorCode() + ").");
        }
    }

    private static void initialize(Console console) throws SQLException {
        String url = requiredEnv("SPRING_DATASOURCE_URL");
        String username = requiredEnv("SPRING_DATASOURCE_USERNAME");
        if (!SCHEMA.equals(username)
                || !url.matches("jdbc:oracle:thin:@//(?:localhost|127\\.0\\.0\\.1):[0-9]+/" + DEMO_PDB)) {
            throw new IllegalStateException("Only the local MAKER_CHECKER owner of a disposable MC_LOAD_ database is allowed.");
        }

        try (Connection connection = DriverManager.getConnection(url, username, requiredEnv("SPRING_DATASOURCE_PASSWORD"))) {
            connection.setAutoCommit(false);
            verifyTarget(connection);
            verifyUninitialized(connection);
            try (var update = connection.prepareStatement(
                    "UPDATE APP_USER u SET PASSWORD_HASH = ?, TPIN_HASH = ? " + UNINITIALIZED_DEMO)) {
                for (String user : USERS) {
                    console.printf("%nSet credentials for %s%n", user);
                    update.setString(1, readHash(console, "Password", false));
                    update.setString(2, readHash(console, "Transaction PIN", true));
                    update.setString(3, user);
                    if (update.executeUpdate() != 1) {
                        throw new IllegalStateException("The demo accounts changed during setup; no credentials were saved.");
                    }
                }
                connection.commit();
            } catch (SQLException | RuntimeException ex) {
                connection.rollback();
                throw ex;
            }
            console.printf("%nDemo credentials initialized for both accounts.%n");
        }
    }

    private static void verifyTarget(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var row = statement.executeQuery("""
                     SELECT SYS_CONTEXT('USERENV', 'SESSION_USER'), SYS_CONTEXT('USERENV', 'CON_NAME') FROM DUAL
                     """)) {
            if (!row.next() || !SCHEMA.equals(row.getString(1)) || !row.getString(2).matches(DEMO_PDB)) {
                throw new IllegalStateException("The Oracle session is not connected to the expected demo schema.");
            }
        }
    }

    private static void verifyUninitialized(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT COUNT(*) FROM APP_USER u " + UNINITIALIZED_DEMO)) {
            for (String user : USERS) {
                statement.setString(1, user);
                try (var row = statement.executeQuery()) {
                    if (!row.next() || row.getInt(1) != 1) {
                        throw new IllegalStateException("Run demo-data.sql first and initialize the two demo accounts only once.");
                    }
                }
            }
        }
    }

    private static String readHash(Console console, String label, boolean pin) {
        char[] value = console.readPassword("%s: ", label);
        char[] confirmation = null;
        try {
            confirmation = console.readPassword("Confirm %s: ", label);
            if (value == null || !Arrays.equals(value, confirmation)) {
                throw new IllegalArgumentException("Credentials must be entered twice and match.");
            }
            String text = new String(value);
            if (pin ? !text.matches("[0-9]{4,8}") : !validPassword(text)) {
                throw new IllegalArgumentException(pin ? "Enter a PIN of four to eight digits."
                        : "Enter a non-blank password of at least 12 characters and at most 72 UTF-8 bytes.");
            }
            return BCrypt.hashpw(text, BCrypt.gensalt(12));
        } finally {
            if (value != null) Arrays.fill(value, '\0');
            if (confirmation != null) Arrays.fill(confirmation, '\0');
        }
    }

    private static boolean validPassword(String value) {
        return !value.isBlank() && value.length() >= 12 && value.getBytes(StandardCharsets.UTF_8).length <= 72;
    }

    private static String requiredEnv(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Set " + name + " before running this tool.");
        }
        return value;
    }
}
