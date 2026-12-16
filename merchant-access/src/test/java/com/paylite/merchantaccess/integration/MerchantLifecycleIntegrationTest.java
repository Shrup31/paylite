package com.paylite.merchantaccess.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.core.FileAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.merchantaccess.dto.response.MerchantLifecycleResponse;
import com.paylite.merchantaccess.dto.response.MerchantRegistrationResponse;
import com.paylite.merchantaccess.dto.response.TokenPair;
import com.paylite.merchantaccess.email.LogEmailSender;
import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.Permission;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;
import com.paylite.merchantaccess.enums.MerchantStatus;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import com.paylite.merchantaccess.security.AccessTokens;
import com.paylite.merchantaccess.service.AuditService;
import com.paylite.merchantaccess.support.TestJwtKeys;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.paylite.merchantaccess.filter.CorrelationIdFilter.HEADER_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:p3_lifecycle;MODE=PostgreSQL;"
        + "DEFAULT_NULL_ORDERING=HIGH;LOCK_TIMEOUT=15000;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
@Import({MerchantLifecycleIntegrationTest.Fixtures.class, OpenApiContract.class})
@ExtendWith(OutputCaptureExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MerchantLifecycleIntegrationTest {
    private static final String ROUTE = "/api/v1/platform/merchants/{id}/";
    private static final String PASSWORD = "synthetic-" + UUID.randomUUID();
    private static final String APPROVAL_SUBJECT = "SUBJECT=Your PayLite merchant account is approved";
    private static final Instant START = Instant.parse("2026-12-11T08:00:00Z");
    private static final List<String> PLATFORM_GRANTS = List.of("MERCHANT_APPROVE", "MERCHANT_SUSPEND");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private TestClock clock;
    @Autowired private MerchantRepository merchants;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PasswordEncoder encoder;
    @Autowired private AccessTokens accessTokens;
    @Autowired private JwtDecoder decoder;
    @MockitoSpyBean private LogEmailSender emailSender;
    @MockitoSpyBean private AuditService audit;

    private String passwordHash;
    private Path emailLog;

    @BeforeAll
    void preparePasswordHash() {
        passwordHash = encoder.encode(PASSWORD);
    }

    @BeforeEach
    void resetClockAndVerifyIsolatedLogDestination() {
        clock.now.set(START);
        Logger logger = (Logger) LoggerFactory.getLogger("paylite.email");
        assertThat(logger.getAppender("EMAIL_FILE")).isInstanceOf(FileAppender.class);
        FileAppender<?> appender = (FileAppender<?>) logger.getAppender("EMAIL_FILE");
        assertThat(appender.isStarted()).isTrue();
        emailLog = Path.of(appender.getFile()).toAbsolutePath().normalize();
        Path isolatedRoot = Path.of(System.getProperty("java.io.tmpdir"), "paylite-email-tests")
                .toAbsolutePath().normalize();
        assertThat(emailLog.getParent().getParent()).isEqualTo(isolatedRoot);
        assertThat(emailLog).isRegularFile();
    }

    @Test
    void registrationApprovalAndLoginUseRealApisAndWriteCorrelatedWelcomeAndApproval(CapturedOutput output)
            throws Exception {
        String merchantEmail = email("merchant");
        String adminEmail = email("admin");
        String registrationId = correlation();
        var registered = register(merchantEmail, adminEmail, registrationId);
        assertThat(registered.status()).isEqualTo(MerchantStatus.PENDING);
        assertState(registered.merchantId(), MerchantStatus.PENDING, START);
        problem(login(adminEmail), 401, "INVALID_CREDENTIALS");
        assertThat(emailLinesFor(adminEmail)).singleElement().asString()
                .contains("correlationId=" + registrationId, "SUBJECT=Welcome to PayLite");

        User platform = operator();
        TokenPair platformPair = tokenPair(login(platform.getEmail()));
        String approvalId = correlation();
        Instant approvalTime = START.plusNanos(1_234_567);
        clock.now.set(approvalTime);
        assertTransition(registered.merchantId(), "approve", platformPair.accessToken(), approvalId,
                MerchantStatus.ACTIVE, START.plusNanos(1_234_000));
        assertAudit(approvalId, platform.getId(), registered.merchantId(), AuditEventType.MERCHANT_APPROVED,
                "PENDING", "ACTIVE");

        assertThat(emailLinesFor(merchantEmail)).singleElement().asString()
                .contains("correlationId=" + approvalId, APPROVAL_SUBJECT);
        String repeatId = correlation();
        problem(command(registered.merchantId(), "approve", platformPair.accessToken(), repeatId),
                409, "INVALID_MERCHANT_TRANSITION");
        assertNoAudit(repeatId);
        assertThat(emailLinesFor(merchantEmail)).hasSize(1);
        assertState(registered.merchantId(), MerchantStatus.ACTIVE, START.plusNanos(1_234_000));

        TokenPair merchantPair = tokenPair(login(adminEmail));
        var claims = decoder.decode(merchantPair.accessToken());
        assertThat(claims.getClaimAsString("userId")).isEqualTo(registered.adminUserId().toString());
        assertThat(claims.getClaimAsString("merchantId")).isEqualTo(registered.merchantId().toString());
        assertThat(claims.getClaimAsString("role")).isEqualTo("MERCHANT_ADMIN");
        assertThat(claims.getClaimAsStringList("permissions")).containsExactlyInAnyOrderElementsOf(
                currentGrants(RoleType.MERCHANT_ADMIN));
        String storedHash = jdbc.queryForObject("SELECT password_hash FROM merchant_access.users WHERE id = ?",
                String.class, registered.adminUserId());
        String sinks = Files.readString(emailLog) + output.getAll() + auditRows(approvalId);
        for (String secret : List.of(PASSWORD, storedHash, merchantPair.accessToken(), merchantPair.refreshToken(),
                platformPair.accessToken(), platformPair.refreshToken())) {
            assertFalse(sinks.contains(secret), "Sensitive value was written to an observed sink");
        }
    }

    @ParameterizedTest
    @CsvSource({"approve,PENDING,ACTIVE,MERCHANT_APPROVED", "reject,PENDING,REJECTED,MERCHANT_REJECTED",
            "suspend,ACTIVE,SUSPENDED,MERCHANT_SUSPENDED", "reactivate,SUSPENDED,ACTIVE,MERCHANT_REACTIVATED"})
    void eachCommandCommitsExactlyOneSuccessAndDisallowsRepetition(
            String action, MerchantStatus before, MerchantStatus after, AuditEventType event) throws Exception {
        Merchant merchant = merchant(before);
        User platform = operator();
        String bearer = signedPlatform(platform.getId(), PLATFORM_GRANTS);
        String firstId = correlation();
        Instant transitionTime = START.plusSeconds(1);
        clock.now.set(transitionTime);
        assertTransition(merchant.getId(), action, bearer, firstId, after, transitionTime);
        assertAudit(firstId, platform.getId(), merchant.getId(), event, before.name(), after.name());

        String secondId = correlation();
        clock.now.set(transitionTime.plusSeconds(1));
        problem(command(merchant.getId(), action, bearer, secondId), 409, "INVALID_MERCHANT_TRANSITION");
        assertState(merchant.getId(), after, transitionTime);
        assertNoAudit(secondId);
        assertThat(emailLinesFor(merchant.getEmail())).hasSize(action.equals("approve") ? 1 : 0);
    }

    @ParameterizedTest
    @CsvSource({"approve,ACTIVE", "approve,SUSPENDED", "approve,REJECTED", "reject,ACTIVE",
            "reject,SUSPENDED", "suspend,PENDING", "suspend,REJECTED", "reactivate,PENDING", "reactivate,REJECTED"})
    void illegalEdgesKeepStatusAndTimestamp(String action, MerchantStatus before) throws Exception {
        Merchant merchant = merchant(before);
        String id = correlation();
        clock.now.set(START.plusSeconds(1));
        problem(command(merchant.getId(), action, signedPlatform(operator().getId(), PLATFORM_GRANTS), id),
                409, "INVALID_MERCHANT_TRANSITION");
        assertState(merchant.getId(), before, START);
        assertNoAudit(id);
        assertThat(emailLinesFor(merchant.getEmail())).isEmpty();
    }

    @Test
    void inputAndMissingTargetHaveSafeProblemResponses() throws Exception {
        Merchant merchant = merchant(MerchantStatus.PENDING);
        String bearer = signedPlatform(operator().getId(), PLATFORM_GRANTS);
        for (String invalid : List.of("not-a-uuid", "1-2-3-4-5")) {
            problem(mvc.perform(request(invalid, "approve", bearer, correlation())), 400, "VALIDATION_ERROR");
        }
        problem(mvc.perform(request(merchant.getId(), "approve", bearer, correlation())
                        .contentType(MediaType.APPLICATION_JSON).content("{}")),
                400, "VALIDATION_ERROR");
        problem(mvc.perform(request(merchant.getId(), "approve", bearer, correlation())
                        .contentType(MediaType.TEXT_PLAIN).content(" ")),
                400, "VALIDATION_ERROR");
        problem(mvc.perform(request(merchant.getId(), "approve", bearer, correlation())
                        .contentType(MediaType.MULTIPART_FORM_DATA).content("unexpected multipart payload")),
                400, "VALIDATION_ERROR");
        problem(mvc.perform(request(merchant.getId(), "approve", bearer, correlation())
                        .queryParam("actorId", UUID.randomUUID().toString()).queryParam("status", "ACTIVE")),
                400, "VALIDATION_ERROR");
        problem(command(UUID.randomUUID(), "approve", bearer, correlation()), 404, "MERCHANT_NOT_FOUND");
        problem(command(merchant.getId(), "archive", bearer, correlation()), 403, "ACCESS_DENIED");
        assertState(merchant.getId(), MerchantStatus.PENDING, START);
        assertThat(emailLinesFor(merchant.getEmail())).isEmpty();
    }

    @Test
    void bearerChainRejectsMissingTamperedAndExpiredTokensOnTheRealRoute() throws Exception {
        UUID merchantId = merchant(MerchantStatus.PENDING).getId();
        UUID operator = operator().getId();
        String valid = signedPlatform(operator, PLATFORM_GRANTS);
        int signature = valid.lastIndexOf('.') + 1;
        String tampered = valid.substring(0, signature) + (valid.charAt(signature) == 'A' ? 'B' : 'A')
                + valid.substring(signature + 1);
        String expired = accessTokens.issue(operator, null, RoleType.PLATFORM_ADMIN, PLATFORM_GRANTS,
                START.minusSeconds(300), START);
        problem(mvc.perform(post(ROUTE + "approve", merchantId)), 401, "INVALID_TOKEN")
                .andExpect(jsonPath("$.detail").value("Authentication required"))
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"));
        problem(command(merchantId, "approve", tampered, correlation()), 401, "INVALID_TOKEN");
        problem(command(merchantId, "approve", expired, correlation()), 401, "INVALID_TOKEN");
        assertState(merchantId, MerchantStatus.PENDING, START);
    }

    @Test
    void merchantStaffAndAdminCannotInvokeAnyPlatformCommandEvenWithAssertedGrants() throws Exception {
        Merchant tenant = merchant(MerchantStatus.ACTIVE);
        Merchant target = merchant(MerchantStatus.PENDING);
        var platform = operator();
        for (RoleType role : List.of(RoleType.MERCHANT_STAFF, RoleType.MERCHANT_ADMIN)) {
            User merchantUser = account(tenant, role);
            String realToken = tokenPair(login(merchantUser.getEmail())).accessToken();
            for (String action : List.of("approve", "reject", "suspend", "reactivate")) {
                String id = correlation();
                problem(command(target.getId(), action, realToken, id), 403, "ACCESS_DENIED");
                assertNoAudit(id);
            }
            String withGrants = accessTokens.issue(merchantUser.getId(), tenant.getId(), role,
                    PLATFORM_GRANTS, START, START.plusSeconds(300));
            problem(mvc.perform(request(target.getId(), "approve", withGrants, correlation())
                            .queryParam("actorId", platform.getId().toString()).queryParam("role", "PLATFORM_ADMIN")),
                    403, "ACCESS_DENIED");
            String falsePlatformRole = signedPlatform(merchantUser.getId(), PLATFORM_GRANTS);
            problem(command(target.getId(), "approve", falsePlatformRole, correlation()), 403, "ACCESS_DENIED");
            String merchantScopedPlatform = accessTokens.issue(merchantUser.getId(), tenant.getId(),
                    RoleType.PLATFORM_ADMIN, PLATFORM_GRANTS, START, START.plusSeconds(300));
            problem(command(target.getId(), "approve", merchantScopedPlatform, correlation()), 401, "INVALID_TOKEN");
        }
        assertState(target.getId(), MerchantStatus.PENDING, START);
    }

    @ParameterizedTest
    @CsvSource({"approve,MERCHANT_SUSPEND", "reject,MERCHANT_SUSPEND",
            "suspend,MERCHANT_APPROVE", "reactivate,MERCHANT_APPROVE"})
    void eachCommandEnforcesTheRequiredJwtGrant(String action, String otherGrant) throws Exception {
        User platform = operator();
        String bearer = signedPlatform(platform.getId(), List.of(otherGrant));
        problem(command(UUID.randomUUID(), action, bearer, correlation()), 403, "ACCESS_DENIED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "locked", "demoted", "absent", "grant removed"})
    void oldTokenCannotBypassPersistedPlatformEligibility(String change) throws Exception {
        User platform = operator();
        Merchant target = merchant(MerchantStatus.PENDING);
        String bearer = signedPlatform(platform.getId(), PLATFORM_GRANTS);
        UUID platformRole = roles.findByName(RoleType.PLATFORM_ADMIN).orElseThrow().getId();
        UUID approve = jdbc.queryForObject("SELECT id FROM merchant_access.permissions WHERE name = 'MERCHANT_APPROVE'",
                UUID.class);
        switch (change) {
            case "disabled" -> jdbc.update("UPDATE merchant_access.users SET enabled = false WHERE id = ?",
                    platform.getId());
            case "locked" -> jdbc.update("UPDATE merchant_access.users SET locked_until = ? WHERE id = ?",
                    OffsetDateTime.ofInstant(START.plusSeconds(60), ZoneOffset.UTC), platform.getId());
            case "demoted" -> jdbc.update("UPDATE merchant_access.users SET role_id = ?, merchant_id = ? WHERE id = ?",
                    roles.findByName(RoleType.MERCHANT_STAFF).orElseThrow().getId(), target.getId(), platform.getId());
            case "absent" -> users.deleteById(platform.getId());
            case "grant removed" -> jdbc.update("""
                    DELETE FROM merchant_access.role_permissions WHERE role_id = ? AND permission_id = ?
                    """, platformRole, approve);
            default -> throw new AssertionError("Unexpected eligibility fixture");
        }
        try {
            for (UUID targetId : List.of(target.getId(), UUID.randomUUID())) {
                String id = correlation();
                problem(command(targetId, "approve", bearer, id), 403, "ACCESS_DENIED");
                assertNoAudit(id);
            }
            assertState(target.getId(), MerchantStatus.PENDING, START);
            assertThat(emailLinesFor(target.getEmail())).isEmpty();
        } finally {
            if (change.equals("grant removed")) {
                jdbc.update("INSERT INTO merchant_access.role_permissions (role_id, permission_id) VALUES (?, ?)",
                        platformRole, approve);
            }
        }
    }

    @Test
    void suspensionRevokesAllMerchantSessionsAndReactivationAllowsOnlyFreshSessions() throws Exception {
        Merchant target = merchant(MerchantStatus.ACTIVE);
        User admin = account(target, RoleType.MERCHANT_ADMIN);
        User staff = account(target, RoleType.MERCHANT_STAFF);
        User unrelated = account(merchant(MerchantStatus.ACTIVE), RoleType.MERCHANT_ADMIN);
        User platform = operator();
        TokenPair platformPair = tokenPair(login(platform.getEmail()));
        TokenPair otherPair = tokenPair(login(unrelated.getEmail()));
        TokenPair adminFirst = tokenPair(login(admin.getEmail()));
        TokenPair adminSecond = tokenPair(login(admin.getEmail()));
        TokenPair staffPair = tokenPair(login(staff.getEmail()));
        assertThat(activeRefresh(admin.getId())).isEqualTo(2);
        assertThat(activeRefresh(staff.getId())).isEqualTo(1);

        clock.now.set(START.plusSeconds(1));
        assertTransition(target.getId(), "suspend", platformPair.accessToken(), correlation(),
                MerchantStatus.SUSPENDED, clock.instant());
        assertThat(activeRefresh(admin.getId())).isZero();
        assertThat(activeRefresh(staff.getId())).isZero();
        problem(login(admin.getEmail()), 401, "INVALID_CREDENTIALS");
        for (TokenPair old : List.of(adminFirst, adminSecond, staffPair)) {
            problem(refresh(old), 401, "INVALID_REFRESH_TOKEN");
        }
        assertThat(decoder.decode(adminFirst.accessToken()).getClaimAsString("userId"))
                .isEqualTo(admin.getId().toString());
        assertThat(activeRefresh(unrelated.getId())).isEqualTo(1);
        assertThat(activeRefresh(platform.getId())).isEqualTo(1);
        refresh(otherPair).andExpect(status().isOk());
        refresh(platformPair).andExpect(status().isOk());

        clock.now.set(START.plusSeconds(2));
        assertTransition(target.getId(), "reactivate", platformPair.accessToken(), correlation(),
                MerchantStatus.ACTIVE, clock.instant());
        for (TokenPair old : List.of(adminFirst, adminSecond, staffPair)) {
            problem(refresh(old), 401, "INVALID_REFRESH_TOKEN");
        }
        tokenPair(login(admin.getEmail()));
        assertThat(activeRefresh(admin.getId())).isEqualTo(1);
        assertThat(emailLinesFor(target.getEmail())).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"approve,PENDING,MERCHANT_APPROVED", "suspend,ACTIVE,MERCHANT_SUSPENDED"})
    void mandatoryAuditFailureRollsBackStateRevocationsAndMail(
            String action, MerchantStatus before, AuditEventType event) throws Exception {
        Merchant target = merchant(before);
        User platform = operator();
        User admin = account(target, RoleType.MERCHANT_ADMIN);
        TokenPair session = before == MerchantStatus.ACTIVE ? tokenPair(login(admin.getEmail())) : null;
        String id = correlation();
        String canary = UUID.randomUUID().toString();
        doThrow(new DataIntegrityViolationException(canary)).when(audit)
                .record(eq(event), eq(AuditOutcome.SUCCESS), eq(platform.getId()), eq(target.getId()),
                        eq("MERCHANT"), eq(target.getId()), anyString());
        clock.now.set(START.plusSeconds(1));
        var response = problem(command(target.getId(), action, signedPlatform(platform.getId(), PLATFORM_GRANTS), id),
                500, "INTERNAL_SERVER_ERROR").andReturn().getResponse();
        assertThat(response.getContentAsString()).doesNotContain(canary);
        assertState(target.getId(), before, START);
        assertNoAudit(id);
        assertThat(emailLinesFor(target.getEmail())).isEmpty();
        if (session != null) {
            assertThat(activeRefresh(admin.getId())).isEqualTo(1);
            refresh(session).andExpect(status().isOk());
        }
    }

    @Test
    void approvalEventFromAnOuterTransactionIsDeliveredOnlyIfThatTransactionCommits() throws Exception {
        Merchant target = merchant(MerchantStatus.PENDING);
        String bearer = signedPlatform(operator().getId(), PLATFORM_GRANTS);
        String id = correlation();
        transactions.executeWithoutResult(transaction -> {
            try {
                command(target.getId(), "approve", bearer, id).andExpect(status().isOk());
                assertThat(emailLinesFor(target.getEmail())).isEmpty();
                transaction.setRollbackOnly();
            } catch (Exception exception) {
                throw new AssertionError(exception);
            }
        });
        assertState(target.getId(), MerchantStatus.PENDING, START);
        assertNoAudit(id);
        assertThat(emailLinesFor(target.getEmail())).isEmpty();
    }

    @Test
    void notificationFailureIsCorrelatedAndDoesNotUndoApproval(CapturedOutput output) throws Exception {
        Merchant target = merchant(MerchantStatus.PENDING);
        User platform = operator();
        String id = correlation();
        String canary = UUID.randomUUID().toString();
        doThrow(new IllegalStateException(canary)).when(emailSender)
                .send(eq(target.getEmail()), anyString(), anyString());

        assertTransition(target.getId(), "approve", signedPlatform(platform.getId(), PLATFORM_GRANTS), id,
                MerchantStatus.ACTIVE, START);
        assertAudit(id, platform.getId(), target.getId(), AuditEventType.MERCHANT_APPROVED, "PENDING", "ACTIVE");
        assertThat(emailLinesFor(target.getEmail())).isEmpty();
        assertThat(output.getAll()).containsPattern("correlationId=" + id
                + "[^\r\n]+Approval email operation failed for merchantId=" + target.getId()).doesNotContain(canary);
    }

    @ParameterizedTest
    @CsvSource({"approve,reject,ACTIVE,MERCHANT_APPROVED", "reject,approve,REJECTED,MERCHANT_REJECTED",
            "approve,approve,ACTIVE,MERCHANT_APPROVED"})
    void concurrentInitialDecisionsHaveOneWinner(String firstAction, String secondAction, MerchantStatus expected,
                                                AuditEventType event) throws Exception {
        Merchant target = merchant(MerchantStatus.PENDING);
        User platform = operator();
        User secondPlatform = operator();
        String firstId = correlation();
        String secondId = correlation();
        clock.now.set(START.plusSeconds(1));
        raceWithMerchantLock(target.getId(),
                () -> command(target.getId(), firstAction, signedPlatform(platform.getId(), PLATFORM_GRANTS), firstId)
                        .andExpect(status().isOk()),
                () -> problem(command(target.getId(), secondAction,
                        signedPlatform(secondPlatform.getId(), PLATFORM_GRANTS), secondId),
                        409, "INVALID_MERCHANT_TRANSITION"));
        assertState(target.getId(), expected, clock.instant());
        assertAudit(firstId, platform.getId(), target.getId(), event, "PENDING", expected.name());
        assertNoAudit(secondId);
        List<String> mail = emailLinesFor(target.getEmail());
        if (expected == MerchantStatus.ACTIVE) {
            assertThat(mail).singleElement().asString().contains("correlationId=" + firstId, APPROVAL_SUBJECT);
        } else {
            assertThat(mail).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void noRefreshSuccessorSurvivesEitherOrderingOfConcurrentSuspensionAndRefresh(boolean refreshFirst)
            throws Exception {
        Merchant target = merchant(MerchantStatus.ACTIVE);
        User admin = account(target, RoleType.MERCHANT_ADMIN);
        User platform = operator();
        TokenPair original = tokenPair(login(admin.getEmail()));
        String id = correlation();
        String bearer = signedPlatform(platform.getId(), PLATFORM_GRANTS);
        clock.now.set(START.plusSeconds(1));
        Callable<ResultActions> suspend = () -> command(target.getId(), "suspend", bearer, id)
                .andExpect(status().isOk());
        if (refreshFirst) {
            var rotated = new AtomicReference<TokenPair>();
            raceWithMerchantLock(target.getId(), () -> {
                ResultActions result = refresh(original);
                rotated.set(tokenPair(result));
                return result;
            }, suspend);
            problem(refresh(rotated.get()), 401, "INVALID_REFRESH_TOKEN");
        } else {
            raceWithMerchantLock(target.getId(), suspend, () -> problem(refresh(original),
                    401, "INVALID_REFRESH_TOKEN"));
        }
        assertState(target.getId(), MerchantStatus.SUSPENDED, clock.instant());
        assertAudit(id, platform.getId(), target.getId(), AuditEventType.MERCHANT_SUSPENDED, "ACTIVE", "SUSPENDED");
        assertThat(activeRefresh(admin.getId())).isZero();
    }

    @Test
    void generatedOpenApiDescribesBodylessBearerOperations() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse();
        var docs = json.readTree(response.getContentAsByteArray());
        var paths = docs.path("paths");
        for (String action : List.of("approve", "reject", "suspend", "reactivate")) {
            var operation = paths.path("/api/v1/platform/merchants/{merchantId}/" + action).path("post");
            assertThat(operation.path("security").get(0).has("bearerAuth")).isTrue();
            assertThat(operation.has("requestBody")).isFalse();
            var parameters = operation.required("parameters").valueStream()
                    .map(parameter -> OpenApiContract.resolve(docs, parameter)).toList();
            assertThat(parameters).extracting(parameter -> parameter.path("name").asText())
                    .containsExactlyInAnyOrder("merchantId", "X-Correlation-Id");
            var id = parameters.stream().filter(param -> param.path("in").asText().equals("path"))
                    .findFirst().orElseThrow();
            assertThat(id.at("/schema/format").asText()).isEqualTo("uuid");
            for (String code : List.of("200", "400", "401", "403", "404", "409", "500")) {
                assertThat(operation.path("responses").has(code)).as("OpenAPI response %s for %s", code, action)
                        .isTrue();
            }
        }
    }

    // Hold the first request's real transaction open until H2 reports the second is blocked by its row lock.
    private void raceWithMerchantLock(UUID merchantId, Callable<ResultActions> first, Callable<ResultActions> second)
            throws Exception {
        var owner = new CompletableFuture<Long>();
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var winner = pool.submit(() -> transactions.executeWithoutResult(transaction -> {
                try {
                    merchants.findByIdForUpdate(merchantId).orElseThrow();
                    first.call();
                    owner.complete(jdbc.queryForObject("SELECT SESSION_ID()", Long.class));
                    assertThat(release.await(12, TimeUnit.SECONDS)).isTrue();
                } catch (Exception | AssertionError failure) {
                    owner.completeExceptionally(failure);
                    throw new AssertionError(failure);
                }
            }));
            try {
                long blockingSession = owner.get(10, TimeUnit.SECONDS);
                var loser = pool.submit(second);
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                while (!waitsOn(blockingSession)) {
                    if (loser.isDone()) {
                        loser.get();
                        throw new AssertionError("Competing request did not wait for the merchant lock");
                    }
                    assertThat(System.nanoTime() - deadline).as("time remaining to observe the H2 row lock")
                            .isNegative();
                }
                release.countDown();
                winner.get(10, TimeUnit.SECONDS);
                loser.get(10, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
    }

    private boolean waitsOn(long sessionId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS WHERE BLOCKER_ID = ?",
                Integer.class, sessionId) > 0;
    }

    private void assertTransition(UUID merchantId, String action, String bearer, String id, MerchantStatus state,
                                  Instant at) throws Exception {
        var response = command(merchantId, action, bearer, id)
                .andExpect(status().isOk()).andExpect(header().string(HEADER_NAME, id))
                .andExpect(jsonPath("$.updatedAt").isString()).andReturn().getResponse();
        var payload = json.readTree(response.getContentAsByteArray());
        assertThat(payload.size()).isEqualTo(3);
        assertThat(payload.path("updatedAt").asText()).endsWith("Z");
        assertThat(json.treeToValue(payload, MerchantLifecycleResponse.class))
                .isEqualTo(new MerchantLifecycleResponse(merchantId, state, at));
        assertState(merchantId, state, at);
    }

    private void assertState(UUID id, MerchantStatus status, Instant updatedAt) {
        Merchant stored = merchants.findById(id).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(status);
        assertThat(stored.getUpdatedAt()).isEqualTo(updatedAt);
    }

    private void assertAudit(String id, UUID actor, UUID merchant, AuditEventType event, String before, String after) {
        assertThat(auditRows(id)).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("event_type", event.name()).containsEntry("outcome", "SUCCESS")
                    .containsEntry("actor_user_id", actor).containsEntry("merchant_id", merchant)
                    .containsEntry("target_id", merchant).containsEntry("target_type", "MERCHANT")
                    .containsEntry("correlation_id", id)
                    .containsEntry("details", "previousStatus=" + before + ", resultingStatus=" + after);
            assertThat(((OffsetDateTime) row.get("created_at")).toInstant()).isCloseTo(clock.instant(),
                    org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.MICROS));
        });
    }

    private void assertNoAudit(String id) {
        assertThat(auditRows(id)).isEmpty();
    }

    private List<Map<String, Object>> auditRows(String id) {
        return jdbc.queryForList("SELECT * FROM merchant_access.audit_events WHERE correlation_id = ?", id);
    }

    private int activeRefresh(UUID userId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM merchant_access.refresh_tokens WHERE user_id = ? AND revoked_at IS NULL
                """, Integer.class, userId);
    }

    private List<String> emailLinesFor(String recipient) throws Exception {
        try (var lines = Files.lines(emailLog)) {
            return lines.filter(line -> line.contains("TO=" + recipient + " |")).toList();
        }
    }

    private MerchantRegistrationResponse register(String merchantEmail, String adminEmail, String id) throws Exception {
        var response = postJson("/api/v1/merchants/register", id, Map.of("merchantName", "Test merchant",
                "merchantEmail", merchantEmail, "adminName", "Test admin", "adminEmail", adminEmail,
                "password", PASSWORD)).andExpect(status().isCreated()).andReturn().getResponse();
        return json.readValue(response.getContentAsByteArray(), MerchantRegistrationResponse.class);
    }

    private ResultActions login(String email) throws Exception {
        return postJson("/api/v1/auth/login", correlation(), Map.of("email", email, "password", PASSWORD));
    }

    private ResultActions refresh(TokenPair pair) throws Exception {
        return postJson("/api/v1/auth/refresh", correlation(), Map.of("refreshToken", pair.refreshToken()));
    }

    private ResultActions postJson(String path, String id, Map<String, String> body) throws Exception {
        return mvc.perform(post(path).header(HEADER_NAME, id).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }

    private static MockHttpServletRequestBuilder request(Object id, String action, String bearer, String correlation) {
        return post(ROUTE + action, id).header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer)
                .header(HEADER_NAME, correlation);
    }

    private ResultActions command(UUID id, String action, String bearer, String correlation) throws Exception {
        return mvc.perform(request(id, action, bearer, correlation));
    }

    private static ResultActions problem(ResultActions result, int statusCode, String code) throws Exception {
        return result.andExpect(status().is(statusCode))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(code));
    }

    private TokenPair tokenPair(ResultActions result) throws Exception {
        return json.readValue(result.andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray(),
                TokenPair.class);
    }

    private Merchant merchant(MerchantStatus status) {
        Merchant merchant = new Merchant("Test merchant", email("merchant"), START);
        switch (status) {
            case PENDING -> { }
            case ACTIVE -> merchant.approve(START);
            case REJECTED -> merchant.changeStatus(MerchantStatus.REJECTED, START);
            case SUSPENDED -> {
                merchant.approve(START);
                merchant.changeStatus(MerchantStatus.SUSPENDED, START);
            }
        }
        return merchants.save(merchant);
    }

    private User operator() {
        return account(null, RoleType.PLATFORM_ADMIN);
    }

    private User account(Merchant merchant, RoleType role) {
        return transactions.execute(transaction -> users.save(new User(merchant, roles.findByName(role).orElseThrow(),
                email("user"), passwordHash, "Test user", START)));
    }

    private List<String> currentGrants(RoleType role) {
        return transactions.execute(transaction -> roles.findByName(role).orElseThrow().getPermissions().stream()
                .map(Permission::getName).toList());
    }

    private String signedPlatform(UUID userId, List<String> grants) {
        return accessTokens.issue(userId, null, RoleType.PLATFORM_ADMIN, grants, START, START.plusSeconds(300));
    }

    private static String email(String prefix) {
        return prefix + "-" + UUID.randomUUID() + "@example.test";
    }

    private static String correlation() {
        return UUID.randomUUID().toString();
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean
        @Primary
        TestClock lifecycleClock() {
            return new TestClock();
        }
    }

    static class TestClock extends Clock {
        private final AtomicReference<Instant> now = new AtomicReference<>(START);

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return now.get(); }
    }
}
