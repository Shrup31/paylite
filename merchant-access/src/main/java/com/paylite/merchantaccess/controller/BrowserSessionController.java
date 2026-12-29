package com.paylite.merchantaccess.controller;

import com.paylite.merchantaccess.enums.ErrorCode;
import com.paylite.merchantaccess.exception.ApiException;
import com.paylite.merchantaccess.generated.api.BrowserSessionApi;
import com.paylite.merchantaccess.generated.dto.BrowserAccess;
import com.paylite.merchantaccess.generated.dto.LoginRequest;
import com.paylite.merchantaccess.service.AuthenticationService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class BrowserSessionController implements BrowserSessionApi {

  private static final String COOKIE = "PAYLITE_RT";

  private static final Pattern SECRET =
      Pattern.compile("[A-Za-z0-9_-]{43}");

  private final AuthenticationService authentication;
  private final RequestValidator validator;
  private final HttpServletRequest request;
  private final Clock clock;
  private final String cookiePath;

  public BrowserSessionController(
      AuthenticationService authentication,
      RequestValidator validator,
      HttpServletRequest request,
      Clock clock,
      @Value("${paylite.auth.session.cookie-path}") String cookiePath
  ) {

    this.authentication = authentication;
    this.validator = validator;
    this.request = request;
    this.clock = clock;
    this.cookiePath = cookiePath;
  }

  // Login and create browser session
  @Override
  public ResponseEntity<BrowserAccess> browserLogin(
      LoginRequest body
  ) {

    requireBrowser();

    var input =
        new com.paylite.merchantaccess.dto.request.LoginRequest(
            body.getEmail(),
            body.getPassword()
        );

    return response(
        authentication.browserLogin(validator.validate(input))
            .orElseThrow(() ->
                new ApiException(
                    HttpStatus.UNAUTHORIZED,
                    ErrorCode.INVALID_CREDENTIALS,
                    "Invalid credentials"
                )
            )
    );
  }

  // Restore session or renew credentials when required
  @Override
  public ResponseEntity<BrowserAccess> browserRefresh(
      String sessionRef
  ) {

    requireBrowser();

    return response(
        authentication.browserRefresh(
            credential(),
            sessionRef
        ).orElseThrow(BrowserSessionController::invalid)
    );
  }

  // Update last activity without generating tokens
  @Override
  public ResponseEntity<Void> browserActivity(
      String sessionRef
  ) {

    requireBrowser();

    if (!authentication.recordActivity(
        credential(),
        sessionRef
    )) {
      throw invalid();
    }

    return ResponseEntity.noContent()
        .cacheControl(CacheControl.noStore())
        .build();
  }

  // Revoke session and remove browser cookie
  @Override
  public ResponseEntity<Void> browserLogout(
      String sessionRef
  ) {

    requireBrowser();

    if (!authentication.browserLogout(
        credential(),
        sessionRef
    )) {
      throw invalid();
    }

    return ResponseEntity.noContent()
        .cacheControl(CacheControl.noStore())
        .header(
            HttpHeaders.SET_COOKIE,
            cookie("").maxAge(0).build().toString()
        )
        .build();
  }

  // Validate browser request
  private void requireBrowser() {

    String site = request.getHeader("Sec-Fetch-Site");

    if (!"1".equals(request.getHeader("X-PayLite-Browser"))
        || (site != null && !"same-origin".equals(site))) {

      throw new ApiException(
          HttpStatus.FORBIDDEN,
          ErrorCode.ACCESS_DENIED,
          "Same-origin request required"
      );
    }
  }

  // Extract refresh token from HttpOnly cookie
  private String credential() {

    String secret = null;

    if (request.getCookies() != null) {

      for (Cookie candidate : request.getCookies()) {

        if (COOKIE.equals(candidate.getName())) {

          if (secret != null
              || candidate.getValue() == null
              || !SECRET.matcher(candidate.getValue()).matches()) {

            throw invalid();
          }

          secret = candidate.getValue();
        }
      }
    }

    if (secret == null) {
      throw invalid();
    }

    return secret;
  }

  private static ApiException invalid() {

    return new ApiException(
        HttpStatus.UNAUTHORIZED,
        ErrorCode.INVALID_REFRESH_TOKEN,
        "Sign in required"
    );
  }

  // Create a secure HttpOnly cookie
  private ResponseCookie.ResponseCookieBuilder cookie(
      String secret
  ) {

    return ResponseCookie.from(COOKIE, secret)
        .path(cookiePath)
        .httpOnly(true)
        .secure(true)
        .sameSite("Strict");
  }

  // Return access token and session information
  private ResponseEntity<BrowserAccess> response(
      AuthenticationService.Grant grant
  ) {

    var now = clock.instant();

    var pair = grant.pair();

    var response = ResponseEntity.ok()
        .cacheControl(CacheControl.noStore());

    // Update the cookie only when a new refresh token is issued.
    if (pair.refreshToken() != null) {

      response.header(
          HttpHeaders.SET_COOKIE,
          cookie(pair.refreshToken()).build().toString()
      );
    }

    return response.body(
        new BrowserAccess(
            pair.accessToken(),
            pair.tokenType(),
            pair.expiresIn(),
            grant.sessionId().toString(),
            Duration.between(now, grant.idleDeadline()).toMillis(),
            Duration.between(now, grant.absoluteDeadline()).toMillis(),
            grant.idleTimeoutMs()
        )
    );
  }
}