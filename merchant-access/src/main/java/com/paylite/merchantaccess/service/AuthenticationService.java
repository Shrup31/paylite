package com.paylite.merchantaccess.service;

import com.paylite.merchantaccess.dto.request.LoginRequest;
import com.paylite.merchantaccess.dto.response.TokenPair;
import com.paylite.merchantaccess.entity.Permission;
import com.paylite.merchantaccess.entity.RefreshToken;
import com.paylite.merchantaccess.entity.User;
import com.paylite.merchantaccess.enums.AuditEventType;
import com.paylite.merchantaccess.enums.AuditOutcome;
import com.paylite.merchantaccess.enums.MerchantStatus;
import com.paylite.merchantaccess.enums.RoleType;
import com.paylite.merchantaccess.repository.RefreshTokenRepository;
import com.paylite.merchantaccess.repository.UserRepository;
import com.paylite.merchantaccess.security.AccessTokens;
import com.paylite.merchantaccess.security.TokenProperties;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static com.paylite.merchantaccess.service.AuthenticationLocks.merchantId;

@Service
public class AuthenticationService {

    private enum Reason {
        UNKNOWN_IDENTITY, DISABLED, LOCKED, INELIGIBLE_SCOPE, INCORRECT_PASSWORD, FAILURE_THRESHOLD,
        REVOKED_TOKEN, SESSION_REVOKED
    }

    private record LockedSession(User user, RefreshToken token) {
    }

    private final UserRepository users;
    private final RefreshTokenRepository tokens;
    private final AuthenticationLocks locks;
    private final AuditService audit;
    private final PasswordEncoder encoder;
    private final AccessTokens accessTokens;
    private final TokenProperties properties;
    private final Clock clock;
    private final SecureRandom random = new SecureRandom();
    private final String dummyHash;

    public AuthenticationService(UserRepository users, RefreshTokenRepository tokens, AuthenticationLocks locks,
                                 AuditService audit, PasswordEncoder encoder, AccessTokens accessTokens,
                                 TokenProperties properties, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.locks = locks;
        this.audit = audit;
        this.encoder = encoder;
        this.accessTokens = accessTokens;
        this.properties = properties;
        this.clock = clock;
        this.dummyHash = encoder.encode(generateRefreshToken());
    }

    // A denial is returned as data so failed attempts and audits commit before the controller returns 401.
    @Transactional
    public Optional<TokenPair> login(LoginRequest request) {
        var user = users.findAuthCandidateByEmail(request.email()).flatMap(locks::lockIdentity)
                .filter(candidate -> candidate.getEmail().equals(request.email()));
        if (user.isEmpty()) {
            encoder.matches(request.password(), dummyHash);
            audit.record(AuditEventType.LOGIN_FAILED, AuditOutcome.FAILURE, null, null,
                    "USER", null, Reason.UNKNOWN_IDENTITY.name());
            return Optional.empty();
        }

        User account = user.get();
        Instant now = now();
        account.clearExpiredLock(now);
        Reason denial = eligibilityFailure(account, now);
        if (denial != null) {
            encoder.matches(request.password(), dummyHash);
            loginFailure(account, denial);
            return Optional.empty();
        }
        if (!encoder.matches(request.password(), account.getPasswordHash())) {
            boolean locked = account.recordFailedLogin(now);
            loginFailure(account, Reason.INCORRECT_PASSWORD);
            if (locked) {
                audit.record(AuditEventType.ACCOUNT_LOCKED, AuditOutcome.SUCCESS, account.getId(),
                        merchantId(account), "USER", account.getId(), Reason.FAILURE_THRESHOLD.name());
            }
            return Optional.empty();
        }

        account.recordSuccessfulLogin(now);
        Instant issuedAt = now.truncatedTo(ChronoUnit.SECONDS);
        TokenPair pair = issuePair(account, UUID.randomUUID(), issuedAt, issuedAt.plus(properties.refreshLifetime()));
        audit.record(AuditEventType.LOGIN_SUCCESS, AuditOutcome.SUCCESS, account.getId(),
                merchantId(account), "USER", account.getId(), null);
        return Optional.of(pair);
    }

    @Transactional
    public Optional<TokenPair> refresh(String rawToken) {
        var locked = lockSession(rawToken);
        if (locked.isEmpty()) {
            return Optional.empty();
        }
        User user = locked.get().user();
        RefreshToken previous = locked.get().token();
        Instant now = now();
        if (previous.isRevoked()) {
            audit.record(AuditEventType.REFRESH_TOKEN_REUSE_DETECTED, AuditOutcome.FAILURE,
                    user.getId(), merchantId(user), "REFRESH_SESSION", previous.getSessionId(),
                    Reason.REVOKED_TOKEN.name());
            return Optional.empty();
        }
        if (previous.isExpired(now) || now.isBefore(previous.getIssuedAt()) || eligibilityFailure(user, now) != null) {
            return Optional.empty();
        }

        user.clearExpiredLock(now);
        previous.revoke(now);
        return Optional.of(issuePair(user, previous.getSessionId(), now, previous.getExpiresAt()));
    }

    @Transactional
    public void logout(String rawToken) {
        lockSession(rawToken).ifPresent(locked -> {
            UUID userId = locked.user().getId();
            UUID tenantId = merchantId(locked.user());
            UUID sessionId = locked.token().getSessionId();
            if (tokens.revokeAllBySessionId(sessionId, now()) > 0) {
                audit.record(AuditEventType.LOGOUT, AuditOutcome.SUCCESS, userId, tenantId,
                        "REFRESH_SESSION", sessionId, Reason.SESSION_REVOKED.name());
            }
        });
    }

    private Optional<LockedSession> lockSession(String rawToken) {
        String hash = hashRefreshToken(rawToken);
        // Scalar candidates never populate the persistence context with pre-lock entity state.
        return tokens.findSessionCandidate(hash).flatMap(candidate ->
                locks.lockIdentity(candidate).flatMap(user ->
                        tokens.findByIdForUpdate(candidate.getTokenId())
                                .filter(token -> token.getUser().getId().equals(user.getId())
                                        && token.getTokenHash().equals(hash))
                                .map(token -> new LockedSession(user, token))));
    }

    private static Reason eligibilityFailure(User user, Instant now) {
        if (!user.isEnabled()) {
            return Reason.DISABLED;
        }
        if (user.isLocked(now)) {
            return Reason.LOCKED;
        }
        boolean platform = user.getRole().getName() == RoleType.PLATFORM_ADMIN;
        boolean allowed = platform ? user.getMerchant() == null
                : user.getMerchant() != null && user.getMerchant().getStatus() == MerchantStatus.ACTIVE;
        return allowed ? null : Reason.INELIGIBLE_SCOPE;
    }

    private TokenPair issuePair(User user, UUID sessionId, Instant refreshIssuedAt, Instant sessionExpiry) {
        Instant issuedAt = refreshIssuedAt.truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = issuedAt.plus(properties.accessLifetime());
        if (sessionExpiry.isBefore(expiresAt)) {
            expiresAt = sessionExpiry;
        }
        var role = user.getRole();
        var permissions = role.getPermissions().stream().map(Permission::getName).toList();
        String accessToken = accessTokens.issue(user.getId(), merchantId(user), role.getName(),
                permissions, issuedAt, expiresAt);
        String rawRefresh = generateRefreshToken();
        tokens.save(new RefreshToken(user, sessionId, hashRefreshToken(rawRefresh), refreshIssuedAt, sessionExpiry));
        return new TokenPair(accessToken, rawRefresh, "Bearer", expiresAt.getEpochSecond() - issuedAt.getEpochSecond());
    }

    private void loginFailure(User account, Reason reason) {
        audit.record(AuditEventType.LOGIN_FAILED, AuditOutcome.FAILURE, account.getId(),
                merchantId(account), "USER", account.getId(), reason.name());
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MICROS);
    }

    private String generateRefreshToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String hashRefreshToken(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }
}
