package com.paylite.merchantaccess.integration;

import com.paylite.merchantaccess.entity.*;
import com.paylite.merchantaccess.enums.*;
import com.paylite.merchantaccess.repository.*;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;

import org.springframework.jdbc.core.JdbcTemplate;

import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import com.paylite.merchantaccess.support.TestJwtKeys;

import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;


@SpringBootTest
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestJwtKeys.class)
@Transactional
class EntityRepositoryIntegrationTest {


    @Autowired
    private MerchantRepository merchantRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RoleRepository roleRepository;

    @Autowired
    private PermissionRepository permissionRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private AuditEventRepository auditEventRepository;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;


    private final Instant now =
            Instant.parse("2026-12-10T05:00:00Z");


    // TEST 1: Verify predefined roles and permissions
    @Test
    void validAndInvalidTransitionsRoundTripThroughJpa() {
        Merchant pending = merchantRepository.saveAndFlush(
                new Merchant("Lifecycle fixture", "lifecycle@example.test", now));
        UUID id = pending.getId();
        entityManager.clear();

        Merchant reloaded = merchantRepository.findById(id).orElseThrow();
        Instant approvalTime = now.plusSeconds(1);
        reloaded.approve(approvalTime);
        merchantRepository.flush();
        entityManager.clear();

        Merchant active = merchantRepository.findById(id).orElseThrow();
        assertEquals(MerchantStatus.ACTIVE, active.getStatus());
        assertEquals(approvalTime, active.getUpdatedAt());
        assertThrows(IllegalStateException.class,
                () -> active.changeStatus(MerchantStatus.REJECTED, approvalTime.plusSeconds(1)));
        merchantRepository.flush();
        entityManager.clear();

        Merchant unchanged = merchantRepository.findById(id).orElseThrow();
        assertEquals(MerchantStatus.ACTIVE, unchanged.getStatus());
        assertEquals(approvalTime, unchanged.getUpdatedAt());
        assertEquals(now, unchanged.getCreatedAt());
    }

    // TEST 1: Verify predefined roles and permissions

    @Test
    void shouldLoadRoleAndPermissions() {

        Role role = roleRepository
                .findByNameWithPermissions(
                        RoleType.MERCHANT_ADMIN
                )
                .orElseThrow();

        assertEquals(
                RoleType.MERCHANT_ADMIN,
                role.getName()
        );

        Set<String> permissions = role
                .getPermissions()
                .stream()
                .map(Permission::getName)
                .collect(Collectors.toSet());

        assertTrue(
                permissions.contains("USER_MANAGE")
        );

        assertTrue(
                permissions.contains("PAYMENT_CREATE")
        );

        assertTrue(
                permissions.contains("REFUND_CREATE")
        );

        assertTrue(
                permissionRepository.existsByName(
                        "PAYMENT_CREATE"
                )
        );
    }


    // TEST 2: Save and retrieve merchant

    @Test
    void shouldCreateAndRetrieveMerchant() {

        Merchant merchant = new Merchant(
                "Test Electronics",
                "merchant-test@example.com",
                now
        );

        Merchant savedMerchant =
                merchantRepository.saveAndFlush(merchant);

        UUID merchantId = savedMerchant.getId();

        assertNotNull(merchantId);

        entityManager.clear();

        Merchant foundMerchant = merchantRepository
                .findById(merchantId)
                .orElseThrow();

        assertEquals(
                "Test Electronics",
                foundMerchant.getName()
        );

        assertEquals(
                MerchantStatus.PENDING,
                foundMerchant.getStatus()
        );

        assertTrue(
                merchantRepository.existsByEmail(
                        "merchant-test@example.com"
                )
        );

        Page<Merchant> pendingMerchants =
                merchantRepository.findByStatus(
                        MerchantStatus.PENDING,
                        PageRequest.of(0, 10)
                );

        assertTrue(
                pendingMerchants.getContent()
                        .stream()
                        .anyMatch(m ->
                                m.getId().equals(merchantId))
        );
    }


    // TEST 3: Save user and verify merchant isolation

    @Test
    void shouldCreateUserAndEnforceMerchantQueryScope() {

        Merchant merchantA = createMerchant(
                "Merchant A",
                "merchant-a@example.com"
        );

        Merchant merchantB = createMerchant(
                "Merchant B",
                "merchant-b@example.com"
        );

        User user = createUser(
                merchantA,
                RoleType.MERCHANT_ADMIN,
                "admin-a@example.com"
        );

        UUID userId = user.getId();

        UUID merchantAId = merchantA.getId();
        UUID merchantBId = merchantB.getId();

        entityManager.flush();
        entityManager.clear();

        User foundUser = userRepository
                .findByEmail("admin-a@example.com")
                .orElseThrow();

        assertEquals(
                merchantAId,
                foundUser.getMerchant().getId()
        );

        assertEquals(
                RoleType.MERCHANT_ADMIN,
                foundUser.getRole().getName()
        );

        assertTrue(
                userRepository.findByIdAndMerchantId(
                        userId,
                        merchantAId
                ).isPresent()
        );

        assertTrue(
                userRepository.findByIdAndMerchantId(
                        userId,
                        merchantBId
                ).isEmpty()
        );

        assertEquals(
                1L,
                userRepository.countEnabledAdmins(
                        merchantAId
                )
        );

        Page<User> users =
                userRepository.findMerchantUsers(
                        merchantAId,
                        RoleType.MERCHANT_ADMIN,
                        true,
                        PageRequest.of(0, 10)
                );

        assertEquals(1L, users.getTotalElements());
    }


    // TEST 4: Verify account lockout

    @Test
    void shouldLockAccountAfterFiveFailures() {

        Merchant merchant = createMerchant(
                "Lockout Merchant",
                "lockout-merchant@example.com"
        );

        User user = createUser(
                merchant,
                RoleType.MERCHANT_STAFF,
                "lockout-user@example.com"
        );

        for (int i = 1; i <= 4; i++) {

            boolean newlyLocked =
                    user.recordFailedLogin(now);

            assertFalse(newlyLocked);
        }

        assertFalse(user.isLocked(now));

        boolean newlyLocked =
                user.recordFailedLogin(now);

        assertTrue(newlyLocked);

        UUID userId = user.getId();

        userRepository.saveAndFlush(user);

        entityManager.clear();

        User lockedUser = userRepository
                .findById(userId)
                .orElseThrow();

        assertEquals(
                5,
                lockedUser.getFailedLoginCount()
        );

        assertTrue(
                lockedUser.isLocked(now)
        );

        assertEquals(
                now.plus(15, ChronoUnit.MINUTES),
                lockedUser.getLockedUntil()
        );

        Instant afterLockExpiry =
                now.plus(16, ChronoUnit.MINUTES);

        lockedUser.clearExpiredLock(
                afterLockExpiry
        );

        assertFalse(
                lockedUser.isLocked(afterLockExpiry)
        );

        assertEquals(
                0,
                lockedUser.getFailedLoginCount()
        );
    }


    // TEST 5: Verify refresh token persistence
    // and conditional revocation

    @Test
    void shouldSaveAndRevokeRefreshToken() {

        Merchant merchant = createMerchant(
                "Token Merchant",
                "token-merchant@example.com"
        );

        User user = createUser(
                merchant,
                RoleType.MERCHANT_ADMIN,
                "token-user@example.com"
        );

        UUID sessionId = UUID.randomUUID();

        // Test-only placeholder hash
        String tokenHash = "a".repeat(64);

        RefreshToken token = new RefreshToken(
                user,
                sessionId,
                tokenHash,
                now,
                now.plus(7, ChronoUnit.DAYS)
        );

        refreshTokenRepository.saveAndFlush(token);

        UUID tokenId = token.getId();

        entityManager.clear();

        RefreshToken foundToken =
                refreshTokenRepository
                        .findByTokenHash(tokenHash)
                        .orElseThrow();

        assertEquals(
                sessionId,
                foundToken.getSessionId()
        );

        assertTrue(
                foundToken.isUsable(now)
        );

        Instant revocationTime =
                now.plus(5, ChronoUnit.MINUTES);

        int affectedRows =
                refreshTokenRepository.revokeIfActive(
                        tokenId,
                        revocationTime
                );

        assertEquals(1, affectedRows);

        // Bulk updates do not automatically update
        // already-loaded entity objects
        entityManager.clear();

        RefreshToken revokedToken =
                refreshTokenRepository
                        .findById(tokenId)
                        .orElseThrow();

        assertTrue(revokedToken.isRevoked());

        assertFalse(
                revokedToken.isUsable(revocationTime)
        );

        int repeatedRevocation =
                refreshTokenRepository.revokeIfActive(
                        tokenId,
                        revocationTime
                );

        assertEquals(0, repeatedRevocation);
    }


    // TEST 6: Verify audit event persistence

    @Test
    void shouldPersistAuditEvent() {

        String correlationId =
                UUID.randomUUID().toString();

        AuditEvent event = new AuditEvent(

                AuditEventType.LOGIN_FAILED,

                null,

                null,

                "USER",

                null,

                AuditOutcome.FAILURE,

                "Invalid credentials",

                correlationId,

                now
        );

        AuditEvent savedEvent =
                auditEventRepository.save(event);

        entityManager.flush();

        assertNotNull(savedEvent.getId());

        Integer eventCount =
                jdbcTemplate.queryForObject(
                        """
                        SELECT COUNT(*)
                        FROM MERCHANT_ACCESS.AUDIT_EVENTS
                        WHERE correlation_id = ?
                        """,
                        Integer.class,
                        correlationId
                );

        assertEquals(
                Integer.valueOf(1),
                eventCount
        );
    }


    // Helper method: Create test merchant

    private Merchant createMerchant(
            String name,
            String email
    ) {

        Merchant merchant = new Merchant(
                name,
                email,
                now
        );

        return merchantRepository.saveAndFlush(
                merchant
        );
    }


    // Helper method: Create test user

    private User createUser(
            Merchant merchant,
            RoleType roleType,
            String email
    ) {

        Role role = roleRepository
                .findByName(roleType)
                .orElseThrow();

        User user = new User(

                merchant,

                role,

                email,

                "test-only-placeholder-hash",

                "Test User",

                now
        );

        return userRepository.saveAndFlush(user);
    }
}
