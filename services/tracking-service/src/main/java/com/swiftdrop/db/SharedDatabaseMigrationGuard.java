package com.swiftdrop.db;

import org.flywaydb.core.Flyway;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;

/**
 * Flyway runs only for an explicit local or confirmed shared migration.
 * Ordinary startup leaves spring.flyway.enabled false and never reaches this strategy.
 */
@AutoConfiguration
@ConditionalOnClass(Flyway.class)
public class SharedDatabaseMigrationGuard {

    static final String NEON_HOST_MARKER = ".neon.tech";

    @Bean
    FlywayMigrationDecision flywayMigrationDecision() {
        return new FlywayMigrationDecision();
    }

    @Bean
    FlywayMigrationStrategy swiftdropFlywayMigrationStrategy(
            Environment environment) {
        return flyway -> {
            Decision decision = decide(
                    environment.getProperty("spring.datasource.url", ""),
                    environment.getProperty("swiftdrop.migration.mode", ""),
                    environment.getProperty("swiftdrop.migration.confirm", ""));
            if (decision != Decision.ALLOW) {
                throw new IllegalStateException(decision.message);
            }
            flyway.migrate();
        };
    }

    @Bean
    ApplicationRunner migrateOnlyExit(Environment environment, ConfigurableApplicationContext context) {
        return arguments -> exitAfterMigration(environment, context, arguments);
    }

    static void exitAfterMigration(
            Environment environment,
            ConfigurableApplicationContext context,
            ApplicationArguments ignored) {
        if (!Boolean.parseBoolean(environment.getProperty("swiftdrop.migration.exit-after", "false"))) {
            return;
        }
        int code = SpringApplication.exit(context, () -> 0);
        System.exit(code);
    }

    static Decision decide(String jdbcUrl, String mode, String confirm) {
        boolean shared = jdbcUrl != null && jdbcUrl.contains(NEON_HOST_MARKER);
        String selected = mode == null ? "" : mode.trim();
        if ("local".equals(selected)) {
            if (shared) {
                return Decision.REFUSE_SHARED_IN_LOCAL;
            }
            return Decision.ALLOW;
        }
        if ("shared".equals(selected)) {
            if (!"yes".equals(confirm == null ? "" : confirm.trim())) {
                return Decision.REFUSE_SHARED_UNCONFIRMED;
            }
            return Decision.ALLOW;
        }
        return Decision.REFUSE_UNSET_MODE;
    }

    enum Decision {
        ALLOW(""),
        REFUSE_UNSET_MODE(
                "Refusing database migration. Ordinary startup does not migrate. "
                        + "Use SWIFTDROP_MIGRATION_MODE=local for a disposable database, or "
                        + "SWIFTDROP_MIGRATION_MODE=shared with SWIFTDROP_SHARED_MIGRATION_CONFIRM=yes "
                        + "for an explicit shared migration."),
        REFUSE_SHARED_IN_LOCAL(
                "Refusing to migrate a Neon database while SWIFTDROP_MIGRATION_MODE=local."),
        REFUSE_SHARED_UNCONFIRMED(
                "Refusing shared database migration without SWIFTDROP_SHARED_MIGRATION_CONFIRM=yes.");

        final String message;

        Decision(String message) {
            this.message = message;
        }
    }

    /** Marker bean so tests can see the guard was registered. */
    public static final class FlywayMigrationDecision {
    }
}
