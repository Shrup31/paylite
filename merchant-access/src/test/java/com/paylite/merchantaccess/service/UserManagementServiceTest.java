package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.dto.request.UpdateUserRequest;
import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.Permission;
import com.paylite.merchantaccess.entity.Role;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.enums.MerchantStatus;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.repository.LargeOffsetUserQuery;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import com.paylite.merchantaccess.validation.PasswordPolicy;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class UserManagementServiceTest {

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void lastAdminCountGuardStopsMutationAndSideEffects(boolean disable) {
        UUID merchantId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        var principal = mock(Jwt.class);
        var merchant = mock(Merchant.class);
        var actor = mock(User.class);
        var target = mock(User.class);
        var admin = mock(Role.class);
        var staff = mock(Role.class);
        var permission = mock(Permission.class);
        var merchants = mock(MerchantRepository.class);
        var users = mock(UserRepository.class);
        var roles = mock(RoleRepository.class);
        var revocations = mock(RefreshSessionRevocation.class);
        var locks = mock(AuthenticationLocks.class);
        var audit = mock(AuditService.class);
        Clock clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

        when(principal.getClaimAsString("merchantId")).thenReturn(merchantId.toString());
        when(principal.getClaimAsString("userId")).thenReturn(actorId.toString());
        when(merchant.getStatus()).thenReturn(MerchantStatus.ACTIVE);
        when(merchant.getId()).thenReturn(merchantId);
        when(actor.getMerchant()).thenReturn(merchant);
        when(actor.isEnabled()).thenReturn(true);
        when(actor.getRole()).thenReturn(admin);
        when(admin.getName()).thenReturn(RoleType.MERCHANT_ADMIN);
        when(admin.getPermissions()).thenReturn(Set.of(permission));
        when(permission.getName()).thenReturn("USER_MANAGE");
        when(target.getId()).thenReturn(targetId);
        when(target.isEnabled()).thenReturn(true);
        when(target.getRole()).thenReturn(admin);
        when(merchants.findByIdForUpdate(merchantId)).thenReturn(Optional.of(merchant));
        when(locks.lockScopedUsers(merchantId, List.of(actorId, targetId)))
                .thenReturn(Map.of(actorId, actor, targetId, target));
        when(roles.findByName(RoleType.MERCHANT_STAFF)).thenReturn(Optional.of(staff));

        // The persisted count is injected to exercise the guard independently of self-protection.
        when(users.countEnabledAdmins(merchantId)).thenReturn(1L);
        var service = new UserManagementService(merchants, users, mock(LargeOffsetUserQuery.class), roles, locks,
                revocations, audit, new PasswordPolicy(), mock(PasswordEncoder.class), clock);
        var demotion = new UpdateUserRequest();
        demotion.setRole("MERCHANT_STAFF");

        assertThatThrownBy(() -> {
            if (disable) {
                service.disable(principal, targetId);
            } else {
                service.update(principal, targetId, demotion);
            }
        }).isInstanceOfSatisfying(ApiException.class, problem ->
                org.assertj.core.api.Assertions.assertThat(problem.getErrorCode()).isEqualTo(ErrorCode.LAST_ADMIN_REQUIRED));
        verify(target, never()).disable(any());
        verify(target, never()).changeRole(any(), any());
        verifyNoInteractions(revocations, audit);
    }
}
