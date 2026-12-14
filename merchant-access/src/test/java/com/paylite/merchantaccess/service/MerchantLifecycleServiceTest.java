package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.Permission;
import com.paylite.merchantaccess.entity.Role;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.enums.MerchantStatus;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.paylite.merchantaccess.service.MerchantLifecycleService.Action.APPROVE;
import static com.paylite.merchantaccess.service.MerchantLifecycleService.Action.SUSPEND;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MerchantLifecycleServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-11T10:15:30.123456Z");

    private final UUID actorId = UUID.randomUUID();
    private final UUID merchantId = UUID.randomUUID();
    private final MerchantRepository merchants = mock(MerchantRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final AuthenticationLocks locks = mock(AuthenticationLocks.class);
    private final RefreshSessionRevocation revocations = mock(RefreshSessionRevocation.class);
    private final AuditService audit = mock(AuditService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final MerchantLifecycleService service = new MerchantLifecycleService(merchants, users, locks,
            revocations, audit, events, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void suspensionLocksIdentityBeforeTransitionAndRevokesBeforeAuditing() {
        Merchant merchant = merchant();
        merchant.approve(NOW.minusSeconds(1));
        when(merchants.findByIdForUpdate(merchantId)).thenReturn(Optional.of(merchant));
        User actor = actor("MERCHANT_SUSPEND");
        when(locks.lockSuspensionUsers(merchantId, actorId)).thenReturn(Optional.of(actor));

        var response = service.transition(merchantId, actorId, SUSPEND);

        assertThat(response.merchantId()).isEqualTo(merchantId);
        assertThat(response.status()).isEqualTo(MerchantStatus.SUSPENDED);
        assertThat(response.updatedAt()).isEqualTo(NOW);
        var order = inOrder(merchants, locks, revocations, audit);
        order.verify(merchants).findByIdForUpdate(merchantId);
        order.verify(locks).lockSuspensionUsers(merchantId, actorId);
        order.verify(revocations).revokeForLockedMerchant(merchantId, NOW);
        order.verify(audit).record(AuditEventType.MERCHANT_SUSPENDED, AuditOutcome.SUCCESS, actorId,
                merchantId, "MERCHANT", merchantId, "previousStatus=ACTIVE, resultingStatus=SUSPENDED");
        verifyNoInteractions(users, events);
    }

    @Test
    void currentAuthorizationPrecedesTheMissingTargetError() {
        User actorWithoutGrant = actor("MERCHANT_SUSPEND");
        User actorWithGrant = actor("MERCHANT_APPROVE");
        when(users.findByIdForUpdate(actorId)).thenReturn(Optional.of(actorWithoutGrant));
        assertThatThrownBy(() -> service.transition(merchantId, actorId, APPROVE))
                .isInstanceOf(AccessDeniedException.class);

        when(users.findByIdForUpdate(actorId)).thenReturn(Optional.of(actorWithGrant));
        assertThatThrownBy(() -> service.transition(merchantId, actorId, APPROVE))
                .isInstanceOfSatisfying(ApiException.class,
                        exception -> assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.MERCHANT_NOT_FOUND));
        verifyNoInteractions(revocations, audit, events);
    }

    @Test
    void suspendedMerchantCannotBeApprovedThroughTheInitialApprovalCommand() {
        Merchant merchant = merchant();
        merchant.approve(NOW.minusSeconds(2));
        merchant.changeStatus(MerchantStatus.SUSPENDED, NOW.minusSeconds(1));
        when(merchants.findByIdForUpdate(merchantId)).thenReturn(Optional.of(merchant));
        User actor = actor("MERCHANT_APPROVE");
        when(users.findByIdForUpdate(actorId)).thenReturn(Optional.of(actor));

        assertThatThrownBy(() -> service.transition(merchantId, actorId, APPROVE))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.getErrorCode()).isEqualTo(ErrorCode.INVALID_MERCHANT_TRANSITION));
        assertThat(merchant.getStatus()).isEqualTo(MerchantStatus.SUSPENDED);
        assertThat(merchant.getUpdatedAt()).isEqualTo(NOW.minusSeconds(1));
        verifyNoInteractions(revocations, audit, events);
    }

    private Merchant merchant() {
        Merchant merchant = new Merchant("Test merchant", "merchant@example.test", NOW.minusSeconds(5));
        ReflectionTestUtils.setField(merchant, "id", merchantId);
        return merchant;
    }

    private static User actor(String grant) {
        Permission permission = mock(Permission.class);
        when(permission.getName()).thenReturn(grant);
        Role role = mock(Role.class);
        when(role.getName()).thenReturn(RoleType.PLATFORM_ADMIN);
        when(role.getPermissions()).thenReturn(Set.of(permission));
        return new User(null, role, "operator@example.test", "unused-test-hash", "Test operator", NOW);
    }
}
