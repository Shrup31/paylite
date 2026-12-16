package com.paylite.merchantaccess.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.core.FileAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.paylite.merchantaccess.filter.CorrelationIdFilter;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import com.paylite.merchantaccess.support.TestJwtKeys;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static com.paylite.merchantaccess.filter.CorrelationIdFilter.HEADER_NAME;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:registration_foundation_test;"
        + "MODE=PostgreSQL;DEFAULT_NULL_ORDERING=HIGH;INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Import(OpenApiContract.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
@ExtendWith(OutputCaptureExtension.class)
class RegistrationFoundationIntegrationTest {
    private static final String REGISTER_URL = "/api/v1/merchants/register";
    private static final String PASSWORD = "synthetic-" + UUID.randomUUID();
    private static final String WELCOME_SUBJECT = "SUBJECT=Welcome to PayLite";

    @Autowired private MockMvc mvc;
    @Autowired private ObjectMapper mapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transactions;
    @Autowired private EntityManager entityManager;
    @MockitoSpyBean private PasswordEncoder passwordEncoder;

    private Path emailLog;

    @BeforeEach
    void verifyActiveEmailDestination() {
        Logger logger = (Logger) LoggerFactory.getLogger("paylite.email");
        assertThat(logger.getAppender("EMAIL_FILE")).isInstanceOf(FileAppender.class);
        FileAppender<?> appender = (FileAppender<?>) logger.getAppender("EMAIL_FILE");
        assertThat(appender.isStarted()).isTrue();
        emailLog = Path.of(appender.getFile()).toAbsolutePath().normalize();
        Path isolatedRoot = Path.of(System.getProperty("java.io.tmpdir"), "paylite-email-tests")
                .toAbsolutePath().normalize();
        assertThat(emailLog.getParent().getParent()).isEqualTo(isolatedRoot);
        assertThat(UUID.fromString(emailLog.getParent().getFileName().toString())).isNotNull();
        assertThat(emailLog.getFileName().toString()).isEqualTo("emails.log");
        assertThat(emailLog).isRegularFile();
    }

    @Test
    void generatedOpenApiDescribesRegistrationAndPublicRoutes() throws Exception {
        var response = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse();
        var docs = mapper.readTree(response.getContentAsByteArray());
        var paths = docs.path("paths");
        var register = paths.path(REGISTER_URL).path("post");
        assertThat(docs.path("security").isEmpty()).isTrue();
        assertThat(register.path("security").isEmpty()).isTrue();
        var responses = register.path("responses");
        assertThat(responses.has("200")).isFalse();
        assertThat(responses.at("/201/content/application~1json/schema/$ref").asText())
                .endsWith("/MerchantRegistrationResponse");
        assertThat(OpenApiContract.resolve(docs, responses.path("400")).path("description").asText()).contains("VALIDATION_ERROR");
        assertThat(OpenApiContract.resolve(docs, responses.path("409")).path("description").asText()).contains("MERCHANT_EMAIL_EXISTS", "USER_EMAIL_EXISTS");
        for (String code : List.of("400", "401", "409", "415", "500")) {
            assertThat(OpenApiContract.resolve(docs, responses.path(code)).at("/content/application~1problem+json/schema/$ref").asText())
                    .as(code).isEqualTo("#/components/schemas/ApiProblem");
        }
        var problem = docs.at("/components/schemas/ApiProblem");
        assertThat(problem.path("required").valueStream().map(node -> node.asText()).toList())
                .containsExactlyInAnyOrder("type", "title", "status", "detail", "instance", "code", "correlationId");
        assertThat(problem.at("/properties/fieldErrors/additionalProperties/type").asText()).isEqualTo("string");
        var health = paths.path("/api/health").path("get");
        assertThat(health.path("security").isEmpty()).isTrue();
        assertThat(OpenApiContract.resolve(docs, health.at("/responses/200/content/application~1json/schema"))
                .path("type").asText()).isEqualTo("object");
        for (String action : List.of("login", "refresh", "logout")) {
            var operation = paths.path("/api/v1/auth/" + action).path("post");
            assertThat(operation.path("security").isEmpty()).isTrue();
            var auth = operation.path("responses");
            assertThat(OpenApiContract.resolve(docs, auth.path("400")).path("description").asText()).contains("VALIDATION_ERROR");
            assertThat(OpenApiContract.resolve(docs, auth.path("415")).path("description").asText()).contains("HTTP_415");
            assertThat(OpenApiContract.resolve(docs, auth.path("500")).path("description").asText()).contains("INTERNAL_SERVER_ERROR");
        }
        assertThat(OpenApiContract.resolve(docs, paths.path("/api/v1/auth/login").at("/post/responses/401")).path("description").asText())
                .contains("INVALID_CREDENTIALS");
        assertThat(OpenApiContract.resolve(docs, paths.path("/api/v1/auth/refresh").at("/post/responses/401")).path("description").asText())
                .contains("INVALID_REFRESH_TOKEN");
        assertThat(paths.path("/api/v1/auth/logout").at("/post/responses/204/content").isMissingNode()).isTrue();
    }

    @Test
    void publicRoutesReturnDocumentedBearerAndMediaTypeProblems() throws Exception {
        for (var request : List.of(get("/api/health"), post(REGISTER_URL))) {
            mvc.perform(request.header("Authorization", "Bearer invalid"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        }
        for (String path : List.of(REGISTER_URL, "/api/v1/auth/login", "/api/v1/auth/refresh", "/api/v1/auth/logout")) {
            mvc.perform(post(path).contentType(MediaType.TEXT_PLAIN).content("unsupported"))
                    .andExpect(status().isUnsupportedMediaType())
                    .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                    .andExpect(jsonPath("$.code").value("HTTP_415"));
        }
    }

    @Test
    void committedRegistrationWritesOneCorrelatedWelcomeWithoutSecrets(CapturedOutput output) throws Exception {
        int linesBefore = Files.readAllLines(emailLog).size();
        String merchant = email("merchant");
        String admin = email("admin");
        String correlation = "P1.welcome_1-" + UUID.randomUUID();
        ObjectNode body = body(merchant.toUpperCase(Locale.ROOT), admin.toUpperCase(Locale.ROOT));
        body.put("merchantName", "  Synthetic Merchant  ");
        body.put("merchantEmail", " " + body.get("merchantEmail").asText() + " ");
        body.put("adminName", " Synthetic Admin ");

        MvcResult response = mvc.perform(registration(body).header(HEADER_NAME, correlation))
                .andExpect(status().isCreated())
                .andExpect(header().string(HEADER_NAME, correlation))
                .andExpect(jsonPath("$.merchantName").value("Synthetic Merchant"))
                .andExpect(jsonPath("$.merchantEmail").value(merchant))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn();

        var payload = mapper.readTree(response.getResponse().getContentAsByteArray());
        assertThat(UUID.fromString(payload.get("merchantId").asText())).isNotNull();
        assertThat(UUID.fromString(payload.get("adminUserId").asText())).isNotNull();
        assertThat(payload.get("createdAt").asText()).endsWith("Z");
        assertThat(Instant.parse(payload.get("createdAt").asText())).isNotNull();
        assertThat(jdbc.queryForObject(
                "SELECT full_name FROM MERCHANT_ACCESS.USERS WHERE email = ?", String.class, admin))
                .isEqualTo("Synthetic Admin");
        String storedHash = hashFor(admin);
        assertThat(passwordEncoder.matches(PASSWORD, storedHash)).isTrue();
        assertThat(successAudits(correlation)).isEqualTo(1);
        List<String> lines = Files.readAllLines(emailLog);
        assertThat(lines).hasSize(linesBefore + 1);
        String welcome = lines.getLast();
        assertThat(welcome.contains("[correlationId=" + correlation + "] TO=" + admin
                + " | " + WELCOME_SUBJECT + " | BODY=Your merchant account has been registered. "
                + "Your account is currently PENDING and requires platform administrator approval."))
                .as("welcome content and correlation").isTrue();
        assertThat(output.getAll()).contains("[correlationId=" + correlation + "]")
                .contains("HTTP POST completed with status 201");
        assertNoSecrets(String.join("\n", lines), PASSWORD, storedHash);
        assertNoSecrets(output.getAll(), PASSWORD, storedHash);
        assertNoSecrets(response.getResponse().getContentAsString(), PASSWORD, storedHash);
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
    }

    @Test
    void anEventPublishedInAnOuterTransactionDoesNotDeliverWhenThatTransactionRollsBack(CapturedOutput output)
            throws Exception {
        String merchant = email("rollback-merchant");
        String admin = email("rollback-admin");
        String correlation = "rollback-" + UUID.randomUUID();
        long before = Files.size(emailLog);
        String rolledBackHash = transactions.execute(transaction -> {
            try {
                mvc.perform(registration(body(merchant, admin)).header(HEADER_NAME, correlation))
                        .andExpect(status().isCreated());
                entityManager.flush();
                assertThat(successAudits(correlation)).isEqualTo(1);
                assertThat(Files.size(emailLog)).isEqualTo(before);
                String hash = hashFor(admin);
                transaction.setRollbackOnly();
                return hash;
            } catch (Exception exception) {
                throw new IllegalStateException("Could not run rollback fixture", exception);
            }
        });

        assertThat(count("MERCHANTS", "email = ?", merchant)).isZero();
        assertThat(count("USERS", "email = ?", admin)).isZero();
        assertThat(successAudits(correlation)).isZero();
        assertThat(Files.size(emailLog)).isEqualTo(before);
        assertNoSecrets(Files.readString(emailLog), PASSWORD, rolledBackHash);
        assertNoSecrets(output.getAll(), PASSWORD, rolledBackHash);
    }

    @ParameterizedTest
    @ValueSource(strings = {"merchant", "user"})
    void concurrentDuplicatesReachDatabaseFallbackAndOnlyWinnerCommits(String collision) throws Exception {
        boolean merchantCollision = collision.equals("merchant");
        String merchant = email("race-merchant");
        String admin = email("race-admin");
        String otherMerchant = merchantCollision ? merchant : email("other-merchant");
        String otherAdmin = merchantCollision ? email("other-admin") : admin;
        String firstId = "race-first-" + UUID.randomUUID();
        String secondId = "race-second-" + UUID.randomUUID();
        CyclicBarrier bothPassedPrechecks = new CyclicBarrier(2);
        int before = Files.readAllLines(emailLog).size();

        // Hashing runs after both prechecks and before either insert. Both requests
        // enter this barrier inside their own transaction, then use the real encoder and DB.
        doAnswer(invocation -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            bothPassedPrechecks.await(10, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(passwordEncoder).encode(PASSWORD);

        ExecutorService workers = Executors.newFixedThreadPool(2);
        Attempt first;
        Attempt second;
        try {
            Future<Attempt> firstResult = workers.submit(() -> submit(merchant, admin, firstId));
            Future<Attempt> secondResult = workers.submit(() ->
                    submit(otherMerchant.toUpperCase(Locale.ROOT), otherAdmin.toUpperCase(Locale.ROOT), secondId));
            first = firstResult.get(25, TimeUnit.SECONDS);
            second = secondResult.get(25, TimeUnit.SECONDS);
        } finally {
            workers.shutdownNow();
        }

        assertThat(List.of(first.status(), second.status())).containsExactlyInAnyOrder(201, 409);
        Attempt winner = first.status() == 201 ? first : second;
        Attempt loser = first.status() == 409 ? first : second;
        assertThat(loser.code()).isEqualTo(merchantCollision ? "MERCHANT_EMAIL_EXISTS" : "USER_EMAIL_EXISTS");
        assertThat(loser.problemCorrelation()).isEqualTo(loser.correlation());
        assertThat(count("MERCHANTS", "email IN (?, ?)", merchant, otherMerchant)).isEqualTo(1);
        assertThat(count("USERS", "email IN (?, ?)", admin, otherAdmin)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM MERCHANT_ACCESS.USERS u
                JOIN MERCHANT_ACCESS.MERCHANTS m ON u.merchant_id = m.id
                WHERE u.email = ? AND m.email = ?
                """, Integer.class, winner.admin(), winner.merchant())).isEqualTo(1);
        assertThat(successAudits(winner.correlation())).isEqualTo(1);
        assertThat(successAudits(loser.correlation())).isZero();
        List<String> lines = Files.readAllLines(emailLog);
        assertThat(lines).hasSize(before + 1);
        assertThat(lines.getLast().contains(
                "[correlationId=" + winner.correlation() + "] TO=" + winner.admin() + " | " + WELCOME_SUBJECT))
                .as("only the winning registration sends a welcome").isTrue();
    }

    @Test
    void replacesMissingAndInvalidCorrelationIdsAndCleansTheReusedRequestThread(CapturedOutput output)
            throws Exception {
        String missing = correlationFromError(null);
        String badCharacters = correlationFromError("invalid ! id");
        String tooLong = correlationFromError("x".repeat(65));
        assertThat(List.of(missing, badCharacters, tooLong)).doesNotHaveDuplicates();

        String maxLength = "a".repeat(60) + "._-0";
        mvc.perform(get("/api/health").header(HEADER_NAME, maxLength))
                .andExpect(status().isOk())
                .andExpect(header().string(HEADER_NAME, maxLength));
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
        assertThat(output.getAll()).contains("[correlationId=" + missing + "]",
                "[correlationId=" + badCharacters + "]", "[correlationId=" + tooLong + "]",
                "[correlationId=" + maxLength + "]");
        assertThat(output.getAll()).doesNotContain("invalid ! id", "x".repeat(65));
        assertNoSecrets(output.getAll(), PASSWORD);
    }

    static Stream<Arguments> registrationBoundaries() {
        String maxEmail = "a".repeat(64) + "@" + "b".repeat(63) + "." + "c".repeat(63) + "." + "d".repeat(61);
        String multibyte = "\uD83D\uDE42";
        return Stream.of(
                Arguments.of("blank merchant name", "merchantName", " \t ", false),
                Arguments.of("name at 150", "merchantName", "n".repeat(150), true),
                Arguments.of("name at 151", "adminName", "n".repeat(151), false),
                Arguments.of("embedded control", "adminName", "first\nlast", false),
                Arguments.of("email at 254", "merchantEmail", maxEmail, true),
                Arguments.of("email at 255", "adminEmail", maxEmail + "d", false),
                Arguments.of("unknown field", "unexpected", PASSWORD, false),
                Arguments.of("14 Unicode code points", "password", multibyte.repeat(14), false),
                Arguments.of("15 Unicode code points", "password", multibyte.repeat(15), true),
                Arguments.of("72 UTF-8 bytes", "password", multibyte.repeat(18), true),
                Arguments.of("73 UTF-8 bytes", "password", multibyte.repeat(18) + "x", false),
                Arguments.of("meaningful password whitespace", "password", " " + "w".repeat(13) + " ", true)
        );
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("registrationBoundaries")
    void registrationKeepsValidationAndPasswordBoundaries(
            String scenario, String field, String value, boolean valid, CapturedOutput output
    ) throws Exception {
        ObjectNode body = body(email("boundary-merchant"), email("boundary-admin"));
        body.put(field, value);
        var result = mvc.perform(registration(body));
        String password = body.get("password").asText();
        if (valid) {
            result.andExpect(status().isCreated());
            String hash = hashFor(body.get("adminEmail").asText());
            assertThat(passwordEncoder.matches(password, hash)).isTrue();
            if (scenario.equals("meaningful password whitespace")) {
                assertThat(passwordEncoder.matches(password.strip(), hash)).isFalse();
            }
            assertNoSecrets(output.getAll(), password, hash);
            assertNoSecrets(Files.readString(emailLog), password, hash);
        } else {
            result.andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
            assertNoSecrets(result.andReturn().getResponse().getContentAsString(), password);
            assertNoSecrets(output.getAll(), password);
            assertNoSecrets(Files.readString(emailLog), password);
        }
    }

    private String correlationFromError(String incoming) throws Exception {
        var request = post(REGISTER_URL).contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"" + PASSWORD + "\"");
        if (incoming != null) {
            request.header(HEADER_NAME, incoming);
        }
        var response = mvc.perform(request)
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andReturn().getResponse();
        String returned = response.getHeader(HEADER_NAME);
        assertThat(UUID.fromString(returned).toString()).isEqualTo(returned);
        assertThat(mapper.readTree(response.getContentAsString()).get("correlationId").asText())
                .isEqualTo(returned);
        assertNoSecrets(response.getContentAsString(), PASSWORD);
        assertThat(MDC.get(CorrelationIdFilter.MDC_KEY)).isNull();
        return returned;
    }

    private Attempt submit(String merchant, String admin, String correlation) throws Exception {
        var response = mvc.perform(registration(body(merchant, admin)).header(HEADER_NAME, correlation))
                .andExpect(header().string(HEADER_NAME, correlation)).andReturn().getResponse();
        var payload = mapper.readTree(response.getContentAsByteArray());
        return new Attempt(response.getStatus(), payload.path("code").asText(), correlation,
                payload.path("correlationId").asText(), merchant.toLowerCase(Locale.ROOT),
                admin.toLowerCase(Locale.ROOT));
    }

    private MockHttpServletRequestBuilder registration(ObjectNode body) throws Exception {
        return post(REGISTER_URL).contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsBytes(body));
    }

    private ObjectNode body(String merchant, String admin) {
        return mapper.createObjectNode()
                .put("merchantName", "Synthetic Merchant").put("merchantEmail", merchant)
                .put("adminName", "Synthetic Admin").put("adminEmail", admin).put("password", PASSWORD);
    }

    private String email(String prefix) {
        return prefix + "-" + UUID.randomUUID() + "@example.test";
    }

    private String hashFor(String admin) {
        return jdbc.queryForObject("SELECT password_hash FROM MERCHANT_ACCESS.USERS WHERE email = ?",
                String.class, admin);
    }

    private int successAudits(String correlation) {
        return count("AUDIT_EVENTS", "event_type = 'MERCHANT_REGISTERED' AND outcome = 'SUCCESS' "
                + "AND correlation_id = ?", correlation);
    }

    private int count(String table, String predicate, Object... args) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM MERCHANT_ACCESS." + table + " WHERE " + predicate,
                Integer.class, args);
    }

    private void assertNoSecrets(String sink, String... secrets) {
        for (String secret : secrets) {
            assertThat(sink.contains(secret)).as("tested sink excludes synthetic credential material").isFalse();
        }
    }

    private record Attempt(int status, String code, String correlation, String problemCorrelation,
                           String merchant, String admin) {
    }
}
