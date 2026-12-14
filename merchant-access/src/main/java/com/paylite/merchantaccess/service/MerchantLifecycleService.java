package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.dto.response.MerchantLifecycleResponse;
import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.enums.MerchantStatus;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.event.MerchantApprovedEvent;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.filter.CorrelationIdFilter;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import org.slf4j.MDC;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
public class MerchantLifecycleService {

    public enum Action {
        APPROVE("MERCHANT_APPROVE", AuditEventType.MERCHANT_APPROVED),
        REJECT("MERCHANT_APPROVE", AuditEventType.MERCHANT_REJECTED),
        SUSPEND("MERCHANT_SUSPEND", AuditEventType.MERCHANT_SUSPENDED),
        REACTIVATE("MERCHANT_SUSPEND", AuditEventType.MERCHANT_REACTIVATED);

        private final String permission;
        private final AuditEventType eventType;

        Action(String permission, AuditEventType eventType) {
            this.permission = permission;
            this.eventType = eventType;
        }

        private void apply(Merchant merchant, Instant now) {
            switch (this) {
                case APPROVE -> merchant.approve(now);
                case REJECT -> merchant.changeStatus(MerchantStatus.REJECTED, now);
                case SUSPEND -> merchant.changeStatus(MerchantStatus.SUSPENDED, now);
                case REACTIVATE -> merchant.reactivate(now);
            }
        }
    }

    private final MerchantRepository merchants;
    private final UserRepository users;
    private final AuthenticationLocks locks;
    private final RefreshSessionRevocation revocations;
    private final AuditService audit;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    public MerchantLifecycleService(MerchantRepository merchants, UserRepository users, AuthenticationLocks locks,
                                    RefreshSessionRevocation revocations, AuditService audit,
                                    ApplicationEventPublisher events, Clock clock) {
        this.merchants = merchants;
        this.users = users;
        this.locks = locks;
        this.revocations = revocations;
        this.audit = audit;
        this.events = events;
        this.clock = clock;
    }

    @Transactional
    public MerchantLifecycleResponse transition(UUID merchantId, UUID actorId, Action action) {
        var target = merchants.findByIdForUpdate(merchantId);
        var actor = action == Action.SUSPEND && target.isPresent()
                ? locks.lockSuspensionUsers(merchantId, actorId)
                : users.findByIdForUpdate(actorId);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        actor.filter(user -> canAct(user, action, now))
                .orElseThrow(() -> new AccessDeniedException("Access denied"));
        Merchant merchant = target.orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, ErrorCode.MERCHANT_NOT_FOUND, "Merchant not found"));

        MerchantStatus previous = merchant.getStatus();
        try {
            action.apply(merchant, now);
        } catch (IllegalStateException exception) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.INVALID_MERCHANT_TRANSITION,
                    "Merchant cannot perform this transition from its current status");
        }

        // Capture the result before bulk revocation flushes writes and clears managed entities.
        var response = new MerchantLifecycleResponse(merchant.getId(), merchant.getStatus(), merchant.getUpdatedAt());
        if (action == Action.SUSPEND) {
            revocations.revokeForLockedMerchant(merchantId, now);
        }
        audit.record(action.eventType, AuditOutcome.SUCCESS, actorId, merchantId, "MERCHANT", merchantId,
                "previousStatus=" + previous + ", resultingStatus=" + response.status());
        if (action == Action.APPROVE) {
            events.publishEvent(new MerchantApprovedEvent(merchantId, merchant.getEmail(),
                    MDC.get(CorrelationIdFilter.MDC_KEY)));
        }
        return response;
    }

    private static boolean canAct(User user, Action action, Instant now) {
        return user.isEnabled() && !user.isLocked(now) && user.getMerchant() == null
                && user.getRole().getName() == RoleType.PLATFORM_ADMIN
                && user.getRole().getPermissions().stream()
                .anyMatch(permission -> action.permission.equals(permission.getName()));
    }
}
