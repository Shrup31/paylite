package com.paylite.merchantaccess.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.core.FileAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSObject;
import com.nimbusds.jose.Payload;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.SignedJWT;
import com.paylite.merchantaccess.dto.response.TokenPair;
import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.Permission;
import com.paylite.merchantaccess.entity.RefreshToken;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.MerchantStatus;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.RefreshTokenRepository;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import com.paylite.merchantaccess.security.AccessTokens;
import com.paylite.merchantaccess.service.AuditService;
import com.paylite.merchantaccess.service.RefreshSessionRevocation;
import com.paylite.merchantaccess.support.TestJwtKeys;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:p2_auth;MODE=PostgreSQL;"
    + "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS")
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import({AuthenticationIntegrationTest.Fixtures.class, OpenApiContract.class})
@ExtendWith(OutputCaptureExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthenticationIntegrationTest {

  static final String PROTECTED = "/swagger-ui/p2-test-operation";
  private static final String AUTH = "/api/v1/auth/";
  private static final String PASSWORD = " test fixture credential with spaces ";
  private static final String WRONG = "wrong";
  private static final Instant START = Instant.parse("2026-12-01T10:00:00Z");

  @Autowired
  MockMvc mvc;
  @Autowired
  ObjectMapper json;
  @Autowired
  JwtDecoder jwtDecoder;
  @Autowired
  AccessTokens accessTokens;
  @Autowired
  PasswordEncoder encoder;
  @Autowired
  TestClock clock;
  @Autowired
  UserRepository users;
  @Autowired
  MerchantRepository merchants;
  @Autowired
  RoleRepository roles;
  @Autowired
  TransactionTemplate tx;
  @Autowired
  JdbcTemplate jdbc;
  @Autowired
  RefreshSessionRevocation revocations;
  @MockitoSpyBean
  RefreshTokenRepository tokens;
  @MockitoSpyBean
  AuditService audit;

  private String fixtureHash;
  private KeyPair wrongKeys;

  @BeforeAll
  void prepareFixtures() {
    fixtureHash = encoder.encode(PASSWORD);
    wrongKeys = TestJwtKeys.generate(2048);
  }

  @BeforeEach
  void resetClock() {
    clock.set(START);
  }

  @ParameterizedTest
  @EnumSource(RoleType.class)
  void eligibleLoginIssuesVerifiedJwtWithPersistedGrantsAndAudit(RoleType role) throws Exception {
    User user = fixture(role, MerchantStatus.ACTIVE, true);
    String id = correlation();
    TokenPair pair = pair(login(" " + user.getEmail().toUpperCase(Locale.ROOT) + " ", PASSWORD, id));
    var signed = SignedJWT.parse(pair.accessToken());
    var raw = json.readTree(signed.getPayload().toBytes());
    assertThat(signed.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
    assertThat(jwtDecoder.decode(pair.accessToken()).getClaimAsString("userId"))
        .isEqualTo(user.getId().toString());
    assertThat(raw.properties()).hasSize(8);
    assertThat(raw.path("role").textValue()).isEqualTo(role.name());
    assertThat(raw.path("iss").textValue()).isEqualTo("paylite-merchant-access");
    assertThat(raw.path("aud").isArray()).isTrue();
    assertThat(raw.path("aud").get(0).textValue()).isEqualTo("paylite-api");
    assertThat(raw.path("aud").size()).isEqualTo(1);
    assertThat(raw.path("iat").isIntegralNumber() && raw.path("exp").isIntegralNumber()).isTrue();
    assertThat(raw.path("iat").longValue()).isEqualTo(START.getEpochSecond());
    assertThat(raw.path("exp").longValue()).isEqualTo(START.plusSeconds(300).getEpochSecond());
    assertThat(pair.expiresIn()).isEqualTo(300);
    if (role == RoleType.PLATFORM_ADMIN) {
      assertThat(raw.has("merchantId") && raw.get("merchantId").isNull()).isTrue();
    } else {
      assertThat(raw.get("merchantId").textValue()).isEqualTo(user.getMerchant().getId().toString());
    }
    assertThat(raw.path("permissions").isArray()).isTrue();
    List<String> permissions = roles.findByNameWithPermissions(role).orElseThrow().getPermissions()
        .stream().map(Permission::getName).sorted().toList();
    assertThat(jwtDecoder.decode(pair.accessToken()).getClaimAsStringList("permissions"))
        .containsExactlyElementsOf(permissions);
    assertThat(users.findById(user.getId()).orElseThrow().getLastLoginAt()).isEqualTo(START);
    var loginAudit = auditRow(id);
    assertThat(loginAudit.get("event_type")).isEqualTo("LOGIN_SUCCESS");
    assertThat(loginAudit.get("outcome")).isEqualTo("SUCCESS");
    assertThat(loginAudit.get("actor_user_id")).isEqualTo(user.getId());
    assertThat(loginAudit.get("merchant_id")).isEqualTo(
        user.getMerchant() == null ? null : user.getMerchant().getId());
  }

  @ParameterizedTest
  @EnumSource(value = MerchantStatus.class, names = {"PENDING", "REJECTED", "SUSPENDED"})
  void inactiveMerchantsCannotLoginAndFailuresDoNotAccumulate(MerchantStatus state) throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, state, true);
    String id = correlation();
    problem(login(user.getEmail(), WRONG, id), 401, "INVALID_CREDENTIALS");
    assertThat(failedAttempts(user)).isZero();
    assertThat(auditRow(id).get("details")).isEqualTo("INELIGIBLE_SCOPE");
  }

  @Test
  void unknownAndDisabledIdentitiesGetTheSameGenericResponse() throws Exception {
    User disabled = fixture(RoleType.MERCHANT_STAFF, MerchantStatus.ACTIVE, false);
    String known = correlation();
    String anonymous = correlation();
    problem(login(disabled.getEmail(), PASSWORD, known), 401, "INVALID_CREDENTIALS")
        .andExpect(jsonPath("$.detail").value("Invalid credentials"));
    problem(login("unknown-" + UUID.randomUUID() + "@example.test", PASSWORD, anonymous),
        401, "INVALID_CREDENTIALS").andExpect(jsonPath("$.detail").value("Invalid credentials"))
        .andExpect(header().string("X-Correlation-Id", anonymous))
        .andExpect(jsonPath("$.correlationId").value(anonymous));
    assertThat(failedAttempts(disabled)).isZero();
    assertThat(auditRow(known).get("details")).isEqualTo("DISABLED");
    var unknown = auditRow(anonymous);
    assertThat(unknown.get("details")).isEqualTo("UNKNOWN_IDENTITY");
    assertThat(unknown.get("actor_user_id")).isNull();
    assertThat(unknown.get("merchant_id")).isNull();
  }

  @Test
  void wrongPasswordsCommitAndAValidLoginResetsTheCount() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    String id = correlation();
    problem(login(user.getEmail(), WRONG, id), 401, "INVALID_CREDENTIALS");
    assertThat(failedAttempts(user)).isEqualTo(1);
    assertThat(auditRow(id).get("event_type")).isEqualTo("LOGIN_FAILED");
    assertThat(auditRow(id).get("outcome")).isEqualTo("FAILURE");
    assertThat(auditRow(id).get("details")).isEqualTo("INCORRECT_PASSWORD");
    pair(login(user.getEmail(), PASSWORD, correlation()));
    assertThat(failedAttempts(user)).isZero();
  }

  @Test
  void fifthFailureLocksLoginAndRefreshUntilTheExactDeadline() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    TokenPair initial = pair(login(user.getEmail(), PASSWORD, correlation()));
    String threshold = correlation();
    for (int attempt = 1; attempt <= 5; attempt++) {
      problem(login(user.getEmail(), WRONG, attempt == 5 ? threshold : correlation()), 401, "INVALID_CREDENTIALS");
      var saved = users.findById(user.getId()).orElseThrow();
      assertThat(saved.getFailedLoginCount()).isEqualTo(attempt);
      assertThat(saved.getLockedUntil()).isEqualTo(attempt == 5 ? START.plusSeconds(900) : null);
    }
    String locked = correlation();
    clock.set(START.plusSeconds(900).minusMillis(1));
    problem(login(user.getEmail(), PASSWORD, locked), 401, "INVALID_CREDENTIALS");
    problem(exchange("refresh", initial.refreshToken(), correlation()), 401, "INVALID_REFRESH_TOKEN");
    assertThat(auditRow(locked).get("details")).isEqualTo("LOCKED");
    assertThat(jdbc.queryForList("""
        SELECT * FROM merchant_access.audit_events WHERE actor_user_id = ? AND event_type = 'ACCOUNT_LOCKED'
        """, user.getId())).singleElement().satisfies(row -> assertThat(row)
        .containsEntry("correlation_id", threshold).containsEntry("outcome", "SUCCESS")
        .containsEntry("merchant_id", user.getMerchant().getId()).containsEntry("target_type", "USER")
        .containsEntry("target_id", user.getId()).containsEntry("details", "FAILURE_THRESHOLD"));
    assertThat(users.findById(user.getId()).orElseThrow().getLockedUntil()).isEqualTo(START.plusSeconds(900));
    clock.set(START.plusSeconds(900));
    var fresh = pair(login(user.getEmail(), PASSWORD, correlation()));
    assertThat(failedAttempts(user)).isZero();
    assertThat(users.findById(user.getId()).orElseThrow().getLockedUntil()).isNull();
    // Unlocking permits a new login. The original session reached its own idle limit.
    problem(exchange("refresh", initial.refreshToken(), correlation()), 401, "INVALID_REFRESH_TOKEN");
    pair(exchange("refresh", fresh.refreshToken(), correlation()));
  }

  @Test
  void lockAuditFailureRollsBackThresholdAndFailedLoginAudit() throws Exception {
    User user = fixture(RoleType.MERCHANT_STAFF, MerchantStatus.ACTIVE, true);
    for (int attempt = 1; attempt <= 4; attempt++) {
      problem(login(user.getEmail(), WRONG, correlation()), 401, "INVALID_CREDENTIALS");
    }
    doThrow(new IllegalStateException("synthetic lock audit failure"))
        .when(audit).record(eq(AuditEventType.ACCOUNT_LOCKED), any(), any(), any(), any(), any(), any());
    String id = correlation();
    problem(login(user.getEmail(), WRONG, id), 500, "INTERNAL_SERVER_ERROR");
    var saved = users.findById(user.getId()).orElseThrow();
    assertThat(saved.getFailedLoginCount()).isEqualTo(4);
    assertThat(saved.getLockedUntil()).isNull();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM merchant_access.audit_events WHERE correlation_id = ?",
        Integer.class, id)).isZero();
  }

  @Test
  void concurrentWrongAttemptsHaveNoLostUpdatesOrAudits() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    List<Callable<Integer>> attempts = new ArrayList<>();
    List<String> ids = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      String id = correlation();
      ids.add(id);
      attempts.add(() -> responseStatus(login(user.getEmail(), WRONG, id)));
    }
    assertThat(race(attempts)).containsExactly(401, 401, 401, 401, 401);
    assertThat(failedAttempts(user)).isEqualTo(5);
    for (String id : ids) {
      assertThat(jdbc.queryForObject("""
          SELECT COUNT(*) FROM merchant_access.audit_events
          WHERE correlation_id = ? AND event_type = 'LOGIN_FAILED'
          """, Integer.class, id)).isEqualTo(1);
    }
    assertThat(users.findById(user.getId()).orElseThrow().getLockedUntil()).isEqualTo(START.plusSeconds(900));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void requiredAuditFailureRollsBackBothSuccessfulAndFailedLogin(boolean correctPassword) throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    problem(login(user.getEmail(), WRONG, correlation()), 401, "INVALID_CREDENTIALS");
    var event = correctPassword ? AuditEventType.LOGIN_SUCCESS : AuditEventType.LOGIN_FAILED;
    doThrow(new IllegalStateException("synthetic audit write failure"))
        .when(audit).record(eq(event), any(), any(), any(), any(), any(), any());
    String id = correlation();
    problem(login(user.getEmail(), correctPassword ? PASSWORD : WRONG, id), 500, "INTERNAL_SERVER_ERROR");
    assertThat(failedAttempts(user)).isEqualTo(1);
    assertThat(users.findById(user.getId()).orElseThrow().getLastLoginAt()).isNull();
    assertThat(tokenCount(user)).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM merchant_access.audit_events WHERE correlation_id = ?",
        Integer.class, id)).isZero();
  }

  @Test
  void jwtFilterAndMethodAuthorizationRequireTheExactPermissionAndRole() throws Exception {
    var admin = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var staff = fixture(RoleType.MERCHANT_STAFF, MerchantStatus.ACTIVE, true);
    String adminJwt = pair(login(admin.getEmail(), PASSWORD, correlation())).accessToken();
    String staffJwt = pair(login(staff.getEmail(), PASSWORD, correlation())).accessToken();
    mvc.perform(get(PROTECTED).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminJwt))
        .andExpect(status().isNoContent());
    problem(bearer(staffJwt), 403, "ACCESS_DENIED");
    String wrongCase = accessTokens.issue(admin.getId(), admin.getMerchant().getId(), RoleType.MERCHANT_ADMIN,
        List.of("user_manage", "ROLE_MERCHANT_ADMIN"), START, START.plusSeconds(300));
    problem(bearer(wrongCase), 403, "ACCESS_DENIED");
    problem(mvc.perform(get(PROTECTED)), 401, "INVALID_TOKEN")
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));
    problem(mvc.perform(get(PROTECTED).header(HttpHeaders.AUTHORIZATION, "Bearer a b")),
        401, "INVALID_TOKEN");
    problem(mvc.perform(get(AUTH + "login")), 401, "INVALID_TOKEN");
    problem(mvc.perform(get("/api/v1/other").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminJwt)),
        403, "ACCESS_DENIED");
  }

  @Test
  void filterRejectsTamperingWrongKeyBadSignatureAndWrongAlgorithm() throws Exception {
    String valid = syntheticAdmin();
    var claims = (ObjectNode) json.readTree(SignedJWT.parse(valid).getPayload().toBytes());
    String[] parts = valid.split("\\.");
    String wrongSignature = parts[2].charAt(0) == 'A' ? "B" : "A";
    problem(bearer(parts[0] + "." + parts[1] + "." + wrongSignature + parts[2].substring(1)),
        401, "INVALID_TOKEN");
    claims.put("userId", UUID.randomUUID().toString());
    String alteredPayload = java.util.Base64.getUrlEncoder().withoutPadding()
        .encodeToString(json.writeValueAsBytes(claims));
    problem(bearer(parts[0] + "." + alteredPayload + "." + parts[2]), 401, "INVALID_TOKEN");
    problem(bearer(sign(claims, JWSAlgorithm.RS256, wrongKeys)), 401, "INVALID_TOKEN");
    problem(bearer(sign(claims, JWSAlgorithm.RS512, TestJwtKeys.pair())), 401, "INVALID_TOKEN");
  }

  @ParameterizedTest
  @ValueSource(strings = {"missing-user", "invalid-user", "noncanonical-user", "missing-merchant", "null-merchant",
      "invalid-merchant", "missing-platform-merchant", "scoped-platform", "wrong-role", "missing-role",
      "missing-permissions", "string-permissions", "duplicate-permissions", "numeric-permission",
      "blank-permission", "wrong-issuer", "missing-issuer", "wrong-audience", "missing-audience",
      "string-audience", "invalid-audience-type", "missing-exp", "string-exp", "fractional-exp",
      "expired", "missing-iat", "future-iat", "exp-before-iat"})
  void validSignatureDoesNotExcuseInvalidClaims(String variant) throws Exception {
    ObjectNode claims = (ObjectNode) json.readTree(SignedJWT.parse(syntheticAdmin()).getPayload().toBytes());
    switch (variant) {
      case "missing-user" -> claims.remove("userId");
      case "invalid-user" -> claims.put("userId", "invalid");
      case "noncanonical-user" -> claims.put("userId", "00000000-0000-4000-8000-00000000000A");
      case "missing-merchant" -> claims.remove("merchantId");
      case "null-merchant" -> claims.putNull("merchantId");
      case "invalid-merchant" -> claims.put("merchantId", "invalid");
      case "missing-platform-merchant" -> {
        claims.put("role", "PLATFORM_ADMIN");
        claims.remove("merchantId");
      }
      case "scoped-platform" -> claims.put("role", "PLATFORM_ADMIN");
      case "wrong-role" -> claims.put("role", "ADMIN");
      case "missing-role" -> claims.remove("role");
      case "missing-permissions" -> claims.remove("permissions");
      case "string-permissions" -> claims.put("permissions", "USER_MANAGE");
      case "duplicate-permissions" -> claims.putArray("permissions").add("USER_MANAGE").add("USER_MANAGE");
      case "numeric-permission" -> claims.putArray("permissions").add(2);
      case "blank-permission" -> claims.putArray("permissions").add(" ");
      case "wrong-issuer" -> claims.put("iss", "different-issuer");
      case "missing-issuer" -> claims.remove("iss");
      case "wrong-audience" -> claims.putArray("aud").add("different-audience");
      case "missing-audience" -> claims.remove("aud");
      case "string-audience" -> claims.put("aud", "paylite-api");
      case "invalid-audience-type" -> claims.putArray("aud").add("paylite-api").add(2);
      case "missing-exp" -> claims.remove("exp");
      case "string-exp" -> claims.put("exp", Long.toString(START.plusSeconds(300).getEpochSecond()));
      case "fractional-exp" -> claims.put("exp", START.plusSeconds(300).getEpochSecond() + 0.5);
      case "expired" -> {
        claims.put("iat", START.minusSeconds(300).getEpochSecond());
        claims.put("exp", START.getEpochSecond());
      }
      case "missing-iat" -> claims.remove("iat");
      case "future-iat" -> claims.put("iat", START.plusSeconds(1).getEpochSecond());
      case "exp-before-iat" -> claims.put("iat", START.plusSeconds(400).getEpochSecond());
      default -> throw new AssertionError(variant);
    }
    problem(bearer(sign(claims, JWSAlgorithm.RS256, TestJwtKeys.pair())), 401, "INVALID_TOKEN");
  }

  @Test
  void refreshPersistsOnlyHashAndRotatesWithinTheOriginalDeadline() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var first = pair(login(user.getEmail(), PASSWORD, correlation()));
    assertTrue(first.refreshToken().matches("[A-Za-z0-9_-]{43}"), "Unexpected opaque token encoding");
    var predecessor = token(first.refreshToken());
    assertTrue(predecessor.getTokenHash().matches("[0-9a-f]{64}"), "Unexpected persisted hash encoding");
    assertThat(predecessor.getExpiresAt()).isEqualTo(START.plus(Duration.ofHours(10)));
    // Simulate an otherwise active session close to its fixed deadline.
    jdbc.update("UPDATE merchant_access.refresh_tokens SET last_activity_at = ? WHERE id = ?",
        java.sql.Timestamp.from(predecessor.getExpiresAt().minusSeconds(40)), predecessor.getId());
    clock.set(predecessor.getExpiresAt().minusSeconds(20));
    var second = pair(exchange("refresh", first.refreshToken(), correlation()));
    var successor = token(second.refreshToken());
    assertFalse(first.refreshToken().equals(second.refreshToken()), "A refresh must generate a new opaque token");
    assertThat(successor.getSessionId()).isEqualTo(predecessor.getSessionId());
    assertThat(successor.getExpiresAt()).isEqualTo(predecessor.getExpiresAt());
    assertThat(second.expiresIn()).isEqualTo(20);
    assertThat(jwtDecoder.decode(second.accessToken()).getExpiresAt()).isEqualTo(predecessor.getExpiresAt());
    assertThat(token(first.refreshToken()).isRevoked()).isTrue();
    String replay = correlation();
    problem(exchange("refresh", first.refreshToken(), replay), 401, "INVALID_REFRESH_TOKEN");
    assertThat(token(second.refreshToken()).isRevoked()).isFalse();
    assertThat(auditRow(replay).get("event_type")).isEqualTo("REFRESH_TOKEN_REUSE_DETECTED");
    assertThat(auditRow(replay).get("target_id")).isEqualTo(predecessor.getSessionId());
    clock.set(predecessor.getExpiresAt());
    problem(exchange("refresh", second.refreshToken(), correlation()), 401, "INVALID_REFRESH_TOKEN");
    problem(bearer(second.accessToken()), 401, "INVALID_TOKEN");
    assertThat(tokenCount(user)).isEqualTo(2);
  }

  @Test
  void refreshUsesCurrentRoleAndRechecksDisabledAndSuspendedIdentities() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var first = pair(login(user.getEmail(), PASSWORD, correlation()));
    tx.executeWithoutResult(status -> users.findById(user.getId()).orElseThrow()
        .changeRole(roles.findByName(RoleType.MERCHANT_STAFF).orElseThrow(), START));
    var second = pair(exchange("refresh", first.refreshToken(), correlation()));
    var claims = jwtDecoder.decode(second.accessToken());
    assertThat(claims.getClaimAsString("role")).isEqualTo("MERCHANT_STAFF");
    assertThat(claims.getClaimAsStringList("permissions")).contains("PAYMENT_CREATE").doesNotContain("USER_MANAGE");
    tx.executeWithoutResult(status -> merchants.findById(user.getMerchant().getId()).orElseThrow()
        .changeStatus(MerchantStatus.SUSPENDED, START));
    problem(exchange("refresh", second.refreshToken(), correlation()), 401, "INVALID_REFRESH_TOKEN");
    tx.executeWithoutResult(status -> {
      merchants.findById(user.getMerchant().getId()).orElseThrow().reactivate(START);
      users.findById(user.getId()).orElseThrow().disable(START);
    });
    problem(exchange("refresh", second.refreshToken(), correlation()), 401, "INVALID_REFRESH_TOKEN");
    assertThat(token(second.refreshToken()).isRevoked()).isFalse();
    assertThat(tokenCount(user)).isEqualTo(2);
  }

  @Test
  void simultaneousRefreshHasExactlyOneWinner() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var first = pair(login(user.getEmail(), PASSWORD, correlation()));
    Callable<Integer> renew = () -> responseStatus(exchange("refresh", first.refreshToken(), correlation()));
    assertThat(race(List.of(renew, renew))).containsExactlyInAnyOrder(200, 401);
    assertThat(tokenCount(user)).isEqualTo(2);
    assertThat(activeCount(token(first.refreshToken()).getSessionId())).isEqualTo(1);
  }

  @Test
  void logoutOfPredecessorRevokesOnlyItsSessionAndLeavesAccessValidUntilExpiry() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var first = pair(login(user.getEmail(), PASSWORD, correlation()));
    var independent = pair(login(user.getEmail(), PASSWORD, correlation()));
    var successor = pair(exchange("refresh", first.refreshToken(), correlation()));
    String id = correlation();
    exchange("logout", first.refreshToken(), id).andExpect(status().isNoContent())
        .andExpect(content().string(""));
    assertThat(auditRow(id).get("event_type")).isEqualTo("LOGOUT");
    assertThat(auditRow(id).get("target_id")).isEqualTo(token(first.refreshToken()).getSessionId());
    exchange("logout", first.refreshToken(), correlation()).andExpect(status().isNoContent());
    exchange("logout", "unknown-token", correlation()).andExpect(status().isNoContent());
    problem(exchange("refresh", successor.refreshToken(), correlation()), 401, "INVALID_REFRESH_TOKEN");
    bearer(successor.accessToken()).andExpect(status().isNoContent());
    clock.set(START.plusSeconds(300));
    problem(bearer(successor.accessToken()), 401, "INVALID_TOKEN");
    mvc.perform(post(AUTH + "logout").contentType(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + independent.accessToken())
            .content(json.writeValueAsBytes(Map.of("refreshToken", independent.refreshToken()))))
        .andExpect(status().isNoContent());
    assertThat(token(independent.refreshToken()).isRevoked()).isTrue();
  }

  @Test
  void concurrentLogoutAndRefreshLeaveNoActiveSuccessor() throws Exception {
    User user = fixture(RoleType.PLATFORM_ADMIN, null, true);
    var first = pair(login(user.getEmail(), PASSWORD, correlation()));
    var result = race(List.of(
        () -> responseStatus(exchange("refresh", first.refreshToken(), correlation())),
        () -> responseStatus(exchange("logout", first.refreshToken(), correlation()))));
    assertThat(result.get(0)).isIn(200, 401);
    assertThat(result.get(1)).isEqualTo(204);
    assertThat(activeCount(token(first.refreshToken()).getSessionId())).isZero();
  }

  @Test
  void tokenPersistenceFailureRollsBackRotation() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var first = pair(login(user.getEmail(), PASSWORD, correlation()));
    doThrow(new IllegalStateException("synthetic token write failure")).when(tokens).save(any(RefreshToken.class));
    problem(exchange("refresh", first.refreshToken(), correlation()), 500, "INTERNAL_SERVER_ERROR");
    assertThat(token(first.refreshToken()).isRevoked()).isFalse();
    assertThat(tokenCount(user)).isEqualTo(1);
  }

  @Test
  void futureUserAndMerchantRevocationsScopeTheAffectedSessions() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    User teammate = addUser(user.getMerchant(), RoleType.MERCHANT_STAFF, true);
    User other = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var first = pair(login(user.getEmail(), PASSWORD, correlation()));
    var second = pair(login(teammate.getEmail(), PASSWORD, correlation()));
    var unrelated = pair(login(other.getEmail(), PASSWORD, correlation()));
    assertThat(revocations.revokeForUser(user.getId())).isEqualTo(1);
    assertThat(token(first.refreshToken()).isRevoked()).isTrue();
    assertThat(token(second.refreshToken()).isRevoked()).isFalse();
    assertThat(revocations.revokeForMerchant(user.getMerchant().getId())).isEqualTo(1);
    assertThat(token(second.refreshToken()).isRevoked()).isTrue();
    assertThat(token(unrelated.refreshToken()).isRevoked()).isFalse();
  }

  @Test
  void allTokenExchangesIgnoreAnInvalidBearerAndPreserveExactCredentials() throws Exception {
    var user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var loggedIn = pair(exchangeWithInvalidBearer("login", Map.of(
        "email", " ".repeat(260) + user.getEmail(), "password", PASSWORD)));
    var refreshed = pair(exchangeWithInvalidBearer("refresh", Map.of("refreshToken", loggedIn.refreshToken())));
    exchangeWithInvalidBearer("logout", Map.of("refreshToken", refreshed.refreshToken()))
        .andExpect(status().isNoContent());
    problem(exchange("refresh", refreshed.refreshToken(), correlation()), 401, "INVALID_REFRESH_TOKEN");
  }

  private ResultActions exchangeWithInvalidBearer(String operation, Map<String, String> body) throws Exception {
    if ("refresh".equals(operation)) {
      return mvc.perform(BrowserSessionRequests.restore(body.get("refreshToken"), correlation())
          .header(HttpHeaders.AUTHORIZATION, "Bearer invalid"));
    }
    return mvc.perform(post(AUTH + operation).header(HttpHeaders.AUTHORIZATION, "Bearer invalid")
        .accept(MediaType.APPLICATION_JSON).contentType(MediaType.APPLICATION_JSON)
        .content(json.writeValueAsBytes(body)));
  }

  @Test
  void malformedRequestsReturnSafeProblemsWithBoundedStringCredentials() throws Exception {
    String email = "nobody@example.test";
    problem(login(email, "é".repeat(37), correlation()), 400, "VALIDATION_ERROR")
        .andExpect(jsonPath("$.fieldErrors.password").exists());
    problem(login(email, "x".repeat(73), correlation()), 400, "VALIDATION_ERROR");
    problem(login("not-an-email", PASSWORD, correlation()), 400, "VALIDATION_ERROR");
    problem(postJson("login", Map.of("email", email, "password", 123), correlation()),
        400, "VALIDATION_ERROR");
    problem(postJson("login", Map.of("email", email), correlation()), 400, "VALIDATION_ERROR");
    problem(postJson("login", Map.of("email", email, "password", PASSWORD, "role", "PLATFORM_ADMIN"),
        correlation()), 400, "VALIDATION_ERROR");
    problem(exchange("refresh", "", correlation()), 401, "INVALID_REFRESH_TOKEN");
    problem(exchange("refresh", "x".repeat(257), correlation()), 401, "INVALID_REFRESH_TOKEN");
    problem(postJson("logout", Map.of("refreshToken", true), correlation()), 400, "VALIDATION_ERROR");
    problem(postJson("logout", Map.of(), correlation()), 400, "VALIDATION_ERROR");
    problem(exchange("refresh", "unknown-token", correlation()), 401, "INVALID_REFRESH_TOKEN");
  }

  @Test
  void tokensAndCredentialCanariesAreAbsentFromLogsAndAudit(CapturedOutput output) throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    String firstId = correlation();
    String refreshId = correlation();
    String logoutId = correlation();
    String unknownId = correlation();
    String unknownEmail = "unknown-" + UUID.randomUUID() + "@example.test";
    var issued = pair(login(user.getEmail(), PASSWORD, firstId));
    var renewed = pair(exchange("refresh", issued.refreshToken(), correlation()));
    problem(exchange("refresh", issued.refreshToken(), refreshId), 401, "INVALID_REFRESH_TOKEN");
    exchange("logout", renewed.refreshToken(), logoutId).andExpect(status().isNoContent());
    problem(login(unknownEmail, PASSWORD, unknownId), 401, "INVALID_CREDENTIALS");
    bearer(renewed.accessToken()).andExpect(status().isNoContent());
    String invalidBearer = renewed.accessToken() + "invalid";
    problem(bearer(invalidBearer), 401, "INVALID_TOKEN");
    String rejectedPassword = UUID.randomUUID().toString();
    String deniedId = correlation();
    problem(login(user.getEmail(), rejectedPassword, deniedId), 401, "INVALID_CREDENTIALS");
    var context = (LoggerContext) LoggerFactory.getILoggerFactory();
    var emailAppender = (FileAppender<?>) context.getLogger("paylite.email").getAppender("EMAIL_FILE");
    String emailLog = Files.readString(Path.of(emailAppender.getFile()));
    String console = output.getAll();
    assertTrue(console.contains(logoutId), "The captured console must include the exercised request");
    String auditDetails = List.of(firstId, refreshId, logoutId, unknownId, deniedId)
        .stream().map(id -> auditRow(id).toString()).reduce("", String::concat);
    for (String secret : List.of(PASSWORD, rejectedPassword, fixtureHash, unknownEmail, invalidBearer,
        issued.accessToken(), renewed.accessToken(),
        issued.refreshToken(), renewed.refreshToken())) {
      assertFalse(console.contains(secret), "Sensitive value in console output");
      assertFalse(emailLog.contains(secret), "Sensitive value in email file");
      assertFalse(auditDetails.contains(secret), "Sensitive value in audit records");
    }
  }

  private User fixture(RoleType role, MerchantStatus state, boolean enabled) {
    return tx.execute(status -> {
      Merchant merchant = null;
      if (role != RoleType.PLATFORM_ADMIN) {
        merchant = new Merchant("Synthetic tenant", UUID.randomUUID() + "@example.test", START);
        switch (state) {
          case ACTIVE -> merchant.approve(START);
          case REJECTED -> merchant.changeStatus(MerchantStatus.REJECTED, START);
          case SUSPENDED -> {
            merchant.approve(START);
            merchant.changeStatus(MerchantStatus.SUSPENDED, START);
          }
          case PENDING -> {
          }
        }
        merchants.save(merchant);
      }
      return addUser(merchant, role, enabled);
    });
  }

  private User addUser(Merchant merchant, RoleType role, boolean enabled) {
    User user = new User(merchant, roles.findByName(role).orElseThrow(),
        UUID.randomUUID() + "@example.test", fixtureHash, "Synthetic operator", START);
    if (!enabled) {
      user.disable(START);
    }
    return users.save(user);
  }

  private String syntheticAdmin() {
    return accessTokens.issue(UUID.randomUUID(), UUID.randomUUID(), RoleType.MERCHANT_ADMIN,
        List.of("USER_MANAGE"), START, START.plusSeconds(300));
  }

  private String sign(ObjectNode raw, JWSAlgorithm algorithm, KeyPair keys) throws Exception {
    var header = new JWSHeader.Builder(algorithm).type(JOSEObjectType.JWT).build();
    var jwt = new JWSObject(header, new Payload(json.writeValueAsBytes(raw)));
    jwt.sign(new RSASSASigner((RSAPrivateKey) keys.getPrivate()));
    return jwt.serialize();
  }

  private record BrowserLogin(String refresh, String ref, String jwt) {

    @Override
    public String toString() {
      return "BrowserLogin[REDACTED]";
    }
  }

  private BrowserLogin browserLogin(User user) throws Exception {
    var result = mvc.perform(post(AUTH + "browser/login").header("X-PayLite-Browser", "1")
            .header("Sec-Fetch-Site", "same-origin").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("email", user.getEmail(), "password", PASSWORD))))
        .andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.refreshToken").doesNotExist())
        .andExpect(jsonPath("$.expiresIn").value(300))
        .andExpect(jsonPath("$.idleRemainingMs").value(900000))
        .andExpect(jsonPath("$.absoluteRemainingMs").value(36000000))
        .andReturn().getResponse();
    String setCookie = result.getHeader(HttpHeaders.SET_COOKIE);
    assertTrue(setCookie.contains("HttpOnly") && setCookie.contains("Secure")
        && setCookie.contains("SameSite=Strict") && setCookie.contains("Path=/gateway/merchant/api/v1/auth/browser"));
    var body = json.readTree(result.getContentAsByteArray());
    return new BrowserLogin(cookieValue(setCookie), body.get("sessionRef").asText(), body.get("accessToken").asText());
  }

  private static String cookieValue(String cookie) {
    assertTrue(cookie.startsWith("PAYLITE_RT="));
    return cookie.substring("PAYLITE_RT=".length(), cookie.indexOf(';'));
  }

  private ResultActions browser(String action, String secret, String session) throws Exception {
    var request = post(AUTH + "browser/" + action).header("X-PayLite-Browser", "1")
        .cookie(new jakarta.servlet.http.Cookie("PAYLITE_RT", secret));
    if (session != null) {
      request.header("X-PayLite-Session", session);
    }
    return mvc.perform(request);
  }

  @Test
  void repeatedReloadReusesJwtAndKeepsIdleDeadlineAndCookie() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var login = browserLogin(user);
    for (int seconds : List.of(5, 10, 60, 275)) {
      clock.set(START.plusSeconds(seconds));
      var response = browser("refresh", login.refresh(), null).andExpect(status().isOk())
          .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE))
          .andExpect(jsonPath("$.refreshToken").doesNotExist())
          .andExpect(jsonPath("$.expiresIn").value(300 - seconds))
          .andExpect(jsonPath("$.idleRemainingMs").value((900 - seconds) * 1000))
          .andReturn().getResponse();
      assertTrue(login.jwt().equals(json.readTree(response.getContentAsByteArray()).get("accessToken").asText()));
    }
    assertThat(tokenCount(user)).isOne();
    assertThat(token(login.refresh()).getLastActivityAt()).isEqualTo(START);
  }

  @Test
  void noRenewalUntilDemandAndReplayCannotRestore() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var login = browserLogin(user);
    clock.set(START.plusSeconds(270));
    var response = browser("refresh", login.refresh(), login.ref()).andExpect(status().isOk())
        .andExpect(jsonPath("$.expiresIn").value(300))
        .andExpect(jsonPath("$.sessionRef").value(login.ref()))
        .andExpect(jsonPath("$.refreshToken").doesNotExist()).andReturn().getResponse();
    String next = cookieValue(response.getHeader(HttpHeaders.SET_COOKIE));
    assertFalse(next.equals(login.refresh()));
    assertThat(token(login.refresh()).isRevoked()).isTrue();
    assertThat(token(next).getLastActivityAt()).isEqualTo(START.plusSeconds(270));
    assertThat(token(next).getExpiresAt()).isEqualTo(START.plusSeconds(36000));
    problem(browser("refresh", login.refresh(), null), 401, "INVALID_REFRESH_TOKEN");
    browser("refresh", next, null).andExpect(status().isOk());
    assertThat(tokenCount(user)).isEqualTo(2);
  }

  @Test
  void passiveRestoreAfterExpiryCannotExtendIdleOrCreateAnOverlongJwt() throws Exception {
    var login = browserLogin(fixture(RoleType.MERCHANT_STAFF, MerchantStatus.ACTIVE, true));
    clock.set(START.plusSeconds(850));
    var response = browser("refresh", login.refresh(), null).andExpect(status().isOk())
        .andExpect(jsonPath("$.expiresIn").value(50))
        .andExpect(jsonPath("$.idleRemainingMs").value(50000)).andReturn().getResponse();
    String next = cookieValue(response.getHeader(HttpHeaders.SET_COOKIE));
    assertThat(token(next).getLastActivityAt()).isEqualTo(START);
    clock.set(START.plusSeconds(900));
    problem(browser("refresh", next, null), 401, "INVALID_REFRESH_TOKEN");
    problem(browser("activity", next, login.ref()), 401, "INVALID_REFRESH_TOKEN");
  }

  @Test
  void activityUpdatesOnlyTheRightSessionAndNeverMintsOrExtendsAbsoluteExpiry() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var login = browserLogin(user);
    var independent = browserLogin(user);
    clock.set(START.plusSeconds(899));
    problem(browser("activity", login.refresh(), independent.ref()), 401, "INVALID_REFRESH_TOKEN");
    problem(browser("logout", login.refresh(), independent.ref()), 401, "INVALID_REFRESH_TOKEN");
    problem(browser("refresh", login.refresh(), independent.ref()), 401, "INVALID_REFRESH_TOKEN");
    browser("activity", login.refresh(), login.ref()).andExpect(status().isNoContent())
        .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    assertThat(tokenCount(user)).isEqualTo(2);
    assertThat(token(login.refresh()).getLastActivityAt()).isEqualTo(START.plusSeconds(899));
    assertThat(token(independent.refresh()).getLastActivityAt()).isEqualTo(START);
    clock.set(START.plusSeconds(900));
    problem(browser("refresh", independent.refresh(), null), 401, "INVALID_REFRESH_TOKEN");
    for (int seconds = 1600; seconds < 36000; seconds += 800) {
      clock.set(START.plusSeconds(seconds));
      browser("activity", login.refresh(), login.ref()).andExpect(status().isNoContent());
    }
    clock.set(START.plusSeconds(35980));
    var response = browser("refresh", login.refresh(), login.ref()).andExpect(status().isOk())
        .andExpect(jsonPath("$.expiresIn").value(20)).andReturn().getResponse();
    String next = cookieValue(response.getHeader(HttpHeaders.SET_COOKIE));
    clock.set(START.plusSeconds(36000));
    problem(browser("refresh", next, login.ref()), 401, "INVALID_REFRESH_TOKEN");
    problem(browser("activity", next, login.ref()), 401, "INVALID_REFRESH_TOKEN");
  }

  @Test
  void browserLogoutClearsCookieAndRevokesCachedSession() throws Exception {
    var login = browserLogin(fixture(RoleType.MERCHANT_STAFF, MerchantStatus.ACTIVE, true));
    var response = browser("logout", login.refresh(), login.ref()).andExpect(status().isNoContent())
        .andReturn().getResponse();
    assertTrue(response.getHeader(HttpHeaders.SET_COOKIE).contains("Max-Age=0"));
    assertThat(token(login.refresh()).isRevoked()).isTrue();
    problem(browser("refresh", login.refresh(), null), 401, "INVALID_REFRESH_TOKEN");
  }

  @Test
  void browserEndpointsRequireSameOriginCustomHeader() throws Exception {
    problem(mvc.perform(post(AUTH + "browser/refresh")), 403, "ACCESS_DENIED");
    problem(mvc.perform(post(AUTH + "browser/refresh").header("X-PayLite-Browser", "1")
        .header("Sec-Fetch-Site", "cross-site")), 403, "ACCESS_DENIED");
    problem(mvc.perform(post(AUTH + "browser/login").contentType(MediaType.APPLICATION_JSON)
            .content(json.writeValueAsBytes(Map.of("email", "x@example.com", "password", PASSWORD)))),
        403, "ACCESS_DENIED");
    problem(browser("refresh", "bad", null), 401, "INVALID_REFRESH_TOKEN");
  }

  @Test
  void cacheDoesNotOverrideRoleChangeOrSuspension() throws Exception {
    User user = fixture(RoleType.MERCHANT_ADMIN, MerchantStatus.ACTIVE, true);
    var login = browserLogin(user);
    tx.executeWithoutResult(status -> users.findById(user.getId()).orElseThrow()
        .changeRole(roles.findByName(RoleType.MERCHANT_STAFF).orElseThrow(), START));
    var response = browser("refresh", login.refresh(), null).andExpect(status().isOk()).andReturn().getResponse();
    String next = cookieValue(response.getHeader(HttpHeaders.SET_COOKIE));
    var jwt = json.readTree(response.getContentAsByteArray()).get("accessToken").asText();
    assertThat(jwtDecoder.decode(jwt).getClaimAsString("role")).isEqualTo("MERCHANT_STAFF");
    tx.executeWithoutResult(status -> merchants.findById(user.getMerchant().getId()).orElseThrow()
        .changeStatus(MerchantStatus.SUSPENDED, START));
    problem(browser("refresh", next, null), 401, "INVALID_REFRESH_TOKEN");
  }

  private ResultActions login(String email, String password, String id) throws Exception {
    return postJson("login", Map.of("email", email, "password", password), id);
  }

  private ResultActions exchange(String operation, String token, String id) throws Exception {
    if ("refresh".equals(operation)) {
      return mvc.perform(BrowserSessionRequests.restore(token, id));
    }
    return postJson(operation, Map.of("refreshToken", token), id);
  }

  private ResultActions postJson(String operation, Map<String, ?> body, String id) throws Exception {
    return mvc.perform(post(AUTH + operation).header("X-Correlation-Id", id)
        .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
  }

  private ResultActions bearer(String token) throws Exception {
    return mvc.perform(get(PROTECTED).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
  }

  private TokenPair pair(ResultActions result) throws Exception {
    result.andExpect(status().isOk()).andExpect(header().string("Cache-Control", "no-store"))
        .andExpect(jsonPath("$.tokenType").value("Bearer"));
    return BrowserSessionRequests.pair(json, result);
  }

  private static ResultActions problem(ResultActions result, int statusCode, String code) throws Exception {
    return result.andExpect(status().is(statusCode)).andExpect(content().contentTypeCompatibleWith(
        MediaType.APPLICATION_PROBLEM_JSON)).andExpect(jsonPath("$.code").value(code));
  }

  private static int responseStatus(ResultActions actions) {
    return actions.andReturn().getResponse().getStatus();
  }

  private static String correlation() {
    return UUID.randomUUID().toString();
  }

  private Map<String, Object> auditRow(String id) {
    return jdbc.queryForMap("""
        SELECT event_type, outcome, actor_user_id, merchant_id, target_id, details
        FROM merchant_access.audit_events WHERE correlation_id = ?
        """, id);
  }

  private int failedAttempts(User user) {
    return users.findById(user.getId()).orElseThrow().getFailedLoginCount();
  }

  private RefreshToken token(String rawToken) throws Exception {
    byte[] h = MessageDigest.getInstance("SHA-256").digest(rawToken.getBytes(StandardCharsets.UTF_8));
    return tokens.findByTokenHash(HexFormat.of().formatHex(h)).orElseThrow();
  }

  private int activeCount(UUID sessionId) {
    return jdbc.queryForObject("""
        SELECT COUNT(*) FROM merchant_access.refresh_tokens WHERE session_id = ? AND revoked_at IS NULL
        """, Integer.class, sessionId);
  }

  private int tokenCount(User user) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM merchant_access.refresh_tokens WHERE user_id = ?",
        Integer.class, user.getId());
  }

  private static List<Integer> race(List<Callable<Integer>> requests) throws Exception {
    var barrier = new CyclicBarrier(requests.size());
    try (var pool = Executors.newFixedThreadPool(requests.size())) {
      List<Future<Integer>> stages = new ArrayList<>();
      for (Callable<Integer> request : requests) {
        stages.add(pool.submit(() -> {
          barrier.await(10, TimeUnit.SECONDS);
          return request.call();
        }));
      }
      List<Integer> results = new ArrayList<>();
      for (var stage : stages) {
        results.add(stage.get(30, TimeUnit.SECONDS));
      }
      return results;
    }
  }

  @TestConfiguration(proxyBeanMethods = false)
  static class Fixtures {

    @Bean
    @Primary
    TestClock authClock() {
      return new TestClock();
    }

    @Bean
    ProtectedOperation protectedOperation() {
      return new ProtectedOperation();
    }
  }

  static class TestClock extends Clock {

    private final AtomicReference<Instant> now = new AtomicReference<>(START);

    void set(Instant time) {
      now.set(time);
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return Clock.fixed(instant(), zone);
    }

    @Override
    public Instant instant() {
      return now.get();
    }
  }

  @TestComponent
  @RestController
  static class ProtectedOperation {

    @GetMapping(PROTECTED)
    @PreAuthorize("hasRole('MERCHANT_ADMIN') and hasAuthority('PERMISSION_USER_MANAGE')")
    @org.springframework.web.bind.annotation.ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    public void adminAction() {
    }
  }
}
