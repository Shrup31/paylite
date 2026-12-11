package com.paylite.invoices.domain;

import com.paylite.invoices.exception.ApiException;
import org.springframework.http.HttpStatus;

public interface InvoiceState {

    InvoiceStatus status();

    default InvoiceStatus edit() {
        throw conflict("INVOICE_NOT_EDITABLE", "Only draft invoices can be edited");
    }

    default InvoiceStatus send() {
        throw conflict("INVOICE_CANNOT_BE_SENT", "Only draft invoices can be sent");
    }

    default InvoiceStatus pay() {
        throw conflict("INVOICE_NOT_PAYABLE", "This invoice cannot be paid");
    }

    default InvoiceStatus cancel() {
        throw conflict("INVOICE_CANNOT_BE_CANCELLED", "This invoice cannot be cancelled");
    }

    default InvoiceStatus overdue() {
        throw conflict("INVOICE_CANNOT_BE_OVERDUE", "This invoice cannot become overdue");
    }

    private static ApiException conflict(String code, String message) {
        return new ApiException(HttpStatus.CONFLICT, code, message);
    }
}
