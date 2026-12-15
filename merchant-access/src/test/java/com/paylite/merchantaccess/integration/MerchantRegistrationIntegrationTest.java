package com.paylite.merchantaccess.integration;

import com.fasterxml.jackson.databind.ObjectMapper;

import com.paylite.merchantaccess.email.EmailSender;

import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;

import com.paylite.merchantaccess.service.AuditService;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.http.MediaType;

import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.security.crypto.password.PasswordEncoder;

import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import com.paylite.merchantaccess.support.TestJwtKeys;
import org.springframework.test.context.TestPropertySource;

import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

import static org.mockito.ArgumentMatchers.*;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Import(OpenApiContract.class)
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
@TestPropertySource(properties = {

        "spring.datasource.url=jdbc:h2:mem:merchant_registration_test;"
                + "MODE=PostgreSQL;"
                + "DEFAULT_NULL_ORDERING=HIGH;"
                + "DB_CLOSE_DELAY=-1;"
                + "INIT=CREATE SCHEMA IF NOT EXISTS MERCHANT_ACCESS"
})
class MerchantRegistrationIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;


    @MockitoBean
    private EmailSender emailSender;

    @MockitoSpyBean
    private AuditService auditService;


    private static final String REGISTER_URL =
            "/api/v1/merchants/register";

    private static final String TEST_PASSWORD =
            "ExamplePassword123!";


    // TEST 1: Successful registration

    @Test
    void shouldRegisterMerchantAndFirstAdmin()
            throws Exception {

        String merchantEmail =
                uniqueEmail("merchant");

        String adminEmail =
                uniqueEmail("admin");

        String correlationId =
                UUID.randomUUID().toString();

        Map<String, Object> request =
                registrationRequest(
                        merchantEmail,
                        adminEmail
                );

        mockMvc.perform(

                        post(REGISTER_URL)

                                .contentType(
                                        MediaType.APPLICATION_JSON
                                )

                                .header(
                                        "X-Correlation-Id",
                                        correlationId
                                )

                                .content(
                                        objectMapper.writeValueAsString(
                                                request
                                        )
                                )
                )

                .andExpect(
                        status().isCreated()
                )

                .andExpect(
                        header().string(
                                "X-Correlation-Id",
                                correlationId
                        )
                )

                .andExpect(
                        jsonPath("$.merchantId").exists()
                )

                .andExpect(
                        jsonPath("$.adminUserId").exists()
                )

                .andExpect(
                        jsonPath("$.status")
                                .value("PENDING")
                )

                .andExpect(
                        jsonPath("$.password").doesNotExist()
                )

                .andExpect(
                        jsonPath("$.passwordHash").doesNotExist()
                )

                .andExpect(
                        jsonPath("$.accessToken").doesNotExist()
                );


        String merchantStatus =
                jdbcTemplate.queryForObject(

                        """
                        SELECT status
                        FROM MERCHANT_ACCESS.MERCHANTS
                        WHERE email = ?
                        """,

                        String.class,

                        merchantEmail
                );

        assertEquals(
                "PENDING",
                merchantStatus
        );


        String adminRole =
                jdbcTemplate.queryForObject(

                        """
                        SELECT r.name
                        FROM MERCHANT_ACCESS.USERS u
                        JOIN MERCHANT_ACCESS.ROLES r
                            ON u.role_id = r.id
                        JOIN MERCHANT_ACCESS.MERCHANTS m
                            ON u.merchant_id = m.id
                        WHERE u.email = ?
                          AND m.email = ?
                        """,

                        String.class,

                        adminEmail,

                        merchantEmail
                );

        assertEquals(
                "MERCHANT_ADMIN",
                adminRole
        );


        String storedHash =
                jdbcTemplate.queryForObject(

                        """
                        SELECT password_hash
                        FROM MERCHANT_ACCESS.USERS
                        WHERE email = ?
                        """,

                        String.class,

                        adminEmail
                );

        assertNotEquals(
                TEST_PASSWORD,
                storedHash
        );

        assertTrue(
                passwordEncoder.matches(
                        TEST_PASSWORD,
                        storedHash
                )
        );


        Integer auditCount =
                jdbcTemplate.queryForObject(

                        """
                        SELECT COUNT(*)
                        FROM MERCHANT_ACCESS.AUDIT_EVENTS
                        WHERE event_type = 'MERCHANT_REGISTERED'
                          AND outcome = 'SUCCESS'
                          AND correlation_id = ?
                        """,

                        Integer.class,

                        correlationId
                );

        assertEquals(
                Integer.valueOf(1),
                auditCount
        );


        Integer tokenCount =
                jdbcTemplate.queryForObject(

                        """
                        SELECT COUNT(*)
                        FROM MERCHANT_ACCESS.REFRESH_TOKENS t
                        JOIN MERCHANT_ACCESS.USERS u
                            ON t.user_id = u.id
                        WHERE u.email = ?
                        """,

                        Integer.class,

                        adminEmail
                );

        assertEquals(
                Integer.valueOf(0),
                tokenCount
        );


        verify(emailSender).send(

                eq(adminEmail),

                eq("Welcome to PayLite"),

                anyString()
        );
    }


    // TEST 2: Duplicate merchant email

    @Test
    void shouldRejectDuplicateMerchantEmail()
            throws Exception {

        String merchantEmail =
                uniqueEmail("duplicate-merchant");

        register(
                registrationRequest(

                        merchantEmail,

                        uniqueEmail("admin-first")
                )
        )
                .andExpect(
                        status().isCreated()
                );


        register(
                registrationRequest(

                        merchantEmail,

                        uniqueEmail("admin-second")
                )
        )

                .andExpect(
                        status().isConflict()
                )

                .andExpect(
                        jsonPath("$.code")
                                .value("MERCHANT_EMAIL_EXISTS")
                );
    }


    // TEST 3: Duplicate user email

    @Test
    void shouldRejectDuplicateUserEmail()
            throws Exception {

        String adminEmail =
                uniqueEmail("duplicate-user");

        register(
                registrationRequest(

                        uniqueEmail("merchant-first"),

                        adminEmail
                )
        )
                .andExpect(
                        status().isCreated()
                );


        String secondMerchantEmail =
                uniqueEmail("merchant-second");

        register(
                registrationRequest(

                        secondMerchantEmail,

                        adminEmail
                )
        )

                .andExpect(
                        status().isConflict()
                )

                .andExpect(
                        jsonPath("$.code")
                                .value("USER_EMAIL_EXISTS")
                );


        assertEquals(

                Integer.valueOf(0),

                countMerchants(secondMerchantEmail)
        );
    }


    // TEST 4: Password validation

    @Test
    void shouldRejectWeakPassword()
            throws Exception {

        String merchantEmail =
                uniqueEmail("weak-password");

        Map<String, Object> request =
                registrationRequest(

                        merchantEmail,

                        uniqueEmail("admin")
                );

        request.put(
                "password",
                "abc123"
        );

        register(request)

                .andExpect(
                        status().isBadRequest()
                )

                .andExpect(
                        jsonPath("$.code")
                                .value("VALIDATION_ERROR")
                );


        assertEquals(

                Integer.valueOf(0),

                countMerchants(merchantEmail)
        );

        verifyNoInteractions(emailSender);
    }


    // TEST 5: Bean Validation

    @Test
    void shouldRejectInvalidEmail()
            throws Exception {

        Map<String, Object> request =
                registrationRequest(

                        "invalid-email",

                        uniqueEmail("admin")
                );

        register(request)

                .andExpect(
                        status().isBadRequest()
                )

                .andExpect(
                        jsonPath("$.code")
                                .value("VALIDATION_ERROR")
                )

                .andExpect(
                        jsonPath("$.fieldErrors.merchantEmail")
                                .exists()
                );

        verifyNoInteractions(emailSender);
    }


    // TEST 6: Reject unauthorized JSON fields

    @Test
    void shouldRejectClientSuppliedMerchantStatus()
            throws Exception {

        String merchantEmail =
                uniqueEmail("forbidden-field");

        Map<String, Object> request =
                registrationRequest(

                        merchantEmail,

                        uniqueEmail("admin")
                );

        request.put(
                "status",
                "ACTIVE"
        );

        register(request)

                .andExpect(
                        status().isBadRequest()
                )

                .andExpect(
                        jsonPath("$.code")
                                .value("VALIDATION_ERROR")
                );


        assertEquals(

                Integer.valueOf(0),

                countMerchants(merchantEmail)
        );

        verifyNoInteractions(emailSender);
    }


    // TEST 7: Initial security configuration

    @Test
    void shouldRejectProtectedRequestWithoutAuthentication()
            throws Exception {

        mockMvc.perform(
                        get("/api/v1/users")
                )

                .andExpect(
                        status().isUnauthorized()
                )

                .andExpect(
                        jsonPath("$.code")
                                .value("INVALID_TOKEN")
                )

                .andExpect(
                        header().exists("X-Correlation-Id")
                );
    }


    // TEST 8: Registration transaction rollback

    @Test
    void shouldRollbackRegistrationWhenAuditFails()
            throws Exception {

        String merchantEmail =
                uniqueEmail("rollback-merchant");

        String adminEmail =
                uniqueEmail("rollback-admin");


        doThrow(
                new IllegalStateException(
                        "Simulated audit failure"
                )
        )

                .when(auditService)

                .record(

                        eq(AuditEventType.MERCHANT_REGISTERED),

                        eq(AuditOutcome.SUCCESS),

                        any(),

                        any(),

                        eq("MERCHANT"),

                        any(),

                        anyString()
                );


        register(

                registrationRequest(

                        merchantEmail,

                        adminEmail
                )
        )

                .andExpect(
                        status().isInternalServerError()
                )

                .andExpect(
                        jsonPath("$.code")
                                .value("INTERNAL_SERVER_ERROR")
                );


        assertEquals(

                Integer.valueOf(0),

                countMerchants(merchantEmail)
        );


        Integer userCount =
                jdbcTemplate.queryForObject(

                        """
                        SELECT COUNT(*)
                        FROM MERCHANT_ACCESS.USERS
                        WHERE email = ?
                        """,

                        Integer.class,

                        adminEmail
                );

        assertEquals(
                Integer.valueOf(0),
                userCount
        );

        verifyNoInteractions(emailSender);
    }


    // Helper methods

    private ResultActions register(
            Map<String, Object> request
    ) throws Exception {

        return mockMvc.perform(

                post(REGISTER_URL)

                        .contentType(
                                MediaType.APPLICATION_JSON
                        )

                        .content(
                                objectMapper.writeValueAsString(
                                        request
                                )
                        )
        );
    }


    private Map<String, Object> registrationRequest(

            String merchantEmail,

            String adminEmail

    ) {

        Map<String, Object> request =
                new HashMap<>();

        request.put(
                "merchantName",
                "Test Merchant"
        );

        request.put(
                "merchantEmail",
                merchantEmail
        );

        request.put(
                "adminName",
                "Test Administrator"
        );

        request.put(
                "adminEmail",
                adminEmail
        );

        request.put(
                "password",
                TEST_PASSWORD
        );

        return request;
    }


    private String uniqueEmail(String prefix) {

        return prefix

                + "-"

                + UUID.randomUUID()

                + "@example.com";
    }


    private Integer countMerchants(String email) {

        return jdbcTemplate.queryForObject(

                """
                SELECT COUNT(*)
                FROM MERCHANT_ACCESS.MERCHANTS
                WHERE email = ?
                """,

                Integer.class,

                email
        );
    }
}
