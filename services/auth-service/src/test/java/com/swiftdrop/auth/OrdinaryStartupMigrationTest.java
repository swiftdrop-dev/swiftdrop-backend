package com.swiftdrop.auth;

import com.swiftdrop.db.SharedDatabaseMigrationGuard;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "DB_URL=jdbc:h2:mem:ordinary-startup;DB_CLOSE_DELAY=-1;USER=sa;PASSWORD=test-only-h2-password",
        "DB_USERNAME=sa",
        "DB_PASSWORD=test-only-h2-password",
        "JWT_SECRET=test-only-not-a-production-secret-with-32-bytes-minimum",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
class OrdinaryStartupMigrationTest {

    @Autowired
    private Environment environment;

    @Autowired
    private SharedDatabaseMigrationGuard.FlywayMigrationDecision decision;

    @Test
    void ordinaryStartupLeavesFlywayDisabled() {
        assertThat(environment.getProperty("spring.flyway.enabled")).isEqualTo("false");
        assertThat(environment.getProperty("swiftdrop.migration.mode", "")).isEmpty();
        assertThat(environment.getProperty("swiftdrop.migration.confirm", "")).isEmpty();
        assertThat(decision).isNotNull();
    }
}
