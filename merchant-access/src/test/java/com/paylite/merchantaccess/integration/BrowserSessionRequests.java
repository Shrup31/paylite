package com.paylite.merchantaccess.integration;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.paylite.merchantaccess.dto.response.TokenPair;
import jakarta.servlet.http.Cookie;
import java.util.Arrays;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

final class BrowserSessionRequests {

  private BrowserSessionRequests() {
    // Utility class containing shared browser session test methods.
  }

  static MockHttpServletRequestBuilder restore(
      String secret,
      String correlation
  ) {

    return post("/api/v1/auth/browser/refresh")
        .header("X-Correlation-Id", correlation)
        .header("X-PayLite-Browser", "1")
        .cookie(new Cookie("PAYLITE_RT", secret));
  }

  static TokenPair pair(
      ObjectMapper json,
      ResultActions actions
  ) throws Exception {

    var result = actions.andExpect(status().isOk())
        .andReturn();

    var response = result.getResponse();

    byte[] bytes = response.getContentAsByteArray();

    if (result.getRequest().getRequestURI()
        .equals("/api/v1/auth/login")) {

      return json.readValue(bytes, TokenPair.class);
    }

    var body = json.readTree(bytes);

    if (body.has("refreshToken")
        || !body.hasNonNull("sessionRef")) {

      throw new AssertionError(
          "Unexpected browser session response"
      );
    }

    String header = response.getHeader(HttpHeaders.SET_COOKIE);

    String secret;

    if (header == null) {

      // A reused access token leaves the existing cookie unchanged.

      Cookie[] cookies = result.getRequest().getCookies();

      if (cookies == null) {
        throw new AssertionError("Missing refresh cookie");
      }

      secret = Arrays.stream(cookies)
          .filter(cookie ->
              "PAYLITE_RT".equals(cookie.getName()))
          .findFirst()
          .orElseThrow(() ->
              new AssertionError("Missing refresh cookie"))
          .getValue();

    } else {

      if (!header.startsWith("PAYLITE_RT=")
          || !header.contains("HttpOnly")
          || !header.contains("Secure")
          || !header.contains("SameSite=Strict")) {

        throw new AssertionError("Invalid refresh cookie");
      }

      secret = header.split(";", 2)[0]
          .substring("PAYLITE_RT=".length());
    }

    return new TokenPair(
        body.required("accessToken").asText(),
        secret,
        body.required("tokenType").asText(),
        body.required("expiresIn").asLong()
    );
  }
}