import java.nio.file.Files;
import java.nio.file.Path;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;

/**
 * 仅接管人工核验的 20260807 发布快照，不清理、不 repair，也不为未知结构补造 baseline。
 * --check 在管理员释放旧 definer 前验证连接、脚本和迁移历史，不写入数据库。
 */
public final class LegacyMysqlFlywayAdoption {

    private static final String REQUIRED_CONFIRMATION = "verified-backup";

    private LegacyMysqlFlywayAdoption() {
    }

    public static void main(String[] args) throws java.io.IOException {
        if (args.length > 1 || (args.length == 1 && !args[0].equals("--check"))) {
            throw new IllegalArgumentException("Only --check is supported");
        }
        requireEnvironment("FLYWAY_URL");
        requireEnvironment("FLYWAY_USER");
        if (System.getenv("FLYWAY_USER").equalsIgnoreCase("root")) {
            throw new IllegalStateException("Legacy adoption requires the dedicated migration principal");
        }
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
        if (!Files.isRegularFile(backup) || Files.size(backup) == 0) {
            throw new IllegalStateException("Verified backup does not exist: " + backup);
        }
        String baselineVersion = requireEnvironment("CRYPTO_LEGACY_MYSQL_BASELINE_VERSION");
        if (!baselineVersion.equals("20260807")) {
            throw new IllegalStateException("Unsupported legacy baseline version: " + baselineVersion);
        }
        String baselineDescription = "verified released legacy schema";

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

        if (flyway.info().applied().length != 0) {
            throw new IllegalStateException("Schema already has Flyway history; use normal migrate or explicit recovery");
        }
        if (args.length == 1) return;
        flyway.baseline();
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
