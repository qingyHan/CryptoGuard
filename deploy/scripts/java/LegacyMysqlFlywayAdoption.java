import java.nio.file.Files;
import java.nio.file.Path;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;

/**
 * One-time, guarded adoption path for a released pre-Flyway local MySQL schema.
 *
 * <p>The immutable integration contract identifies 20260807 as the last released
 * legacy schema. This runner never cleans or repairs a database. It only records
 * that explicit baseline and then applies the normal versioned migrations.</p>
 */
public final class LegacyMysqlFlywayAdoption {

    private static final String REQUIRED_CONFIRMATION = "verified-backup";

    private LegacyMysqlFlywayAdoption() {
    }

    public static void main(String[] args) {
        requireEnvironment("FLYWAY_URL");
        requireEnvironment("FLYWAY_USER");
        requireEnvironment("FLYWAY_PASSWORD");
        if (!REQUIRED_CONFIRMATION.equals(System.getenv("CRYPTO_LEGACY_MYSQL_ADOPTION"))) {
            throw new IllegalStateException(
                    "Refusing legacy adoption without CRYPTO_LEGACY_MYSQL_ADOPTION=verified-backup");
        }
        Path migrationDirectory = Path.of(requireEnvironment("FLYWAY_MIGRATIONS")).toAbsolutePath().normalize();
        Path backup = Path.of(requireEnvironment("CRYPTO_LEGACY_MYSQL_BACKUP")).toAbsolutePath().normalize();
        if (!Files.isDirectory(migrationDirectory)) {
            throw new IllegalStateException("Migration directory does not exist: " + migrationDirectory);
        }
        if (!Files.isRegularFile(backup)) {
            throw new IllegalStateException("Verified backup does not exist: " + backup);
        }
        String baselineVersion = requireEnvironment("CRYPTO_LEGACY_MYSQL_BASELINE_VERSION");
        if (!baselineVersion.equals("20260807") && !baselineVersion.equals("20260810.99")) {
            throw new IllegalStateException("Unsupported legacy baseline version: " + baselineVersion);
        }
        String baselineDescription = baselineVersion.equals("20260807")
                ? "verified released legacy schema"
                : "verified unversioned schema after cumulative baseline";

        Flyway flyway = Flyway.configure()
                .dataSource(
                        System.getenv("FLYWAY_URL"),
                        System.getenv("FLYWAY_USER"),
                        System.getenv("FLYWAY_PASSWORD"))
                .locations("filesystem:" + migrationDirectory.toString().replace('\\', '/'))
                .baselineVersion(MigrationVersion.fromVersion(baselineVersion))
                .baselineDescription(baselineDescription)
                .baselineOnMigrate(false)
                .cleanDisabled(true)
                .validateMigrationNaming(true)
                .validateOnMigrate(true)
                .outOfOrder(false)
                .load();

        if (flyway.info().applied().length == 0) {
            flyway.baseline();
        }
        var result = flyway.migrate();
        flyway.validate();
        System.out.printf(
                "Flyway legacy adoption complete: migrationsExecuted=%d targetVersion=%s%n",
                result.migrationsExecuted,
                result.targetSchemaVersion);
    }

    private static String requireEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required environment variable: " + name);
        }
        return value;
    }
}
