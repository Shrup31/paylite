package com.paylite.payments.integration.ledger;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestLedgerClientTest {

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            " ", "/api/v1", "localhost:8083", "http:///ledger", "ftp://ledger",
            "http://bad host", "http://ledger:0", "http://ledger:65536",
            "https://user:private@ledger", "https://ledger?key=private", "https://ledger#private"
    })
    void rejectsInvalidUrlBeforeAnyPayment(String baseUrl) {
        IllegalArgumentException failure = assertThrows(
                IllegalArgumentException.class, () -> client(baseUrl)
        );
        assertTrue(failure.getMessage().contains("PAYLITE_LEDGER_BASE_URL"));
        assertFalse(failure.getMessage().contains("private"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://127.0.0.1:8083", "https://ledger.example.org/gateway/"})
    void acceptsLocalAndRemoteLedgerUrls(String baseUrl) {
        assertDoesNotThrow(() -> client(baseUrl));
    }

    private RestLedgerClient client(String baseUrl) {
        return new RestLedgerClient(
                baseUrl, "test-token", Duration.ofSeconds(3), Duration.ofSeconds(5)
        );
    }
}
