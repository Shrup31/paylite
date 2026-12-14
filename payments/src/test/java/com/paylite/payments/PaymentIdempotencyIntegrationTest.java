package com.paylite.payments;

import com.paylite.payments.repository.PaymentRepository;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import tools.jackson.databind.ObjectMapper;

import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = "paylite.ledger.mode=fake")
@AutoConfigureMockMvc
class PaymentIdempotencyIntegrationTest {

    private static final String BASE_URL = "/api/payments";

    private static final String MERCHANT_A =
            "550e8400-e29b-41d4-a716-446655440000";

    private static final String MERCHANT_B =
            "550e8400-e29b-41d4-a716-446655440001";

    private static final String USER_ID =
            "11111111-1111-4111-8111-111111111111";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private PaymentRepository paymentRepository;

    // Verify sequential retries return the original payment.
    @Test
    void shouldReplayIdenticalRequest() throws Exception {

        String key = UUID.randomUUID().toString();
        long before = paymentRepository.count();

        MvcResult first = initiate(MERCHANT_A, key, "1000.00");
        MvcResult second = initiate(MERCHANT_A, key, "1000.00");

        assertEquals(201, first.getResponse().getStatus());
        assertEquals(201, second.getResponse().getStatus());

        assertEquals(paymentId(first), paymentId(second));
        assertEquals(before + 1, paymentRepository.count());
    }

    // Verify concurrent identical requests create only one payment.
    @Test
    void shouldReplayConcurrentRequests() throws Exception {

        String key = UUID.randomUUID().toString();
        long before = paymentRepository.count();

        ExecutorService executor =
                Executors.newFixedThreadPool(2);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        Callable<MvcResult> request = () -> {
            ready.countDown();

            if (!start.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                        "Concurrent test start timed out"
                );
            }

            return initiate(MERCHANT_A, key, "1000.00");
        };

        try {
            Future<MvcResult> first = executor.submit(request);
            Future<MvcResult> second = executor.submit(request);

            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();

            MvcResult firstResult =
                    first.get(20, TimeUnit.SECONDS);

            MvcResult secondResult =
                    second.get(20, TimeUnit.SECONDS);

            assertEquals(201, firstResult.getResponse().getStatus());
            assertEquals(201, secondResult.getResponse().getStatus());

            assertEquals(
                    paymentId(firstResult),
                    paymentId(secondResult)
            );

            assertEquals(before + 1, paymentRepository.count());

        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    // Verify a changed request cannot reuse an existing key.
    @Test
    void shouldRejectDifferentRequestWithSameKey() throws Exception {

        String key = UUID.randomUUID().toString();

        MvcResult first = initiate(MERCHANT_A, key, "1000.00");
        MvcResult second = initiate(MERCHANT_A, key, "2000.00");

        assertEquals(201, first.getResponse().getStatus());
        assertEquals(409, second.getResponse().getStatus());

        assertEquals(
                "IDEMPOTENCY_CONFLICT",
                objectMapper.readTree(
                        second.getResponse().getContentAsString()
                ).get("code").asString()
        );
    }

    // Verify idempotency keys are isolated between merchants.
    @Test
    void shouldIsolateMerchantKeys() throws Exception {

        String key = UUID.randomUUID().toString();

        MvcResult first = initiate(MERCHANT_A, key, "1000.00");
        MvcResult second = initiate(MERCHANT_B, key, "1000.00");

        assertEquals(201, first.getResponse().getStatus());
        assertEquals(201, second.getResponse().getStatus());

        assertNotEquals(paymentId(first), paymentId(second));
    }

    // Verify equivalent monetary values produce the same response.
    @Test
    void shouldNormalizeEquivalentAmounts() throws Exception {

        String key = UUID.randomUUID().toString();

        MvcResult first = initiate(MERCHANT_A, key, "1000");
        MvcResult second = initiate(MERCHANT_A, key, "1000.00");

        assertEquals(201, first.getResponse().getStatus());
        assertEquals(201, second.getResponse().getStatus());

        assertEquals(paymentId(first), paymentId(second));
    }

    private MvcResult initiate(
            String merchantId,
            String key,
            String amount
    ) throws Exception {

        String body = """
                {
                    "amount": %s,
                    "currency": "INR",
                    "method": "CARD",
                    "merchantReference": "ORDER-001"
                }
                """.formatted(amount);

        return mockMvc.perform(
                post(BASE_URL)
                        .with(jwt()
                                .jwt(token -> token
                                        .subject(USER_ID)
                                        .claim("userId", USER_ID)
                                        .claim("merchantId", merchantId)
                                        .claim("role", "MERCHANT_ADMIN"))
                                .authorities(
                                        new SimpleGrantedAuthority(
                                                "PAYMENT_CREATE"
                                        )
                                ))
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body)
        ).andReturn();
    }

    private String paymentId(MvcResult result) throws Exception {

        return objectMapper.readTree(
                result.getResponse().getContentAsString()
        ).get("paymentId").asString();
    }
}