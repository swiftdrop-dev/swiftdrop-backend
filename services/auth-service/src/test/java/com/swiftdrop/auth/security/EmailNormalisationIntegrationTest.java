package com.swiftdrop.auth.security;

import com.swiftdrop.auth.entity.Role;
import com.swiftdrop.auth.entity.User;
import com.swiftdrop.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** D14: emails are trimmed and lower-cased on register and login, so case variants are one account. */
@SpringBootTest(properties = {
        "DB_URL=jdbc:h2:mem:auth-email-tests;DB_CLOSE_DELAY=-1;USER=sa;PASSWORD=test-only-h2-password",
        "DB_USERNAME=sa",
        "DB_PASSWORD=test-only-h2-password",
        "JWT_SECRET=test-only-not-a-production-secret-with-32-bytes-minimum",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
        "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EmailNormalisationIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @BeforeEach
    void clean() {
        userRepository.deleteAll();
    }

    private org.springframework.test.web.servlet.ResultActions register(String email) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(
                "{\"name\":\"Nadia\",\"email\":\"" + email + "\",\"password\":\"Passw0rd!x\",\"phone\":\"0771234567\"}"));
    }

    private org.springframework.test.web.servlet.ResultActions login(String email, String password) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"));
    }

    @Test
    @DisplayName("register stores the email trimmed and lower-cased")
    void registerStoresTheNormalisedEmail() throws Exception {
        register("  Nadia.Perera@Example.TEST ").andExpect(status().is2xxSuccessful())
                .andExpect(jsonPath("$.email").value("nadia.perera@example.test"));
        assertEquals(1, userRepository.findAllByEmailIgnoreCase("nadia.perera@example.test").size());
        assertEquals("nadia.perera@example.test", userRepository.findAll().get(0).getEmail());
    }

    @Test
    @DisplayName("a case variant of a registered email is refused, not a second account")
    void caseVariantCannotRegisterTwice() throws Exception {
        register("nadia@example.test").andExpect(status().is2xxSuccessful());
        register("NADIA@Example.test").andExpect(status().isConflict());
        register(" nadia@example.test").andExpect(status().isConflict());
        assertEquals(1, userRepository.count());
    }

    @Test
    @DisplayName("a legacy mixed-case row blocks a lower-case re-registration")
    void legacyMixedCaseRowBlocksDuplicate() throws Exception {
        userRepository.save(new User("Old", "Old.Row@Example.test", passwordEncoder.encode("pw-old-1"), "0771234567", Role.customer, true));
        register("old.row@example.test").andExpect(status().isConflict());
        assertEquals(1, userRepository.count());
    }

    @Test
    @DisplayName("login works with any case and surrounding spaces, for new and legacy accounts")
    void loginIgnoresCase() throws Exception {
        register("nadia@example.test").andExpect(status().is2xxSuccessful());
        login("  NADIA@example.TEST ", "Passw0rd!x").andExpect(status().isOk()).andExpect(jsonPath("$.token").isNotEmpty());
        userRepository.save(new User("Old", "Old.Row@Example.test", passwordEncoder.encode("pw-old-1"), "0771234567", Role.customer, true));
        login("old.row@example.test", "pw-old-1").andExpect(status().isOk());
        login("old.row@example.test", "wrong").andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("when legacy rows differ only in case, login picks neither")
    void ambiguousLegacyDuplicatesAreNotGuessed() throws Exception {
        userRepository.save(new User("Dup A", "Dup@Example.test", passwordEncoder.encode("pw-a-1"), "0771234567", Role.customer, true));
        userRepository.save(new User("Dup B", "DUP@example.test", passwordEncoder.encode("pw-b-1"), "0771234567", Role.customer, true));
        login("dup@example.test", "pw-a-1").andExpect(status().isUnauthorized());
        login("Dup@Example.test", "pw-a-1").andExpect(status().isUnauthorized());
    }
}
