package com.paylite.ledger.service;

import com.paylite.ledger.dto.Requests.ReverseRequest;
import com.paylite.ledger.enums.Currency;
import com.paylite.ledger.enums.TransactionType;
import com.paylite.ledger.strategy.PostingTypes.PostingContext;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.assertThat;

class RequestFingerprintTest {
    private final UUID merchant = UUID.randomUUID();
    private PostingContext context(String amount, String fee, String net, String description) {
        return new PostingContext(merchant, Currency.INR, new BigDecimal(amount),
                new BigDecimal(fee), new BigDecimal(net), null, description);
    }

    @Test void normalizes_only_decimal_representation() {
        assertThat(RequestFingerprint.posting(TransactionType.REFUND, context("400.00", "8.0", "392.00", "refund")))
                .isEqualTo(RequestFingerprint.posting(TransactionType.REFUND, context("400", "8", "392.000", "refund")))
                .matches("[0-9a-f]{64}");
    }

    @Test void different_gross_and_fee_same_net_have_different_fingerprints() {
        assertThat(RequestFingerprint.posting(TransactionType.REFUND, context("400", "8", "392", "refund")))
                .isNotEqualTo(RequestFingerprint.posting(TransactionType.REFUND, context("392", "0", "392", "refund")));
    }

    @Test void null_empty_and_text_changes_are_distinct() {
        assertThat(RequestFingerprint.posting(TransactionType.CAPTURE, context("10","0","10",null)))
                .isNotEqualTo(RequestFingerprint.posting(TransactionType.CAPTURE, context("10","0","10","")));
        assertThat(RequestFingerprint.posting(TransactionType.CAPTURE, context("10","0","10","note")))
                .isNotEqualTo(RequestFingerprint.posting(TransactionType.CAPTURE, context("10","0","10"," note")));
    }

    @Test void reversal_identifies_original_transaction_and_reason() {
        UUID original = UUID.randomUUID();
        String fingerprint = RequestFingerprint.reversal(original, new ReverseRequest("correction"));
        assertThat(fingerprint).isNotEqualTo(RequestFingerprint.reversal(UUID.randomUUID(),new ReverseRequest("correction")));
        assertThat(fingerprint).isNotEqualTo(RequestFingerprint.reversal(original,new ReverseRequest("another reason")));
    }
}
