package com.paylite.payments;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.paylite.payments.repository.RefundRepository;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@AutoConfigureMockMvc
class PaymentRefundIntegrationTest {

  private static final String BASE_URL = "/api/payments";

  private static final String MERCHANT_A = "550e8400-e29b-41d4-a716-446655440000";

  private static final String MERCHANT_B = "550e8400-e29b-41d4-a716-446655440001";

  private static final String USER_ID = "11111111-1111-4111-8111-111111111111";

  @Autowired
  private MockMvc mockMvc;

  @Autowired
  private ObjectMapper objectMapper;

  @Autowired
  private RefundRepository refundRepository;

  // Generate a unique key for each independent operation.
  private String newKey() {
    return UUID.randomUUID().toString();
  }

  // Create a payment owned by Merchant A.
  private String createPayment(String method, String amount) throws Exception {

    String body = """
        {
            "amount": %s,
            "currency": "INR",
            "method": "%s",
            "merchantReference": "%s"
        }
        """.formatted(amount, method, newKey());

    MvcResult result = mockMvc.perform(post(BASE_URL).with(jwt().jwt(token -> token.claim("userId", USER_ID)
                .claim("merchantId", MERCHANT_A).claim("role", "MERCHANT_ADMIN"))
            .authorities(new SimpleGrantedAuthority("PAYMENT_CREATE"))).header("Idempotency-Key", newKey())
        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated()).andReturn();

    return objectMapper.readTree(result.getResponse().getContentAsString()).get("paymentId").asString();
  }

  // Confirm a payment using successful simulated credentials.
  private String capturePayment(String method, String amount) throws Exception {

    String paymentId = createPayment(method, amount);

    String body;

    if ("CARD".equals(method)) {
      body = """
          {
              "card": {
                  "number": "4111111111111111",
                  "expiryMonth": 12,
                  "expiryYear": 2099,
                  "cvv": "123"
              }
          }
          """;
    } else {
      body = """
          {
              "upi": {
                  "upiId": "success@bank"
              }
          }
          """;
    }

    mockMvc.perform(post(BASE_URL + "/" + paymentId + "/confirm").with(jwt().jwt(token -> token.claim("userId",
                        USER_ID)
                    .claim("merchantId", MERCHANT_A).claim("role", "MERCHANT_ADMIN"))
                .authorities(new SimpleGrantedAuthority("PAYMENT_CREATE"))).header("Idempotency-Key",
                newKey())
            .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("CAPTURED"));

    return paymentId;
  }

  // Execute an authenticated refund request.
  private MvcResult refund(String paymentId, String amount, String key) throws Exception {

    return mockMvc.perform(post(BASE_URL + "/" + paymentId + "/refund").with(jwt().jwt(token -> token.claim(
                    "userId", USER_ID)
                .claim("merchantId", MERCHANT_A).claim("role", "MERCHANT_ADMIN"))
            .authorities(new SimpleGrantedAuthority("REFUND_CREATE"))).header("Idempotency-Key", key)
        .contentType(MediaType.APPLICATION_JSON).content("""
            {"amount": %s}
            """.formatted(amount))).andReturn();
  }

  // Verify a monetary field without scale-sensitive comparison.
  private void assertMoney(MvcResult result, String field, String expected) throws Exception {

    String actual = objectMapper.readTree(result.getResponse().getContentAsString()).get(field).asString();

    assertEquals(0, new BigDecimal(expected).compareTo(new BigDecimal(actual)));
  }

  private void assertField(MvcResult result, String field, String expected) throws Exception {

    assertEquals(expected, objectMapper.readTree(result.getResponse().getContentAsString()).get(field).asString());
  }

  @ParameterizedTest
  @ValueSource(strings = {"CARD", "UPI"})
  void shouldCompleteFullRefundWithoutReversingFee(String method) throws Exception {

    String paymentId = capturePayment(method, "1000.00");

    MvcResult result = refund(paymentId, "1000.00", newKey());

    assertEquals(200, result.getResponse().getStatus());

    assertMoney(result, "amount", "1000.00");
    assertMoney(result, "fee", "0.00");
    assertMoney(result, "netAmount", "1000.00");
    assertMoney(result, "remainingRefundableAmount", "0.00");

    assertField(result, "paymentStatus", "REFUNDED");
  }

  @Test
  void shouldCompletePartialRefundWithoutReversingFee() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");

    MvcResult result = refund(paymentId, "400.00", newKey());

    assertEquals(200, result.getResponse().getStatus());

    assertMoney(result, "fee", "0.00");
    assertMoney(result, "netAmount", "400.00");
    assertMoney(result, "totalRefundedAmount", "400.00");
    assertMoney(result, "remainingRefundableAmount", "600.00");

    assertField(result, "paymentStatus", "PARTIALLY_REFUNDED");
  }

  @Test
  void shouldCompleteMultiplePartialRefunds() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");

    MvcResult first = refund(paymentId, "400.00", newKey());
    MvcResult second = refund(paymentId, "300.00", newKey());
    MvcResult third = refund(paymentId, "300.00", newKey());

    assertEquals(200, first.getResponse().getStatus());
    assertEquals(200, second.getResponse().getStatus());
    assertEquals(200, third.getResponse().getStatus());

    assertMoney(first, "fee", "0.00");
    assertMoney(second, "fee", "0.00");
    assertMoney(third, "fee", "0.00");

    assertMoney(third, "totalRefundedAmount", "1000.00");
    assertMoney(third, "remainingRefundableAmount", "0.00");

    assertField(third, "paymentStatus", "REFUNDED");
  }

  @Test
  void shouldRejectExcessiveRefund() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");

    MvcResult first = refund(paymentId, "700.00", newKey());

    assertEquals(200, first.getResponse().getStatus());

    MvcResult result = refund(paymentId, "400.00", newKey());

    assertEquals(409, result.getResponse().getStatus());

    assertField(result, "code", "REFUND_AMOUNT_EXCEEDED");
  }

  @Test
  void shouldReturnOriginalResponseForDuplicateRefund() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");
    String key = newKey();

    MvcResult first = refund(paymentId, "400.00", key);
    MvcResult second = refund(paymentId, "400.00", key);

    assertEquals(200, first.getResponse().getStatus());
    assertEquals(200, second.getResponse().getStatus());

    assertEquals(objectMapper.readTree(first.getResponse()
        .getContentAsString()), objectMapper.readTree(second.getResponse().getContentAsString()));

    assertEquals(0,
        new BigDecimal("400.00").compareTo(refundRepository.sumRefundedAmount(UUID.fromString(paymentId))));
  }

  @Test
  void shouldRejectIdempotencyConflict() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");
    String key = newKey();

    MvcResult first = refund(paymentId, "400.00", key);

    assertEquals(200, first.getResponse().getStatus());

    MvcResult result = refund(paymentId, "200.00", key);

    assertEquals(409, result.getResponse().getStatus());

    assertField(result, "code", "IDEMPOTENCY_CONFLICT");
  }

  @Test
  void shouldRejectRefundAfterFullRefund() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");

    MvcResult first = refund(paymentId, "1000.00", newKey());

    assertEquals(200, first.getResponse().getStatus());

    MvcResult result = refund(paymentId, "100.00", newKey());

    assertEquals(409, result.getResponse().getStatus());

    assertField(result, "code", "INVALID_PAYMENT_STATUS");
  }

  @Test
  void shouldRejectRefundBeforeCapture() throws Exception {

    String paymentId = createPayment("CARD", "1000.00");

    MvcResult result = refund(paymentId, "100.00", newKey());

    assertEquals(409, result.getResponse().getStatus());

    assertField(result, "code", "INVALID_PAYMENT_STATUS");
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "-100", "0.001", "null"})
  void shouldRejectInvalidRefundAmount(String amount) throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");

    MvcResult result = refund(paymentId, amount, newKey());

    assertEquals(400, result.getResponse().getStatus());
  }

  @Test
  void shouldMaintainDecimalAccuracy() throws Exception {

    String paymentId = capturePayment("CARD", "1.00");

    for (int i = 0; i < 4; i++) {

      MvcResult result = refund(paymentId, "0.25", newKey());

      assertEquals(200, result.getResponse().getStatus());

      assertMoney(result, "fee", "0.00");
      assertMoney(result, "netAmount", "0.25");

      if (i == 3) {
        assertField(result, "paymentStatus", "REFUNDED");
        assertMoney(result, "remainingRefundableAmount", "0.00");
      }
    }

    assertEquals(0, BigDecimal.ONE.compareTo(refundRepository.sumRefundedAmount(UUID.fromString(paymentId))));
  }

  @Test
  void shouldPreventCrossMerchantRefund() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");

    mockMvc.perform(post(BASE_URL + "/" + paymentId + "/refund").with(jwt().jwt(token -> token.claim("userId",
                    USER_ID)
                .claim("merchantId", MERCHANT_B).claim("role", "MERCHANT_ADMIN"))
            .authorities(new SimpleGrantedAuthority("REFUND_CREATE"))).header("Idempotency-Key", newKey())
        .contentType(MediaType.APPLICATION_JSON).content("""
            {"amount": 100.00}
            """)).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
  }

  @Test
  void shouldRejectMissingRefundPermission() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");

    mockMvc.perform(post(BASE_URL + "/" + paymentId + "/refund").with(jwt().jwt(token -> token.claim("userId",
                    USER_ID)
                .claim("merchantId", MERCHANT_A).claim("role", "MERCHANT_STAFF"))
            .authorities(new SimpleGrantedAuthority("PAYMENT_READ"))).header("Idempotency-Key", newKey())
        .contentType(MediaType.APPLICATION_JSON).content("""
            {"amount": 100.00}
            """)).andExpect(status().isForbidden());
  }

  @Test
  void shouldRejectUnauthenticatedRefund() throws Exception {

    mockMvc.perform(post(BASE_URL + "/" + newKey() + "/refund").header("Idempotency-Key", newKey())
        .contentType(MediaType.APPLICATION_JSON).content("""
            {"amount": 100.00}
            """)).andExpect(status().isUnauthorized());
  }

  @Test
  void shouldPreventConcurrentExcessiveRefunds() throws Exception {

    String paymentId = capturePayment("CARD", "1000.00");

    ExecutorService executor = Executors.newFixedThreadPool(2);

    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);

    try {

      // Prepare two independent refund requests.
      Future<MvcResult> first = executor.submit(() -> {
        ready.countDown();

        if (!start.await(10, TimeUnit.SECONDS)) {
          throw new IllegalStateException("Start timed out.");
        }

        return refund(paymentId, "700.00", newKey());
      });

      Future<MvcResult> second = executor.submit(() -> {
        ready.countDown();

        if (!start.await(10, TimeUnit.SECONDS)) {
          throw new IllegalStateException("Start timed out.");
        }

        return refund(paymentId, "700.00", newKey());
      });

      assertTrue(ready.await(10, TimeUnit.SECONDS));

      // Release both requests at the same time.
      start.countDown();

      MvcResult firstResult = first.get(20, TimeUnit.SECONDS);
      MvcResult secondResult = second.get(20, TimeUnit.SECONDS);

      int firstStatus = firstResult.getResponse().getStatus();
      int secondStatus = secondResult.getResponse().getStatus();

      // Exactly one refund must succeed.
      assertTrue((firstStatus == 200 && secondStatus == 409) || (firstStatus == 409 && secondStatus == 200),
          "Expected one successful refund and one conflict.");

      MvcResult successful = firstStatus == 200 ? firstResult : secondResult;

      MvcResult rejected = firstStatus == 409 ? firstResult : secondResult;

      String code = objectMapper.readTree(rejected.getResponse().getContentAsString()).get("code").asString();
      assertTrue("REFUND_AMOUNT_EXCEEDED".equals(code) || "REFUND_PENDING".equals(code));

      assertMoney(successful, "fee", "0.00");
      assertMoney(successful, "netAmount", "700.00");
      assertMoney(successful, "remainingRefundableAmount", "300.00");

      // Verify the actual persisted refund total.
      BigDecimal total = refundRepository.sumRefundedAmount(UUID.fromString(paymentId));

      assertEquals(0, new BigDecimal("700.00").compareTo(total));

    } finally {
      executor.shutdownNow();
    }
  }

  // Verify the refund details and reverse chronological order for one payment.
  @Test
  void shouldReturnPaymentRefundHistory() throws Exception {
    String paymentId = capturePayment("CARD", "1000.00");

    MvcResult first = refund(paymentId, "200.00", newKey());
    assertEquals(200, first.getResponse().getStatus());
    MvcResult second = refund(paymentId, "300.00", newKey());
    assertEquals(200, second.getResponse().getStatus());

    String firstId = objectMapper.readTree(first.getResponse().getContentAsString()).get("refundId").asString();
    String secondId = objectMapper.readTree(second.getResponse().getContentAsString()).get("refundId").asString();

    MvcResult result = mockMvc.perform(get(BASE_URL + "/{paymentId}/refunds", paymentId)
            .with(jwt().jwt(token -> token.claim("userId", USER_ID)
                    .claim("merchantId", MERCHANT_A)
                    .claim("role", "MERCHANT_ADMIN"))
                .authorities(new SimpleGrantedAuthority("PAYMENT_READ"))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$").isArray())
        .andExpect(jsonPath("$.length()").value(2))
        .andReturn();

    var history = objectMapper.readTree(result.getResponse().getContentAsString());
    var newest = OffsetDateTime.parse(history.get(0).get("createdAt").asString()).toInstant();
    var oldest = OffsetDateTime.parse(history.get(1).get("createdAt").asString()).toInstant();
    assertTrue(!newest.isBefore(oldest));

    String returnedFirst = history.get(0).get("refundId").asString();
    String returnedSecond = history.get(1).get("refundId").asString();
    assertTrue((firstId.equals(returnedFirst) && secondId.equals(returnedSecond))
        || (secondId.equals(returnedFirst) && firstId.equals(returnedSecond)));

    for (var item : history) {
      String refundId = item.get("refundId").asString();
      BigDecimal expected = new BigDecimal(firstId.equals(refundId) ? "200.00" : "300.00");

      assertEquals(paymentId, item.get("paymentId").asString());
      assertEquals("INR", item.get("currency").asString());
      assertEquals(0, expected.compareTo(new BigDecimal(item.get("amount").asString())));
      assertEquals(0, BigDecimal.ZERO.compareTo(new BigDecimal(item.get("fee").asString())));
      assertEquals(0, expected.compareTo(new BigDecimal(item.get("netAmount").asString())));
    }
  }

  // Return an empty array when the payment has no refunds.
  @Test
  void shouldReturnEmptyRefundHistory() throws Exception {
    String paymentId = capturePayment("CARD", "1000.00");

    mockMvc.perform(get(BASE_URL + "/{paymentId}/refunds", paymentId)
            .with(jwt().jwt(token -> token.claim("userId", USER_ID)
                    .claim("merchantId", MERCHANT_A)
                    .claim("role", "MERCHANT_ADMIN"))
                .authorities(new SimpleGrantedAuthority("PAYMENT_READ"))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$").isArray())
        .andExpect(jsonPath("$.length()").value(0));
  }

  // Hide another merchant's payment and its refunds.
  @Test
  void shouldPreventCrossMerchantRefundHistoryAccess() throws Exception {
    String paymentId = capturePayment("CARD", "1000.00");
    MvcResult result = refund(paymentId, "200.00", newKey());
    assertEquals(200, result.getResponse().getStatus());

    mockMvc.perform(get(BASE_URL + "/{paymentId}/refunds", paymentId)
            .with(jwt().jwt(token -> token.claim("userId", USER_ID)
                    .claim("merchantId", MERCHANT_B)
                    .claim("role", "MERCHANT_ADMIN"))
                .authorities(new SimpleGrantedAuthority("PAYMENT_READ"))))
        .andExpect(status().isNotFound());
  }

  // Reject requests for an unknown payment.
  @Test
  void shouldRejectUnknownPaymentRefundHistory() throws Exception {
    mockMvc.perform(get(BASE_URL + "/{paymentId}/refunds", UUID.randomUUID())
            .with(jwt().jwt(token -> token.claim("userId", USER_ID)
                    .claim("merchantId", MERCHANT_A)
                    .claim("role", "MERCHANT_ADMIN"))
                .authorities(new SimpleGrantedAuthority("PAYMENT_READ"))))
        .andExpect(status().isNotFound());
  }

  // Refund creation permission alone does not grant read access.
  @Test
  void shouldRejectRefundHistoryWithoutReadPermission() throws Exception {
    mockMvc.perform(get(BASE_URL + "/{paymentId}/refunds", UUID.randomUUID())
            .with(jwt().jwt(token -> token.claim("userId", USER_ID)
                    .claim("merchantId", MERCHANT_A)
                    .claim("role", "MERCHANT_STAFF"))
                .authorities(new SimpleGrantedAuthority("REFUND_CREATE"))))
        .andExpect(status().isForbidden());
  }

  // Require authentication before reading refund history.
  @Test
  void shouldRejectUnauthenticatedRefundHistory() throws Exception {
    mockMvc.perform(get(BASE_URL + "/{paymentId}/refunds", UUID.randomUUID()))
        .andExpect(status().isUnauthorized());
  }

  // Reject malformed payment identifiers.
  @Test
  void shouldRejectInvalidPaymentIdForRefundHistory() throws Exception {
    mockMvc.perform(get(BASE_URL + "/invalid-id/refunds")
            .with(jwt().jwt(token -> token.claim("userId", USER_ID)
                    .claim("merchantId", MERCHANT_A)
                    .claim("role", "MERCHANT_ADMIN"))
                .authorities(new SimpleGrantedAuthority("PAYMENT_READ"))))
        .andExpect(status().isBadRequest());
  }
}
