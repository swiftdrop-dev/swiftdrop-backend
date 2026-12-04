package com.swiftdrop.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.mock.env.MockEnvironment;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class SharedDatabaseMigrationGuardTest {

    private static final String NEON =
            "jdbc:postgresql://ep-sparkling-smoke-bdghtf2s-pooler.c-8.us-east-2.aws.neon.tech:5432/auth_db";

    @Test
    void packagedConfigurationDoesNotMigrateOnStartup() throws Exception {
        String properties;
        try (var input = getClass().getClassLoader().getResourceAsStream("application.properties")) {
            properties = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        assertThat(properties).contains("spring.flyway.enabled=${SWIFTDROP_DB_MIGRATE:false}");
        assertThat(properties).contains("spring.jpa.hibernate.ddl-auto=validate");
        assertThat(properties).doesNotContain("spring.flyway.enabled=true");
        assertThat(properties).doesNotContain("ddl-auto=update");
        assertThat(properties).doesNotContain("ddl-auto=none");
    }

    @Test
    void enablingFlywayWithoutAModeDoesNotCallMigrate() {
        Flyway flyway = mock(Flyway.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.datasource.url", NEON)
                .withProperty("spring.flyway.enabled", "true");
        FlywayMigrationStrategy strategy = new SharedDatabaseMigrationGuard()
                .swiftdropFlywayMigrationStrategy(environment);

        assertThatThrownBy(() -> strategy.migrate(flyway))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Ordinary startup does not migrate");
        verify(flyway, never()).migrate();
    }

    @Test
    void localModeRefusesNeon() {
        Flyway flyway = mock(Flyway.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.datasource.url", NEON)
                .withProperty("swiftdrop.migration.mode", "local");
        FlywayMigrationStrategy strategy = new SharedDatabaseMigrationGuard()
                .swiftdropFlywayMigrationStrategy(environment);

        assertThatThrownBy(() -> strategy.migrate(flyway))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Neon");
        verify(flyway, never()).migrate();
    }

    @Test
    void sharedModeRequiresExplicitConfirmation() {
        Flyway flyway = mock(Flyway.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.datasource.url", NEON)
                .withProperty("swiftdrop.migration.mode", "shared");
        FlywayMigrationStrategy strategy = new SharedDatabaseMigrationGuard()
                .swiftdropFlywayMigrationStrategy(environment);

        assertThatThrownBy(() -> strategy.migrate(flyway))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("SWIFTDROP_SHARED_MIGRATION_CONFIRM");
        verify(flyway, never()).migrate();
    }

    @Test
    void localModeMigratesADisposableDatabase() {
        Flyway flyway = mock(Flyway.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.datasource.url", "jdbc:postgresql://127.0.0.1:5433/auth_db")
                .withProperty("swiftdrop.migration.mode", "local");
        FlywayMigrationStrategy strategy = new SharedDatabaseMigrationGuard()
                .swiftdropFlywayMigrationStrategy(environment);

        strategy.migrate(flyway);
        verify(flyway).migrate();
    }

    @Test
    void confirmedSharedModeIsTheOnlyPathThatMigratesNeon() {
        Flyway flyway = mock(Flyway.class);
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.datasource.url", NEON)
                .withProperty("swiftdrop.migration.mode", "shared")
                .withProperty("swiftdrop.migration.confirm", "yes");
        FlywayMigrationStrategy strategy = new SharedDatabaseMigrationGuard()
                .swiftdropFlywayMigrationStrategy(environment);

        strategy.migrate(flyway);
        verify(flyway).migrate();
    }
}
