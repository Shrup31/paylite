package com.paylite.merchantaccess.service;

import static com.paylite.merchantaccess.service.AuthenticationLocks.merchantId;

import com.paylite.merchantaccess.dto.request.LoginRequest;
import com.paylite.merchantaccess.dto.response.TokenPair;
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
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthenticationService {

  private enum Reason {
    UNKNOWN_IDENTITY, DISABLED, LOCKED, INELIGIBLE_SCOPE, INCORRECT_PASSWORD, FAILURE_THRESHOLD,
    REVOKED_TOKEN, SESSION_REVOKED
  }

  private record LockedSession(User user, RefreshToken token) {

  }

  // Internal only. Never serialize the token pair into a browser response.
  public record Grant(TokenPair pair, UUID sessionId, Instant idleDeadline, Instant absoluteDeadline,
                      long idleTimeoutMs) {

    @Override
    public String toString() {
      return "Grant[REDACTED]";
    }
  }

  private final Duration idleTimeout;
  private final BrowserAccessCache cache;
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
      TokenProperties properties, Clock clock, BrowserAccessCache cache,
      @Value("${paylite.auth.session.idle-timeout}") Duration idleTimeout) {
    if (idleTimeout.isNegative() || idleTimeout.isZero() || idleTimeout.getNano() != 0) {
      throw new IllegalArgumentException("Idle timeout must be positive whole seconds");
    }
    this.idleTimeout = idleTimeout;
    this.cache = cache;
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
    return authenticate(request, false).map(Grant::pair);
  }

  @Transactional
  public Optional<Grant> browserLogin(LoginRequest request) {
    return authenticate(request, true);
  }

  private Optional<Grant> authenticate(LoginRequest request, boolean browser) {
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
    Grant grant = issue(account, UUID.randomUUID(), issuedAt, issuedAt.plus(properties.refreshLifetime()),
        browser, null);
    audit.record(AuditEventType.LOGIN_SUCCESS, AuditOutcome.SUCCESS, account.getId(),
        merchantId(account), "USER", account.getId(), null);
    return Optional.of(grant);
  }

  @Transactional
  public Optional<Grant> browserRefresh(String rawToken, String expectedSession) {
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
    if (!active(locked.get(), expectedSession, now)) {
      return Optional.empty();
    }

    user.clearExpiredLock(now);
    boolean restore = expectedSession == null;
    if (!restore) {
      previous.recordActivity(now);
    }
    var cached = cache.find(previous.getSessionId(), previous.getTokenHash(),
        BrowserAccessCache.Grants.current(user), now);
    // Avoid continuous rotation with short lifetimes (e.g. local timeout tests).
    long leadSeconds = Math.min(30, Math.min(properties.accessLifetime().toSeconds(),
        idleTimeout.toSeconds()) / 10);
    if (cached != null && (restore || cached.expiresAt().isAfter(now.plusSeconds(leadSeconds))
        || !cached.expiresAt().isBefore(previous.getExpiresAt()))) {
      long remaining = cached.expiresAt().getEpochSecond() - now.getEpochSecond();
      // Omitting the refresh value tells the controller to leave the cookie alone.
      return Optional.of(grant(previous, new TokenPair(cached.accessToken(), null, "Bearer", remaining)));
    }
    Instant deadline = earlier(previous.getExpiresAt(), previous.getLastActivityAt().plus(idleTimeout));
    if (deadline.getEpochSecond() <= now.getEpochSecond()) {
      return Optional.empty();
    }
    previous.revoke(now);
    return Optional.of(issue(user, previous.getSessionId(), now, previous.getExpiresAt(), true, previous));
  }

  private boolean active(LockedSession session, String expectedSession, Instant now) {
    RefreshToken token = session.token();
    return (expectedSession == null || token.getSessionId().toString().equals(expectedSession))
        && token.isUsable(now) && !now.isBefore(token.getIssuedAt())
        && !now.isBefore(token.getLastActivityAt())
        && now.isBefore(token.getLastActivityAt().plus(idleTimeout))
        // Do not grandfather an old seven-day credential into the shorter policy.
        && !token.getExpiresAt().isAfter(token.getIssuedAt().plus(properties.refreshLifetime()))
        && eligibilityFailure(session.user(), now) == null;
  }

  @Transactional
  public boolean recordActivity(String rawToken, String expectedSession) {
    var locked = lockSession(rawToken);
    Instant now = now();
    if (expectedSession == null || locked.isEmpty() || !active(locked.get(), expectedSession, now)) {
      return false;
    }
    locked.get().token().recordActivity(now);
    return true;
  }

  @Transactional
  public void logout(String rawToken) {
    revokeSession(rawToken, null);
  }

  @Transactional
  public boolean browserLogout(String rawToken, String expectedSession) {
    return expectedSession != null && revokeSession(rawToken, expectedSession);
  }

  private boolean revokeSession(String rawToken, String expectedSession) {
    var locked = lockSession(rawToken);
    if (locked.isEmpty()) {
      return false;
    }
    var session = locked.get();
    UUID sessionId = session.token().getSessionId();
    if (expectedSession != null && !sessionId.toString().equals(expectedSession)) {
      return false;
    }
    if (tokens.revokeAllBySessionId(sessionId, now()) > 0) {
      audit.record(AuditEventType.LOGOUT, AuditOutcome.SUCCESS, session.user().getId(),
          merchantId(session.user()), "REFRESH_SESSION", sessionId, Reason.SESSION_REVOKED.name());
    }
    cache.remove(sessionId);
    return true;
  }

  private Optional<LockedSession> lockSession(String rawToken) {
    if (rawToken == null || rawToken.isBlank()) {
      return Optional.empty();
    }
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

  private Grant issue(User user, UUID sessionId, Instant now, Instant sessionExpiry,
      boolean browser, RefreshToken previous) {
    String raw = generateRefreshToken();
    var token = new RefreshToken(user, sessionId, hashRefreshToken(raw), now, sessionExpiry);
    if (previous != null) {
      token.inheritActivity(previous);
    }
    Instant issuedAt = now.truncatedTo(ChronoUnit.SECONDS);
    Instant expiresAt = earlier(issuedAt.plus(properties.accessLifetime()),
        earlier(sessionExpiry, token.getLastActivityAt().plus(idleTimeout))).truncatedTo(ChronoUnit.SECONDS);
    var grants = BrowserAccessCache.Grants.current(user);
    String jwt = accessTokens.issue(grants.userId(), grants.merchantId(), grants.role(),
        grants.permissions(), issuedAt, expiresAt);
    tokens.save(token);
    if (browser) {
      cache.put(sessionId, new BrowserAccessCache.Entry(token.getTokenHash(), grants, jwt, expiresAt));
    }
    return grant(token, new TokenPair(jwt, raw, "Bearer", expiresAt.getEpochSecond() - issuedAt.getEpochSecond()));
  }

  private Grant grant(RefreshToken token, TokenPair pair) {
    return new Grant(pair, token.getSessionId(), token.getLastActivityAt().plus(idleTimeout),
        token.getExpiresAt(), idleTimeout.toMillis());
  }

  private static Instant earlier(Instant first, Instant second) {
    return first.isBefore(second) ? first : second;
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
