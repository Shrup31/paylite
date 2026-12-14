package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.dto.request.CreateUserRequest;
import com.paylite.merchantaccess.dto.request.UpdateUserRequest;
import com.paylite.merchantaccess.dto.request.UserPageRequest;
import com.paylite.merchantaccess.dto.response.UserPage;
import com.paylite.merchantaccess.dto.response.UserView;
import com.paylite.merchantaccess.entity.Merchant;
import com.paylite.merchantaccess.entity.Role;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;
import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.enums.MerchantStatus;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.repository.LargeOffsetUserQuery;
import com.paylite.merchantaccess.repository.MerchantRepository;
import com.paylite.merchantaccess.repository.RoleRepository;
import com.paylite.merchantaccess.repository.UniqueConstraints;
import com.paylite.merchantaccess.repository.UserRepository;
import com.paylite.merchantaccess.validation.PasswordPolicy;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Service
public class UserManagementService {

    private final MerchantRepository merchants;
    private final UserRepository users;
    private final LargeOffsetUserQuery largeOffsetUsers;
    private final RoleRepository roles;
    private final AuthenticationLocks locks;
    private final RefreshSessionRevocation revocations;
    private final AuditService audit;
    private final PasswordPolicy passwordPolicy;
    private final PasswordEncoder passwordEncoder;
    private final Clock clock;

    public UserManagementService(MerchantRepository merchants, UserRepository users, LargeOffsetUserQuery largeOffsetUsers,
                                 RoleRepository roles,
                                 AuthenticationLocks locks, RefreshSessionRevocation revocations, AuditService audit,
                                 PasswordPolicy passwordPolicy, PasswordEncoder passwordEncoder, Clock clock) {
        this.merchants = merchants;
        this.users = users;
        this.largeOffsetUsers = largeOffsetUsers;
        this.roles = roles;
        this.locks = locks;
        this.revocations = revocations;
        this.audit = audit;
        this.passwordPolicy = passwordPolicy;
        this.passwordEncoder = passwordEncoder;
        this.clock = clock;
    }

    @Transactional
    public UserView create(Jwt principal, CreateUserRequest request) {
        var identity = Identity.from(principal);
        Merchant merchant = lockActiveMerchant(identity);
        User actor = locks.lockScopedUsers(identity.merchantId(), List.of(identity.actorId())).get(identity.actorId());
        Instant now = now();
        requireEligible(actor, identity, merchant, now);

        RoleType role = assignableRole(request.role());
        passwordPolicy.validate(request.password());
        if (users.existsByEmail(request.email())) {
            throw emailExists();
        }

        User created = saveUser(new User(merchant, findRole(role), request.email(),
                passwordEncoder.encode(request.password()), request.fullName(), now));
        record(identity, created.getId(), AuditEventType.USER_CREATED, null);
        return view(created);
    }

    // The eligibility checks and both page queries share one database snapshot.
    @Transactional(readOnly = true, isolation = Isolation.SERIALIZABLE)
    public UserPage list(Jwt principal, UserPageRequest request) {
        var identity = Identity.from(principal);
        Merchant merchant = merchants.findById(identity.merchantId()).orElseThrow(UserManagementService::denied);
        User actor = users.findByIdAndMerchantId(identity.actorId(), identity.merchantId()).orElse(null);
        requireEligible(actor, identity, merchant, now());

        var pageable = PageRequest.of(request.page(), request.size(), request.sort());
        if (pageable.getOffset() > Integer.MAX_VALUE) {
            long total = users.countByMerchantId(identity.merchantId());
            var content = largeOffsetUsers.findPage(identity.merchantId(), pageable).stream()
                    .map(UserManagementService::view).toList();
            return new UserPage(content, request.page(), request.size(), total, Math.ceilDiv(total, request.size()));
        }
        var results = users.findMerchantUsers(identity.merchantId(), null, null, pageable);
        return new UserPage(results.map(UserManagementService::view).getContent(), request.page(), request.size(),
                results.getTotalElements(), Math.ceilDiv(results.getTotalElements(), request.size()));
    }

    @Transactional
    public UserView update(Jwt principal, UUID targetId, UpdateUserRequest request) {
        var identity = Identity.from(principal);
        var edit = lockTarget(identity, targetId);
        User target = edit.user();
        Instant now = edit.now();
        String name = request.getFullName();
        String email = request.getEmail();
        String role = request.getRole();
        if (name == null && email == null && role == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR,
                    "At least one writable field is required");
        }

        RoleType previous = target.getRole().getName();
        RoleType requested = role == null ? previous : assignableRole(role);
        boolean roleChanged = requested != previous;
        Role replacement = roleChanged ? findRole(requested) : null;
        if (roleChanged && previous == RoleType.MERCHANT_ADMIN) {
            protectAdmin(identity, target);
        }

        boolean emailChanged = email != null && !email.equals(target.getEmail());
        if (emailChanged && users.existsByEmailAndIdNot(email, targetId)) {
            throw emailExists();
        }
        if (name != null && !name.equals(target.getFullName())) {
            target.changeFullName(name, now);
        }
        if (emailChanged) {
            target.changeEmail(email, now);
        }
        if (roleChanged) {
            target.changeRole(replacement, now);
        }
        if (emailChanged) {
            saveUser(target);
        }
        UserView response = view(target);

        if (roleChanged) {
            // Bulk revocation flushes the user changes and clears the context. Audit joins the same transaction.
            revocations.revokeForLockedUser(targetId, now);
            record(identity, targetId, AuditEventType.ROLE_CHANGED,
                    "previousRole=" + previous + ", resultingRole=" + requested);
        }
        return response;
    }

    @Transactional
    public void disable(Jwt principal, UUID targetId) {
        var identity = Identity.from(principal);
        var edit = lockTarget(identity, targetId);
        User target = edit.user();
        if (!target.isEnabled()) {
            return;
        }
        protectAdmin(identity, target);
        target.disable(edit.now());
        revocations.revokeForLockedUser(targetId, edit.now());
        record(identity, targetId, AuditEventType.USER_DISABLED, "previousEnabled=true, resultingEnabled=false");
    }

    private LockedTarget lockTarget(Identity identity, UUID targetId) {
        Merchant merchant = lockActiveMerchant(identity);
        var locked = locks.lockScopedUsers(identity.merchantId(), List.of(identity.actorId(), targetId));
        Instant now = now();
        requireEligible(locked.get(identity.actorId()), identity, merchant, now);
        User target = locked.get(targetId);
        if (target == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, ErrorCode.USER_NOT_FOUND, "User not found");
        }
        return new LockedTarget(target, now);
    }

    private Merchant lockActiveMerchant(Identity identity) {
        return merchants.findByIdForUpdate(identity.merchantId())
                .filter(merchant -> merchant.getStatus() == MerchantStatus.ACTIVE)
                .orElseThrow(UserManagementService::denied);
    }

    private static void requireEligible(User user, Identity identity, Merchant merchant, Instant now) {
        if (merchant.getStatus() != MerchantStatus.ACTIVE || user == null || !user.isEnabled()
                || user.isLocked(now) || !identity.merchantId().equals(AuthenticationLocks.merchantId(user))
                || user.getRole().getName() != RoleType.MERCHANT_ADMIN
                || user.getRole().getPermissions().stream().noneMatch(permission -> "USER_MANAGE".equals(permission.getName()))) {
            throw denied();
        }
    }

    private void protectAdmin(Identity identity, User target) {
        if (identity.actorId().equals(target.getId())) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.SELF_ADMIN_CHANGE,
                    "Administrators cannot disable or demote themselves");
        }
        // The merchant lock serializes all administrator-count changes in this tenant.
        if (target.isEnabled() && target.getRole().getName() == RoleType.MERCHANT_ADMIN
                && users.countEnabledAdmins(identity.merchantId()) <= 1) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCode.LAST_ADMIN_REQUIRED,
                    "At least one enabled merchant administrator is required");
        }
    }

    private Role findRole(RoleType role) {
        return roles.findByName(role).orElseThrow(() -> new IllegalStateException("Merchant role missing"));
    }

    private static RoleType assignableRole(String role) {
        return switch (role) {
            case "MERCHANT_ADMIN" -> RoleType.MERCHANT_ADMIN;
            case "MERCHANT_STAFF" -> RoleType.MERCHANT_STAFF;
            case "PLATFORM_ADMIN" -> throw new ApiException(HttpStatus.FORBIDDEN, ErrorCode.ROLE_ASSIGNMENT_FORBIDDEN,
                    "Role cannot be assigned");
            default -> throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCode.VALIDATION_ERROR, "Invalid role");
        };
    }

    private User saveUser(User user) {
        try {
            return users.saveAndFlush(user);
        } catch (DataIntegrityViolationException exception) {
            if (UniqueConstraints.isViolation(exception, "uq_users_email")) {
                throw emailExists();
            }
            throw exception;
        }
    }

    private void record(Identity identity, UUID targetId, AuditEventType event, String details) {
        audit.record(event, AuditOutcome.SUCCESS, identity.actorId(), identity.merchantId(), "USER", targetId, details);
    }

    private static UserView view(User user) {
        return new UserView(user.getId(), AuthenticationLocks.merchantId(user), user.getFullName(), user.getEmail(),
                user.getRole().getName(), user.isEnabled(), user.getCreatedAt(), user.getUpdatedAt());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private static ApiException emailExists() {
        return new ApiException(HttpStatus.CONFLICT, ErrorCode.USER_EMAIL_EXISTS, "User email already exists");
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Access denied");
    }

    private record LockedTarget(User user, Instant now) {
    }

    private record Identity(UUID actorId, UUID merchantId) {
        static Identity from(Jwt principal) {
            String merchantId = principal.getClaimAsString("merchantId");
            if (merchantId == null) {
                throw denied();
            }
            return new Identity(UUID.fromString(principal.getClaimAsString("userId")), UUID.fromString(merchantId));
        }
    }
}
