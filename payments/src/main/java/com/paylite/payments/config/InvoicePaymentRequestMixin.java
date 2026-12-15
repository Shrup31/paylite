package com.paylite.payments.config;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.paylite.payments.generated.dto.InvoicePaymentRequest;
import com.paylite.payments.generated.dto.InvoicePaymentRequestOneOf;
import com.paylite.payments.generated.dto.InvoicePaymentRequestOneOf1;
import org.springframework.boot.jackson.JacksonMixin;

// Resolves generated invoice request subtypes using the payment method.
@JacksonMixin(InvoicePaymentRequest.class)
@JsonTypeInfo(
        use = JsonTypeInfo.Id.NAME,
        include = JsonTypeInfo.As.EXISTING_PROPERTY,
        property = "method",
        visible = true
)
@JsonSubTypes({
        @JsonSubTypes.Type(
                value = InvoicePaymentRequestOneOf.class,
                name = "CARD"
        ),
        @JsonSubTypes.Type(
                value = InvoicePaymentRequestOneOf1.class,
                name = "UPI"
        )
})
public abstract class InvoicePaymentRequestMixin {
}