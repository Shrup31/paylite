package com.paylite.merchantaccess.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import com.paylite.merchantaccess.service.PlatformAdminBootstrap;
import com.paylite.merchantaccess.support.TestJwtKeys;
import com.paylite.merchantaccess.validation.PasswordPolicy;
import jakarta.validation.Validator;
import java.time.Clock;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:p2_bootstrap;MODE=PostgreSQL;"
        + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS",
    "paylite.auth.bootstrap.enabled=true",
    // Deliberate padding checks email normalization during bootstrap.
    "paylite.auth.bootstrap.email= RECOVERY-OPERATOR@example.test" + " ",
    "paylite.auth.bootstrap.password=" + PlatformBootstrapIntegrationTest.PASSWORD
})
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
class PlatformBootstrapIntegrationTest {

  static final String PASSWORD = "synthetic bootstrap passphrase";
  private static final String EMAIL = "recovery-operator@example.test";

  @Autowired
  PlatformAdminBootstrap bootstrap;
  @Autowired
  UserRepository users;
  @Autowired
  MerchantRepository merchants;
  @Autowired
  RoleRepository roles;
  @Autowired
  PasswordEncoder encoder;
  @Autowired
  PasswordPolicy policy;
  @Autowired
  Validator validator;
  @Autowired
  @Qualifier("clock")
  Clock clock;
  @Autowired
  TransactionTemplate tx;
  @Autowired
  MockMvc mvc;

  @Test
  void optInProvisioningUsesBCryptAndIsSafeToRepeatWithoutReset() {
    var account = users.findByEmail(EMAIL).orElseThrow();
    assertThat(account.getMerchant()).isNull();
    assertThat(account.isEnabled()).isTrue();
    assertThat(roleOf(EMAIL)).isEqualTo(RoleType.PLATFORM_ADMIN);
    assertTrue(encoder.matches(PASSWORD, account.getPasswordHash()), "Bootstrap password failed BCrypt verification");
    assertDoesNotThrow(() -> bootstrap.run(new DefaultApplicationArguments()));
    runWith(EMAIL, "different synthetic passphrase");
    User unchanged = users.findByEmail(EMAIL).orElseThrow();
    assertThat(unchanged.getId()).isEqualTo(account.getId());
    assertEquals(account.getPasswordHash(), unchanged.getPasswordHash(),
        "Bootstrap changed an existing hash");
  }

  @Test
  void conflictingMerchantIdentityRemainsUnchanged() {
    String email = UUID.randomUUID() + "@example.test";
    tx.executeWithoutResult(ignored -> {
      var merchant = merchants.save(new Merchant("Synthetic merchant", UUID.randomUUID() + "@example.test",
          clock.instant()));
      var role = roles.findByName(RoleType.MERCHANT_ADMIN).orElseThrow();
      users.save(new User(merchant, role, email, encoder.encode(PASSWORD), "Synthetic merchant admin",
          clock.instant()));
    });
    assertThrows(IllegalStateException.class, () -> runWith(email, PASSWORD));
    assertThat(roleOf(email)).isEqualTo(RoleType.MERCHANT_ADMIN);
    assertThat(users.findByEmail(email).orElseThrow().getMerchant()).isNotNull();
  }

  @Test
  void bootstrapRejectsInvalidCredentialsWithoutProvisioning() {
    String email = UUID.randomUUID() + "@example.test";
    assertThrows(com.paylite.merchantaccess.exception.ApiException.class, () -> runWith(email, "short"));
    assertThrows(IllegalStateException.class, () -> runWith("invalid-email", PASSWORD));
    assertThat(users.findByEmail(email)).isEmpty();
  }

  @Test
  void normalRuntimeHasNoTestOperationAndAdvertisesBearerInOpenApi() throws Exception {
    mvc.perform(get(AuthenticationIntegrationTest.PROTECTED)).andExpect(status().isNotFound());
    mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
        .andExpect(jsonPath("$.components.securitySchemes.bearerAuth.scheme").value("bearer"))
        .andExpect(jsonPath("$.paths['/api/v1/auth/login'].post.responses['200']").exists())
        .andExpect(jsonPath("$.paths['/api/v1/auth/refresh']").doesNotExist())
        .andExpect(jsonPath("$.paths['/api/v1/auth/browser/refresh'].post.responses['200']").exists())
        .andExpect(jsonPath("$.paths['/api/v1/auth/logout'].post.responses['204']").exists());
  }

  private RoleType roleOf(String email) {
    return tx.execute(ignored -> users.findByEmail(email).orElseThrow().getRole().getName());
  }

  private void runWith(String email, String password) {
    var runner = new PlatformAdminBootstrap(users, roles, encoder, policy, validator, clock, email, password,
        "Synthetic operator");
    tx.executeWithoutResult(ignored -> runner.run(new DefaultApplicationArguments()));
  }
}
