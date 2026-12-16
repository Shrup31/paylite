package com.paylite.merchantaccess.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.core.FileAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.merchantaccess.dto.response.TokenPair;
import com.paylite.merchantaccess.dto.response.UserView;
import com.paylite.merchantaccess.entity.Merchant;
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
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.context.annotation.Import;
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
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.paylite.merchantaccess.enums.RoleType.*;
import static com.paylite.merchantaccess.filter.CorrelationIdFilter.HEADER_NAME;
import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:p4_users;MODE=PostgreSQL;"
        + "DEFAULT_NULL_ORDERING=HIGH;LOCK_TIMEOUT=15000;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(OpenApiContract.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
@ExtendWith(OutputCaptureExtension.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class UserManagementIntegrationTest {

    private static final String USERS = "/api/v1/users";
    private static final String TARGET = USERS + "/{id}";
    private static final String DISABLE = TARGET + "/disable";
    private static final String PASSWORD = " synthetic-" + UUID.randomUUID() + " ";
    private static final Instant FIXTURE_TIME = Instant.parse("2026-01-01T00:00:00Z");
    private static final List<String> MANAGE = List.of("USER_MANAGE");

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper json;
    @Autowired private Clock clock;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private EntityManager entities;
    @Autowired private TransactionTemplate transactions;
    @Autowired private MerchantRepository merchants;
    @Autowired private UserRepository users;
    @Autowired private RoleRepository roles;
    @Autowired private PasswordEncoder encoder;
    @Autowired private AccessTokens tokens;
    @Autowired private JwtDecoder decoder;
    @MockitoSpyBean private AuditService audit;

    private String hash;

    @BeforeAll
    void prepareSyntheticHash() {
        hash = encoder.encode(PASSWORD);
    }

    @Test
    void createsBothRolesWithNormalizedFieldsAndNoSessionOrEmail(CapturedOutput output) throws Exception {
        Team team = team();
        String email = email();
        String correlation = correlation();
        Instant lowerBound = clock.instant().truncatedTo(ChronoUnit.MICROS);
        var response = create(team, " " + email.toUpperCase(java.util.Locale.ROOT) + " ", MERCHANT_STAFF, correlation)
                .andExpect(status().isCreated()).andExpect(header().string(HEADER_NAME, correlation))
                .andReturn().getResponse();
        JsonNode payload = json.readTree(response.getContentAsByteArray());
        assertThat(payload.propertyStream().map(Map.Entry::getKey).toList()).containsExactlyInAnyOrder(
                "userId", "merchantId", "fullName", "email", "role", "enabled", "createdAt", "updatedAt");
        assertThat(payload.path("createdAt").asText()).endsWith("Z");
        assertThat(payload.path("updatedAt").asText()).endsWith("Z");
        UserView staff = json.treeToValue(payload, UserView.class);
        assertThat(staff.merchantId()).isEqualTo(team.merchant().getId());
        assertThat(staff.fullName()).isEqualTo("Team member");
        assertThat(staff.email()).isEqualTo(email);
        assertThat(staff.role()).isEqualTo(MERCHANT_STAFF);
        assertThat(staff.enabled()).isTrue();
        assertThat(staff.createdAt()).isBetween(lowerBound, clock.instant());
        assertThat(staff.updatedAt()).isEqualTo(staff.createdAt());
        String storedHash = stored(staff.userId()).getPasswordHash();
        assertThat(storedHash.startsWith("$2a$12$") && encoder.matches(PASSWORD, storedHash)).isTrue();
        assertThat(activeSessions(staff.userId())).isZero();
        assertAudit(correlation, team, staff.userId(), AuditEventType.USER_CREATED, null);

        UserView admin = userView(create(team, email(), MERCHANT_ADMIN, correlation()), 201);
        assertThat(admin.role()).isEqualTo(MERCHANT_ADMIN);
        assertThat(admin.merchantId()).isEqualTo(team.merchant().getId());
        TokenPair pair = pair(login(staff.email(), PASSWORD));
        assertThat(decoder.decode(pair.accessToken()).getClaimAsString("role")).isEqualTo("MERCHANT_STAFF");

        var logger = (Logger) LoggerFactory.getLogger("paylite.email");
        var appender = (FileAppender<?>) logger.getAppender("EMAIL_FILE");
        assertThat(appender.isStarted()).isTrue();
        Path emailLog = Path.of(appender.getFile()).toAbsolutePath().normalize();
        assertThat(emailLog.getParent().getParent())
                .isEqualTo(Path.of(System.getProperty("java.io.tmpdir"), "paylite-email-tests").toAbsolutePath().normalize());
        String emails = Files.readString(emailLog);
        assertThat(emails).doesNotContain(email, admin.email());
        String observed = emails + output.getAll() + response.getContentAsString() + audits(correlation);
        for (String secret : List.of(PASSWORD, storedHash, pair.accessToken(), pair.refreshToken(), team.bearer())) {
            assertFalse(observed.contains(secret), "A sensitive value appeared in a response, log or audit");
        }
    }

    @Test
    void rejectsEmailCollisionsAcrossTenantsOnCreateAndUpdate() throws Exception {
        Team first = team();
        Team second = team();
        User target = account(second.merchant(), MERCHANT_STAFF);
        String duplicate = " " + first.actor().getEmail().toUpperCase(java.util.Locale.ROOT) + " ";
        String createId = correlation();
        problem(create(second, duplicate, MERCHANT_STAFF, createId), 409, "USER_EMAIL_EXISTS");
        String updateId = correlation();
        problem(update(second.bearer(), target.getId(), Map.of("email", duplicate, "fullName", "Rejected"), updateId),
                409, "USER_EMAIL_EXISTS");
        assertThat(stored(target.getId()).getFullName()).isEqualTo(target.getFullName());
        assertThat(audits(createId)).isEmpty();
        assertThat(audits(updateId)).isEmpty();

        var same = userView(update(second.bearer(), target.getId(),
                Map.of("email", target.getEmail().toUpperCase(java.util.Locale.ROOT)), correlation()), 200);
        assertThat(same.email()).isEqualTo(target.getEmail());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "  ", "short", "😀😀😀😀😀😀😀😀😀😀😀😀😀😀"})
    void rejectsPasswordsBelowMinimum(String password) throws Exception {
        Team team = team();
        var body = createBody(email(), MERCHANT_STAFF);
        body.put("password", password);
        problem(perform(post(USERS), team.bearer(), body, correlation()), 400, "VALIDATION_ERROR");
    }

    @Test
    void acceptsPasswordByteAndCodePointBoundariesWithoutNormalizing() throws Exception {
        Team team = team();
        var body = createBody(email(), MERCHANT_STAFF);
        String exact = "😀".repeat(18);
        body.put("password", exact + " ");
        problem(perform(post(USERS), team.bearer(), body, correlation()), 400, "VALIDATION_ERROR");
        body.put("password", exact);
        UserView upper = userView(perform(post(USERS), team.bearer(), body, correlation()), 201);
        assertThat(encoder.matches(exact, stored(upper.userId()).getPasswordHash())).isTrue();
        body.put("email", email());
        body.put("password", " " + "é".repeat(13) + " ");
        body.put("fullName", "x".repeat(150));
        UserView lower = userView(perform(post(USERS), team.bearer(), body, correlation()), 201);
        pair(login(lower.email(), (String) body.get("password")));
        problem(login(lower.email(), ((String) body.get("password")).strip()), 401, "INVALID_CREDENTIALS");
    }

    @ParameterizedTest
    @ValueSource(strings = {"fullName", "email", "password", "role"})
    void requiresAllCreateFields(String field) throws Exception {
        Team team = team();
        var body = createBody(email(), MERCHANT_STAFF);
        body.remove(field);
        problem(perform(post(USERS), team.bearer(), body, correlation()), 400, "VALIDATION_ERROR");
    }

    @Test
    void validatesCreateShapeNameEmailAndRole() throws Exception {
        Team team = team();
        for (var invalid : List.of(Map.of("fullName", "x".repeat(151)), Map.of("fullName", "A\nB"),
                Map.of("email", "invalid"), Map.of("email", longEmail(255)), Map.of("fullName", 123),
                Map.of("role", "merchant_staff"), Map.of("role", "UNKNOWN"), Map.of("role", 0),
                Map.of("passwordHash", "unused"), Map.of("enabled", false), Map.of("merchantId", correlation()),
                Map.of("tenantId", correlation()), Map.of("actorId", correlation()))) {
            var body = createBody(email(), MERCHANT_STAFF);
            body.putAll(invalid);
            problem(perform(post(USERS), team.bearer(), body, correlation()), 400, "VALIDATION_ERROR");
        }
        var accepted = createBody(longEmail(254), MERCHANT_STAFF);
        userView(perform(post(USERS), team.bearer(), accepted, correlation()), 201);
        problem(create(team, email(), PLATFORM_ADMIN, correlation()), 403, "ROLE_ASSIGNMENT_FORBIDDEN");
        problem(mvc.perform(authorize(post(USERS), team.bearer(), correlation())
                .contentType(MediaType.APPLICATION_JSON).content("{")), 400, "VALIDATION_ERROR");
        String valid = json.writeValueAsString(createBody(email(), MERCHANT_STAFF));
        problem(mvc.perform(authorize(post(USERS), team.bearer(), correlation())
                .contentType(MediaType.APPLICATION_JSON).content(valid + " {}")), 400, "VALIDATION_ERROR");
        problem(perform(post(USERS).queryParam("actorId", correlation()), team.bearer(),
                createBody(email(), MERCHANT_STAFF), correlation()), 400, "VALIDATION_ERROR");
    }

    @Test
    void rollsBackCreateWhenMandatoryAuditFails() throws Exception {
        Team team = team();
        String email = email();
        String id = correlation();
        failAudit(AuditEventType.USER_CREATED, team);
        problem(create(team, email, MERCHANT_STAFF, id), 500, "INTERNAL_SERVER_ERROR")
                .andExpect(header().string(HEADER_NAME, id));
        assertThat(users.findByEmail(email)).isEmpty();
        assertThat(audits(id)).isEmpty();
    }

    @Test
    void listsOnlyTenantRowsAndMasksForeignAndMissingTargets() throws Exception {
        Team first = team();
        Team second = team();
        User staff = account(first.merchant(), MERCHANT_STAFF);
        String disabled = correlation();
        disable(first.bearer(), staff.getId(), disabled).andExpect(status().isNoContent());
        var page = payload(mvc.perform(authorize(get(USERS), first.bearer(), correlation()))
                .andExpect(status().isOk()));
        assertThat(page.propertyStream().map(Map.Entry::getKey).toList())
                .containsExactlyInAnyOrder("content", "page", "size", "totalElements", "totalPages", "first", "last");
        assertThat(page.path("totalElements").asLong()).isEqualTo(2L);
        assertPageFlags(page, true, true);
        assertThat(page.path("content").valueStream().map(row -> row.path("userId").asText()).toList())
                .containsExactlyInAnyOrder(first.actor().getId().toString(), staff.getId().toString());
        assertThat(page.path("content").valueStream().map(row -> row.path("enabled").asBoolean()).toList())
                .containsExactlyInAnyOrder(true, false);

        for (boolean disabling : List.of(false, true)) {
            String id = correlation();
            var foreign = disabling ? disable(first.bearer(), second.actor().getId(), id)
                    : update(first.bearer(), second.actor().getId(), Map.of("fullName", "Foreign"), id);
            var missing = disabling ? disable(first.bearer(), UUID.randomUUID(), id)
                    : update(first.bearer(), UUID.randomUUID(), Map.of("fullName", "Missing"), id);
            var foreignProblem = payload(problem(foreign, 404, "USER_NOT_FOUND")).deepCopy();
            var missingProblem = payload(problem(missing, 404, "USER_NOT_FOUND")).deepCopy();
            // RFC 7807 instance identifies the requested URL and legitimately differs.
            ((com.fasterxml.jackson.databind.node.ObjectNode) foreignProblem).remove("instance");
            ((com.fasterxml.jackson.databind.node.ObjectNode) missingProblem).remove("instance");
            assertThat(foreignProblem).isEqualTo(missingProblem);
            assertThat(audits(id)).isEmpty();
        }
        assertThat(stored(second.actor().getId()).isEnabled()).isTrue();
        assertThat(stored(second.actor().getId()).getFullName()).isEqualTo(second.actor().getFullName());
    }

    @Test
    void allRoutesRequireSignedEligibleMerchantAuthority() throws Exception {
        Team team = team();
        User staff = account(team.merchant(), MERCHANT_STAFF);
        User platform = account(null, PLATFORM_ADMIN);
        UUID merchantId = team.merchant().getId();
        assertRouteDenial(signed(staff.getId(), merchantId, MERCHANT_STAFF, MANAGE), 403, "ACCESS_DENIED");
        assertRouteDenial(signed(platform.getId(), null, PLATFORM_ADMIN, MANAGE), 403, "ACCESS_DENIED");
        assertRouteDenial(signed(team.actor().getId(), merchantId, MERCHANT_ADMIN, List.of()), 403, "ACCESS_DENIED");
        assertRouteDenial(null, 401, "INVALID_TOKEN");
        String token = team.bearer();
        int signature = token.lastIndexOf('.') + 1;
        String tampered = token.substring(0, signature) + (token.charAt(signature) == 'A' ? 'B' : 'A')
                + token.substring(signature + 1);
        assertRouteDenial(tampered, 401, "INVALID_TOKEN");
        var now = clock.instant();
        assertRouteDenial(tokens.issue(team.actor().getId(), merchantId, MERCHANT_ADMIN, MANAGE,
                now.minusSeconds(300), now.minusSeconds(60)), 401, "INVALID_TOKEN");
    }

    @ParameterizedTest
    @ValueSource(strings = {"disabled", "locked", "demoted", "missing", "wrong-tenant", "suspended", "pending", "rejected"})
    void currentEligibilityIsCheckedOnAllFourEndpoints(String state) throws Exception {
        Team team = team();
        UUID id = team.actor().getId();
        UUID merchantId = team.merchant().getId();
        String bearer = team.bearer();
        switch (state) {
            case "disabled" -> jdbc.update("UPDATE merchant_access.users SET enabled = false WHERE id = ?", id);
            case "locked" -> jdbc.update("UPDATE merchant_access.users SET locked_until = ? WHERE id = ?",
                    OffsetDateTime.ofInstant(clock.instant().plusSeconds(300), java.time.ZoneOffset.UTC), id);
            case "demoted" -> jdbc.update("""
                    UPDATE merchant_access.users SET role_id = (SELECT id FROM merchant_access.roles WHERE name = 'MERCHANT_STAFF')
                    WHERE id = ?
                    """, id);
            case "missing" -> bearer = signed(UUID.randomUUID(), merchantId, MERCHANT_ADMIN, MANAGE);
            case "wrong-tenant" -> bearer = signed(id, team().merchant().getId(), MERCHANT_ADMIN, MANAGE);
            default -> jdbc.update("UPDATE merchant_access.merchants SET status = ? WHERE id = ?",
                    state.toUpperCase(java.util.Locale.ROOT), merchantId);
        }
        assertRouteDenial(bearer, 403, "ACCESS_DENIED");
    }

    @Test
    void signedPermissionCannotOverrideRevokedPersistedGrant() throws Exception {
        Team team = team();
        UUID role = roles.findByName(MERCHANT_ADMIN).orElseThrow().getId();
        UUID permission = jdbc.queryForObject("SELECT id FROM merchant_access.permissions WHERE name = 'USER_MANAGE'",
                UUID.class);
        assertThat(jdbc.update("DELETE FROM merchant_access.role_permissions WHERE role_id = ? AND permission_id = ?",
                role, permission)).isOne();
        try {
            assertRouteDenial(team.bearer(), 403, "ACCESS_DENIED");
        } finally {
            jdbc.update("INSERT INTO merchant_access.role_permissions (role_id, permission_id) VALUES (?, ?)",
                    role, permission);
        }
    }

    @Test
    void appliesOnlyRequestedFieldsAndAllowsSelfProfileChanges() throws Exception {
        Team team = team();
        User target = account(team.merchant(), MERCHANT_STAFF);
        String id = correlation();
        UserView renamed = userView(update(team.bearer(), target.getId(), Map.of("fullName", " Updated "), id), 200);
        assertThat(renamed.fullName()).isEqualTo("Updated");
        assertThat(renamed.email()).isEqualTo(target.getEmail());
        assertThat(renamed.role()).isEqualTo(MERCHANT_STAFF);
        String email = email();
        UserView changedEmail = userView(update(team.bearer(), target.getId(),
                Map.of("email", " " + email.toUpperCase(java.util.Locale.ROOT) + " "), correlation()), 200);
        assertThat(changedEmail.fullName()).isEqualTo("Updated");
        assertThat(changedEmail.email()).isEqualTo(email);
        assertThat(changedEmail.createdAt()).isEqualTo(FIXTURE_TIME);
        assertThat(changedEmail.updatedAt()).isAfter(changedEmail.createdAt());

        String ownEmail = email();
        UserView self = userView(update(team.bearer(), team.actor().getId(),
                Map.of("fullName", "Self Profile", "email", ownEmail, "role", "MERCHANT_ADMIN"), correlation()), 200);
        assertThat(self.fullName()).isEqualTo("Self Profile");
        assertThat(self.email()).isEqualTo(ownEmail);
        assertThat(audits(id)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "null", "[]", "", "{\"fullName\":null}", "{\"email\":null}", "{\"role\":null}",
            "{\"fullName\":\"First\",\"fullName\":\"Second\"}", "{\"fullName\":\"Valid\"} {\"merchantId\":1}",
            "{\"fullName\":123}", "{\"email\":[]}", "{\"role\":false}", "{\"fullName\":\"   \"}",
            "{\"email\":\"\"}", "{\"email\":\"invalid\"}", "{\"role\":\"UNKNOWN\"}", "{\"password\":\"forbidden\"}",
            "{\"merchantId\":\"foreign\"}", "{\"tenantId\":\"foreign\"}", "{\"enabled\":true}",
            "{\"actorId\":\"other\"}", "{\"permissions\":[\"USER_MANAGE\"]}"})
    void rejectsInvalidPatchShape(String body) throws Exception {
        Team team = team();
        String id = correlation();
        problem(mvc.perform(authorize(patch(TARGET, team.actor().getId()), team.bearer(), id)
                .contentType(MediaType.APPLICATION_JSON).content(body)), 400, "VALIDATION_ERROR");
        assertThat(audits(id)).isEmpty();
    }

    @Test
    void patchDistinguishesOmissionsFromExplicitNullAndPreservesLookupPrecedence() throws Exception {
        Team team = team();
        User target = account(team.merchant(), MERCHANT_STAFF);
        var padded = " ".repeat(160) + "Revised name";
        var edited = userView(perform(patch(TARGET, target.getId().toString().toUpperCase(java.util.Locale.ROOT)),
                team.bearer(), Map.of("fullName", padded), correlation()), 200);
        assertThat(edited.fullName()).isEqualTo("Revised name");
        assertThat(edited.email()).isEqualTo(target.getEmail());
        assertThat(edited.role()).isEqualTo(MERCHANT_STAFF);
        for (String field : List.of("fullName", "email", "role")) {
            String jsonBody = json.createObjectNode().putNull(field).toString();
            problem(mvc.perform(authorize(patch(TARGET, target.getId()), team.bearer(), correlation())
                    .contentType(MediaType.APPLICATION_JSON).content(jsonBody)), 400, "VALIDATION_ERROR");
        }
        for (String role : List.of("PLATFORM_ADMIN", "UNKNOWN")) {
            problem(update(team.bearer(), UUID.randomUUID(), Map.of("role", role), correlation()), 404, "USER_NOT_FOUND");
        }
        for (int length : List.of(1, 73)) {
            var request = createBody(email(), PLATFORM_ADMIN);
            request.put("password", "x".repeat(length));
            problem(perform(post(USERS), team.bearer(), request, correlation()), 403, "ROLE_ASSIGNMENT_FORBIDDEN");
        }
        assertThat(stored(target.getId()).getFullName()).isEqualTo("Revised name");
    }

    @Test
    void rawPaginationAndBodylessDisableSurviveGeneratedBinding() throws Exception {
        Team team = team();
        for (String number : List.of("+1", " 1", "00000000001", "0x1")) {
            problem(mvc.perform(authorize(get(USERS).queryParam("page", number), team.bearer(), correlation())),
                    400, "VALIDATION_ERROR");
        }
        var target = account(team.merchant(), MERCHANT_STAFF);
        mvc.perform(authorize(post(DISABLE, target.getId()).accept(MediaType.APPLICATION_JSON),
                team.bearer(), correlation())).andExpect(status().isNoContent());
    }

    @Test
    void rejectsInvalidPathAndUnexpectedInputsAcrossTargetRoutes() throws Exception {
        Team team = team();
        User target = account(team.merchant(), MERCHANT_STAFF);
        for (String invalid : List.of("bad-id", "1-2-3-4-5")) {
            problem(perform(patch(TARGET, invalid), team.bearer(), Map.of("fullName", "Valid"), correlation()),
                    400, "VALIDATION_ERROR");
            problem(mvc.perform(authorize(post(DISABLE, invalid), team.bearer(), correlation())),
                    400, "VALIDATION_ERROR");
        }
        problem(perform(patch(TARGET, target.getId()).queryParam("tenantId", correlation()), team.bearer(),
                Map.of("fullName", "No"), correlation()), 400, "VALIDATION_ERROR");
        problem(perform(post(DISABLE, target.getId()), team.bearer(), Map.of(), correlation()), 400, "VALIDATION_ERROR");
        problem(mvc.perform(authorize(post(DISABLE, target.getId()).queryParam("actorId", correlation()),
                team.bearer(), correlation())), 400, "VALIDATION_ERROR");
        problem(mvc.perform(authorize(get(USERS).content(" "), team.bearer(), correlation())),
                400, "VALIDATION_ERROR");
        problem(update(team.bearer(), target.getId(), Map.of("fullName", "No", "role", "PLATFORM_ADMIN"),
                correlation()), 403, "ROLE_ASSIGNMENT_FORBIDDEN");
        assertThat(stored(target.getId()).getFullName()).isEqualTo(target.getFullName());
        assertThat(stored(target.getId()).isEnabled()).isTrue();
    }

    @Test
    void protectsSelfWithAndWithoutAnotherAdmin() throws Exception {
        Team team = team();
        for (int adminCount : List.of(1, 2)) {
            if (adminCount == 2) {
                account(team.merchant(), MERCHANT_ADMIN);
            }
            String disableId = correlation();
            String demoteId = correlation();
            problem(disable(team.bearer(), team.actor().getId(), disableId), 409, "SELF_ADMIN_CHANGE");
            problem(update(team.bearer(), team.actor().getId(), Map.of("role", "MERCHANT_STAFF"), demoteId),
                    409, "SELF_ADMIN_CHANGE");
            assertThat(users.countEnabledAdmins(team.merchant().getId())).isEqualTo(adminCount);
            assertThat(audits(disableId)).isEmpty();
            assertThat(audits(demoteId)).isEmpty();
        }
    }

    @Test
    void roleChangeRevokesOldSessionsAndUnchangedRoleAndProfileKeepThem() throws Exception {
        Team team = team();
        User target = account(team.merchant(), MERCHANT_STAFF);
        TokenPair old = pair(login(target.getEmail(), PASSWORD));
        TokenPair successor = pair(refresh(old));
        TokenPair second = pair(login(target.getEmail(), PASSWORD));
        String change = correlation();
        var updated = userView(update(team.bearer(), target.getId(), Map.of("role", "MERCHANT_ADMIN"), change), 200);
        assertThat(updated.role()).isEqualTo(MERCHANT_ADMIN);
        assertThat(updated.email()).isEqualTo(target.getEmail());
        assertAudit(change, team, target.getId(), AuditEventType.ROLE_CHANGED,
                "previousRole=MERCHANT_STAFF, resultingRole=MERCHANT_ADMIN");
        assertThat(activeSessions(target.getId())).isZero();
        for (var session : List.of(old, successor, second)) {
            problem(refresh(session), 401, "INVALID_REFRESH_TOKEN");
        }

        TokenPair fresh = pair(login(target.getEmail(), PASSWORD));
        var issued = decoder.decode(fresh.accessToken());
        assertThat(issued.getClaimAsString("role")).isEqualTo("MERCHANT_ADMIN");
        assertThat(issued.getClaimAsStringList("permissions")).contains("USER_MANAGE");
        mvc.perform(authorize(get(USERS), fresh.accessToken(), correlation())).andExpect(status().isOk());
        String unchanged = correlation();
        userView(update(team.bearer(), target.getId(), Map.of("role", "MERCHANT_ADMIN"), unchanged), 200);
        String profile = correlation();
        userView(update(team.bearer(), target.getId(), Map.of("fullName", "Profile with active session"), profile), 200);
        assertThat(activeSessions(target.getId())).isOne();
        assertThat(audits(unchanged)).isEmpty();
        assertThat(audits(profile)).isEmpty();
        pair(refresh(fresh));
    }

    @Test
    void disableRevokesAllTargetSessionsAndIsIdempotent() throws Exception {
        Team team = team();
        User staff = account(team.merchant(), MERCHANT_STAFF);
        User sameTenant = account(team.merchant(), MERCHANT_STAFF);
        User otherTenant = team().actor();
        TokenPair original = pair(login(staff.getEmail(), PASSWORD));
        TokenPair successor = pair(refresh(original));
        TokenPair another = pair(login(staff.getEmail(), PASSWORD));
        TokenPair unaffected = pair(login(sameTenant.getEmail(), PASSWORD));
        TokenPair foreign = pair(login(otherTenant.getEmail(), PASSWORD));
        String id = correlation();
        disable(team.bearer(), staff.getId(), id).andExpect(status().isNoContent()).andExpect(content().string(""));
        assertAudit(id, team, staff.getId(), AuditEventType.USER_DISABLED, "previousEnabled=true, resultingEnabled=false");
        User disabled = stored(staff.getId());
        assertThat(disabled.isEnabled()).isFalse();
        assertThat(activeSessions(staff.getId())).isZero();
        problem(login(staff.getEmail(), PASSWORD), 401, "INVALID_CREDENTIALS");
        for (var session : List.of(original, successor, another)) {
            problem(refresh(session), 401, "INVALID_REFRESH_TOKEN");
        }
        pair(refresh(unaffected));
        pair(refresh(foreign));

        String repeat = correlation();
        disable(team.bearer(), staff.getId(), repeat).andExpect(status().isNoContent()).andExpect(content().string(""));
        assertThat(audits(repeat)).isEmpty();
        assertThat(stored(staff.getId()).getUpdatedAt()).isEqualTo(disabled.getUpdatedAt());
        assertThat(userView(update(team.bearer(), staff.getId(),
                Map.of("fullName", "Disabled profile", "role", "MERCHANT_ADMIN"), correlation()), 200).enabled())
                .isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rollsBackUserAndRevocationWhenAuditFails(boolean disabling) throws Exception {
        Team team = team();
        User target = account(team.merchant(), MERCHANT_STAFF);
        TokenPair original = pair(login(target.getEmail(), PASSWORD));
        TokenPair successor = pair(refresh(original));
        Instant updatedAt = stored(target.getId()).getUpdatedAt();
        failAudit(disabling ? AuditEventType.USER_DISABLED : AuditEventType.ROLE_CHANGED, team);
        String id = correlation();
        ResultActions result = disabling ? disable(team.bearer(), target.getId(), id)
                : update(team.bearer(), target.getId(),
                        Map.of("role", "MERCHANT_ADMIN", "fullName", "Rolled back", "email", email()), id);
        problem(result, 500, "INTERNAL_SERVER_ERROR");
        assertThat(stored(target.getId()).isEnabled()).isTrue();
        assertThat(stored(target.getId()).getFullName()).isEqualTo(target.getFullName());
        assertThat(stored(target.getId()).getEmail()).isEqualTo(target.getEmail());
        assertThat(stored(target.getId()).getUpdatedAt()).isEqualTo(updatedAt);
        assertThat(role(target.getId())).isEqualTo(MERCHANT_STAFF.name());
        assertThat(audits(id)).isEmpty();
        assertThat(activeSessions(target.getId())).isOne();
        pair(refresh(successor));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void competingAdministratorMutationsLeaveOneAdmin(boolean disabling) throws Exception {
        Team first = team();
        User other = account(first.merchant(), MERCHANT_ADMIN);
        String otherBearer = signed(other.getId(), first.merchant().getId(), MERCHANT_ADMIN, MANAGE);
        String winner = correlation();
        String loser = correlation();
        race(first.merchant().getId(),
                () -> {
                    if (disabling) {
                        disable(first.bearer(), other.getId(), winner).andExpect(status().isNoContent());
                    } else {
                        update(first.bearer(), other.getId(), Map.of("role", "MERCHANT_STAFF"), winner)
                                .andExpect(status().isOk());
                    }
                },
                () -> problem(disabling ? disable(otherBearer, first.actor().getId(), loser)
                        : update(otherBearer, first.actor().getId(), Map.of("role", "MERCHANT_STAFF"), loser),
                        403, "ACCESS_DENIED"));
        assertThat(users.countEnabledAdmins(first.merchant().getId())).isOne();
        assertThat(stored(first.actor().getId()).isEnabled()).isTrue();
        assertThat(audits(winner)).hasSize(1);
        assertThat(audits(loser)).isEmpty();
        assertThat(decoder.decode(otherBearer).getClaimAsString("role")).isEqualTo("MERCHANT_ADMIN");
        assertRouteDenial(otherBearer, 403, "ACCESS_DENIED");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentRefreshSuccessorCannotSurviveDisableOrRoleChange(boolean disabling) throws Exception {
        Team team = team();
        User target = account(team.merchant(), MERCHANT_STAFF);
        TokenPair existing = pair(login(target.getEmail(), PASSWORD));
        var successor = new CompletableFuture<TokenPair>();
        race(team.merchant().getId(), () -> successor.complete(pair(refresh(existing))), () -> {
            if (disabling) {
                disable(team.bearer(), target.getId(), correlation()).andExpect(status().isNoContent());
            } else {
                update(team.bearer(), target.getId(), Map.of("role", "MERCHANT_ADMIN"), correlation())
                        .andExpect(status().isOk());
            }
        });
        assertThat(activeSessions(target.getId())).isZero();
        problem(refresh(successor.get()), 401, "INVALID_REFRESH_TOKEN");
        problem(refresh(existing), 401, "INVALID_REFRESH_TOKEN");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void refreshWaitingBehindUserMutationCannotIssueSuccessor(boolean disabling) throws Exception {
        Team team = team();
        User target = account(team.merchant(), MERCHANT_STAFF);
        TokenPair original = pair(login(target.getEmail(), PASSWORD));
        race(team.merchant().getId(), () -> {
            if (disabling) {
                disable(team.bearer(), target.getId(), correlation()).andExpect(status().isNoContent());
            } else {
                update(team.bearer(), target.getId(), Map.of("role", "MERCHANT_ADMIN"), correlation())
                        .andExpect(status().isOk());
            }
        }, () -> problem(refresh(original), 401, "INVALID_REFRESH_TOKEN"));
        assertThat(activeSessions(target.getId())).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void suspendAndProfileUpdateSerialize(boolean suspensionFirst) throws Exception {
        Team team = team();
        User platform = account(null, PLATFORM_ADMIN);
        String bearer = signed(platform.getId(), null, PLATFORM_ADMIN, List.of("MERCHANT_SUSPEND"));
        var target = account(team.merchant(), MERCHANT_STAFF);
        String correlation = correlation();
        CheckedAction suspend = () -> mvc.perform(authorize(
                post("/api/v1/platform/merchants/{id}/suspend", team.merchant().getId()), bearer, correlation()))
                .andExpect(status().isOk());
        CheckedAction edit = () -> {
            ResultActions response = update(team.bearer(), target.getId(), Map.of("fullName", "Concurrent profile"),
                    correlation);
            if (suspensionFirst) {
                problem(response, 403, "ACCESS_DENIED");
            } else {
                response.andExpect(status().isOk());
            }
        };
        race(team.merchant().getId(), suspensionFirst ? suspend : edit, suspensionFirst ? edit : suspend);
        assertThat(merchants.findById(team.merchant().getId()).orElseThrow().getStatus())
                .isEqualTo(MerchantStatus.SUSPENDED);
        assertThat(stored(target.getId()).getFullName())
                .isEqualTo(suspensionFirst ? target.getFullName() : "Concurrent profile");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentEmailCollisionIsHandledByTheDatabase(boolean losingUpdate) throws Exception {
        Team first = team();
        Team second = team();
        User target = account(second.merchant(), MERCHANT_STAFF);
        String email = email();
        String winner = correlation();
        String loser = correlation();
        String collided = email.toUpperCase(java.util.Locale.ROOT);
        var created = new CompletableFuture<UserView>();
        race(first.merchant().getId(),
                () -> created.complete(userView(create(first, email, MERCHANT_STAFF, winner), 201)),
                () -> problem(losingUpdate ? update(second.bearer(), target.getId(),
                                Map.of("email", collided, "role", "MERCHANT_ADMIN"), loser)
                                : create(second, collided, MERCHANT_STAFF, loser),
                        409, "USER_EMAIL_EXISTS"),
                losingUpdate ? "UPDATE MERCHANT_ACCESS.USERS%" : "INSERT INTO MERCHANT_ACCESS.USERS%");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM merchant_access.users WHERE email = ?",
                Integer.class, email)).isOne();
        assertThat(stored(target.getId()).getEmail()).isEqualTo(target.getEmail());
        assertThat(role(target.getId())).isEqualTo(MERCHANT_STAFF.name());
        assertAudit(winner, first, created.get().userId(), AuditEventType.USER_CREATED, null);
        assertThat(audits(loser)).isEmpty();
    }

    @Test
    void concurrentProfileUpdatesApplyToLatestCommittedEntity() throws Exception {
        Team team = team();
        User target = account(team.merchant(), MERCHANT_STAFF);
        String email = email();
        race(team.merchant().getId(),
                () -> update(team.bearer(), target.getId(), Map.of("fullName", "First updated field"), correlation())
                        .andExpect(status().isOk()),
                () -> update(team.bearer(), target.getId(), Map.of("email", email), correlation())
                        .andExpect(status().isOk()).andExpect(jsonPath("$.fullName").value("First updated field")));
        assertThat(stored(target.getId()).getFullName()).isEqualTo("First updated field");
        assertThat(stored(target.getId()).getEmail()).isEqualTo(email);
    }

    @Test
    void pagesAreStableWithTenantCountsAndDeterministicUuidTieBreaker() throws Exception {
        Team team = team();
        User second = account(team.merchant(), MERCHANT_STAFF);
        User third = account(team.merchant(), MERCHANT_STAFF);
        team();
        var ids = List.of(team.actor().getId(), second.getId(), third.getId()).stream().map(UUID::toString).sorted().toList();

        var defaults = page(team, Map.of());
        assertThat(defaults.path("page").asInt()).isZero();
        assertThat(defaults.path("size").asInt()).isEqualTo(20);
        assertThat(defaults.path("totalElements").asInt()).isEqualTo(3);
        assertThat(defaults.path("totalPages").asInt()).isOne();
        assertPageFlags(defaults, true, true);
        assertThat(ids(defaults)).containsExactlyElementsOf(ids);

        var first = page(team, Map.of("page", "0", "size", "2", "sort", "fullName,desc"));
        var next = page(team, Map.of("size", "2", "page", "1", "sort", "fullName,desc"));
        assertPageFlags(first, true, false);
        assertPageFlags(next, false, true);
        var middle = page(team, Map.of("page", "1", "size", "1", "sort", "fullName,desc"));
        assertPageFlags(middle, false, false);
        assertThat(ids(middle)).containsExactly(ids.get(1));
        assertThat(middle.required("totalPages").intValue()).isEqualTo(3);
        assertThat(first.path("totalPages").asInt()).isEqualTo(2);
        assertThat(ids(first)).containsExactlyElementsOf(ids.subList(0, 2));
        assertThat(ids(next)).containsExactly(ids.getLast());
        assertThat(ids(page(team, Map.of("size", "1", "sort", "id,desc")))).containsExactly(ids.getLast());
        assertThat(ids(page(team, Map.of("size", "100", "sort", "id,asc")))).containsExactlyElementsOf(ids);

        var emailAsc = ids(page(team, Map.of("sort", "email,asc")));
        assertThat(ids(page(team, Map.of("sort", "email,desc")))).containsExactlyElementsOf(emailAsc.reversed());
        var empty = page(team, Map.of("page", "5", "size", "2"));
        assertThat(ids(empty)).isEmpty();
        assertThat(empty.path("totalElements").asInt()).isEqualTo(3);
        assertThat(empty.path("totalPages").asInt()).isEqualTo(2);
        assertPageFlags(empty, false, true);
        var huge = page(team, Map.of("page", "2147483647", "size", "100"));
        assertThat(ids(huge)).isEmpty();
        assertThat(huge.path("totalElements").asInt()).isEqualTo(3);
        assertThat(huge.required("page").intValue()).isEqualTo(Integer.MAX_VALUE);
        assertThat(huge.required("totalPages").intValue()).isOne();
        assertPageFlags(huge, false, true);
    }

    private static void assertPageFlags(JsonNode page, boolean first, boolean last) {
        assertThat(page.required("first").isBoolean()).isTrue();
        assertThat(page.required("last").isBoolean()).isTrue();
        assertThat(page.get("first").booleanValue()).isEqualTo(first);
        assertThat(page.get("last").booleanValue()).isEqualTo(last);
    }

    @Test
    void securityProblemsEchoOnlyTheEffectiveCorrelationId() throws Exception {
        String staff = signed(UUID.randomUUID(), UUID.randomUUID(), MERCHANT_STAFF, List.of("PAYMENT_READ"));
        String safe = "a".repeat(60) + "._-0";
        for (int status : List.of(401, 403)) {
            for (String input : List.of(safe, "", "unsafe id", "x".repeat(65))) {
                var request = get(USERS);
                if (status == 403) {
                    request.header("Authorization", "Bearer " + staff);
                }
                if (!input.isEmpty()) {
                    request.header(HEADER_NAME, input);
                }
                var response = problem(mvc.perform(request), status, status == 401 ? "INVALID_TOKEN" : "ACCESS_DENIED")
                        .andReturn().getResponse();
                String effective = response.getHeader(HEADER_NAME);
                assertThat(effective).isEqualTo(input.equals(safe) ? safe : UUID.fromString(effective).toString());
                assertThat(json.readTree(response.getContentAsByteArray()).required("correlationId").asText())
                        .isEqualTo(effective);
            }
        }
    }

    @Test
    void rejectsInvalidAndUnexpectedPaginationParameters() throws Exception {
        Team team = team();
        for (var pair : List.of(Map.entry("page", "-1"), Map.entry("page", "2147483648"),
                Map.entry("page", "999999999999999999999999"), Map.entry("page", "1.1"), Map.entry("page", ""),
                Map.entry("size", "0"), Map.entry("size", "101"), Map.entry("size", "99999999999"),
                Map.entry("sort", "enabled,asc"), Map.entry("sort", "email"), Map.entry("sort", "email,"),
                Map.entry("sort", "email,asc,id,desc"), Map.entry("sort", "id,up"), Map.entry("sort", ""),
                Map.entry("merchantId", correlation()), Map.entry("tenantId", correlation()),
                Map.entry("actorId", correlation()), Map.entry("enabled", "true"))) {
            problem(mvc.perform(authorize(get(USERS).queryParam(pair.getKey(), pair.getValue()), team.bearer(),
                    correlation())), 400, "VALIDATION_ERROR");
        }
        problem(mvc.perform(authorize(get(USERS).queryParam("size", "1", "2"), team.bearer(), correlation())),
                400, "VALIDATION_ERROR");
    }

    @Test
    void generatedOpenApiDocumentsBearerResponsesAndPagination() throws Exception {
        var docs = payload(mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()));
        var paths = docs.path("paths");
        var list = paths.path(USERS).path("get");
        var create = paths.path(USERS).path("post");
        var update = paths.path(USERS + "/{userId}").path("patch");
        var disable = paths.path(USERS + "/{userId}/disable").path("post");
        for (JsonNode operation : List.of(list, create, update, disable)) {
            assertThat(operation.path("security").get(0).has("bearerAuth")).isTrue();
            assertThat(operation.path("responses").propertyStream().map(Map.Entry::getKey).toList())
                    .contains("400", "401", "403", "500");
        }
        assertThat(list.at("/responses/200/content/application~1json/schema/$ref").asText()).endsWith("/UserPage");
        assertThat(list.path("parameters").valueStream().map(parameter ->
                OpenApiContract.resolve(docs, parameter).path("name").asText()).toList())
                .containsExactlyInAnyOrder("X-Correlation-Id", "page", "size", "sort");
        assertThat(create.at("/responses/201/content/application~1json/schema/$ref").asText()).endsWith("/UserView");
        assertThat(update.at("/responses/200/content/application~1json/schema/$ref").asText()).endsWith("/UserView");
        assertThat(OpenApiContract.resolve(docs, update.at("/responses/403")).path("description").asText()).contains("ROLE_ASSIGNMENT_FORBIDDEN");
        assertThat(update.path("responses").has("404")).isTrue();
        assertThat(update.path("responses").has("409")).isTrue();
        assertThat(disable.path("responses").has("404")).isTrue();
        assertThat(disable.path("responses").has("409")).isTrue();
        assertThat(disable.at("/responses/204/content").isMissingNode()).isTrue();
    }

    private JsonNode page(Team team, Map<String, String> parameters) throws Exception {
        var request = authorize(get(USERS), team.bearer(), correlation());
        parameters.forEach(request::queryParam);
        return payload(mvc.perform(request).andExpect(status().isOk()));
    }

    private static List<String> ids(JsonNode page) {
        return page.path("content").valueStream().map(user -> user.path("userId").asText()).toList();
    }

    private void assertRouteDenial(String bearer, int code, String error) throws Exception {
        UUID target = UUID.randomUUID();
        problem(mvc.perform(authorize(get(USERS), bearer, correlation())), code, error);
        problem(perform(post(USERS), bearer, createBody(email(), MERCHANT_STAFF), correlation()), code, error);
        problem(update(bearer, target, Map.of("fullName", "Denied"), correlation()), code, error);
        problem(disable(bearer, target, correlation()), code, error);
    }

    private void failAudit(AuditEventType event, Team team) {
        doAnswer(invocation -> {
            invocation.callRealMethod();
            entities.flush();
            throw new DataIntegrityViolationException("Synthetic audit failure after flush");
        }).when(audit).record(
                eq(event), eq(AuditOutcome.SUCCESS), eq(team.actor().getId()), eq(team.merchant().getId()),
                eq("USER"), any(UUID.class), nullable(String.class));
    }

    private void assertAudit(String id, Team team, UUID target, AuditEventType event, String details) {
        assertThat(audits(id)).singleElement().satisfies(row -> {
            assertThat(row).containsEntry("event_type", event.name()).containsEntry("outcome", "SUCCESS")
                    .containsEntry("actor_user_id", team.actor().getId()).containsEntry("merchant_id", team.merchant().getId())
                    .containsEntry("target_id", target).containsEntry("target_type", "USER")
                    .containsEntry("details", details).containsEntry("correlation_id", id);
            assertThat(((OffsetDateTime) row.get("created_at")).toInstant())
                    .isCloseTo(clock.instant(), within(10, ChronoUnit.SECONDS));
        });
    }

    private List<Map<String, Object>> audits(String id) {
        return jdbc.queryForList("SELECT * FROM merchant_access.audit_events WHERE correlation_id = ?", id);
    }

    private int activeSessions(UUID id) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM merchant_access.refresh_tokens WHERE user_id = ? AND revoked_at IS NULL
                """, Integer.class, id);
    }

    private User stored(UUID id) {
        return users.findById(id).orElseThrow();
    }

    private String role(UUID id) {
        return jdbc.queryForObject("""
                SELECT r.name FROM merchant_access.users u JOIN merchant_access.roles r ON u.role_id = r.id WHERE u.id = ?
                """, String.class, id);
    }

    private static Map<String, Object> createBody(String email, RoleType role) {
        return new HashMap<>(Map.of("fullName", " Team member ", "email", email, "password", PASSWORD, "role", role.name()));
    }

    private ResultActions create(Team team, String email, RoleType role, String id) throws Exception {
        return perform(post(USERS), team.bearer(), createBody(email, role), id);
    }

    private ResultActions update(String bearer, UUID target, Map<String, ?> body, String id) throws Exception {
        return perform(patch(TARGET, target), bearer, body, id);
    }

    private ResultActions disable(String bearer, UUID target, String id) throws Exception {
        return mvc.perform(authorize(post(DISABLE, target), bearer, id));
    }

    private ResultActions login(String email, String password) throws Exception {
        return perform(post("/api/v1/auth/login"), null, Map.of("email", email, "password", password), correlation());
    }

    private ResultActions refresh(TokenPair session) throws Exception {
        return perform(post("/api/v1/auth/refresh"), null, Map.of("refreshToken", session.refreshToken()), correlation());
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String bearer, Map<String, ?> body, String id)
            throws Exception {
        return mvc.perform(authorize(request, bearer, id).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsBytes(body)));
    }

    private static MockHttpServletRequestBuilder authorize(MockHttpServletRequestBuilder request, String bearer, String id) {
        if (bearer != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
        }
        return request.header(HEADER_NAME, id);
    }

    private static ResultActions problem(ResultActions result, int code, String error) throws Exception {
        return result.andExpect(status().is(code)).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value(error));
    }

    private JsonNode payload(ResultActions actions) throws Exception {
        return json.readTree(actions.andReturn().getResponse().getContentAsByteArray());
    }

    private UserView userView(ResultActions actions, int statusCode) throws Exception {
        return json.treeToValue(payload(actions.andExpect(status().is(statusCode))), UserView.class);
    }

    private TokenPair pair(ResultActions actions) throws Exception {
        return json.treeToValue(payload(actions.andExpect(status().isOk())), TokenPair.class);
    }

    private Team team() {
        Merchant merchant = new Merchant("Synthetic merchant", email(), FIXTURE_TIME);
        merchant.approve(FIXTURE_TIME);
        merchants.save(merchant);
        User actor = account(merchant, MERCHANT_ADMIN);
        return new Team(merchant, actor, signed(actor.getId(), merchant.getId(), MERCHANT_ADMIN, MANAGE));
    }

    private User account(Merchant merchant, RoleType role) {
        return transactions.execute(tx -> users.save(new User(merchant, roles.findByName(role).orElseThrow(),
                email(), hash, "Same fixture name", FIXTURE_TIME)));
    }

    private String signed(UUID user, UUID merchant, RoleType role, List<String> grants) {
        Instant now = clock.instant();
        return tokens.issue(user, merchant, role, grants, now, now.plusSeconds(300));
    }

    private static String email() {
        return correlation() + "@example.test";
    }

    private static String longEmail(int length) {
        return "local@" + "a".repeat(63) + "." + "b".repeat(63) + "." + "c".repeat(63) + "."
                + "d".repeat(length - 203) + ".test";
    }

    private static String correlation() {
        return UUID.randomUUID().toString();
    }

    // Observe a real database wait before committing the winning transaction.
    private void race(UUID merchantId, CheckedAction first, CheckedAction second) throws Exception {
        race(merchantId, first, second, null);
    }

    private void race(UUID merchantId, CheckedAction first, CheckedAction second, String competingWrite) throws Exception {
        var owner = new CompletableFuture<Long>();
        var release = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var winner = pool.submit(() -> transactions.executeWithoutResult(transaction -> {
                try {
                    merchants.findByIdForUpdate(merchantId).orElseThrow();
                    first.run();
                    owner.complete(jdbc.queryForObject("SELECT SESSION_ID()", Long.class));
                    assertThat(release.await(12, TimeUnit.SECONDS)).isTrue();
                } catch (Exception | AssertionError failure) {
                    owner.completeExceptionally(failure);
                    throw new AssertionError(failure);
                }
            }));
            try {
                long blockingSession = owner.get(10, TimeUnit.SECONDS);
                var contender = pool.submit(() -> {
                    second.run();
                    return null;
                });
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
                // H2 reports row-lock blockers by session ID. Its unique index can instead wait inside the write.
                while (jdbc.queryForObject("""
                        SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS
                        WHERE SESSION_ID NOT IN (SESSION_ID(), ?)
                          AND (BLOCKER_ID = ? OR UPPER(EXECUTING_STATEMENT) LIKE ?)
                        """, Integer.class, blockingSession, blockingSession, competingWrite) == 0) {
                    if (contender.isDone()) {
                        contender.get();
                        throw new AssertionError("Competing request did not wait on the winning transaction");
                    }
                    assertThat(System.nanoTime() - deadline).as("time remaining to observe database blocking")
                            .isNegative();
                }
                release.countDown();
                winner.get(10, TimeUnit.SECONDS);
                contender.get(10, TimeUnit.SECONDS);
            } finally {
                release.countDown();
            }
        }
    }

    @FunctionalInterface
    private interface CheckedAction {
        void run() throws Exception;
    }

    private record Team(Merchant merchant, User actor, String bearer) {
    }
}
