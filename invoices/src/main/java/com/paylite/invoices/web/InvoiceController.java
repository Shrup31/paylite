
package com.paylite.invoices.web;

import com.paylite.invoices.domain.InvoiceStatus;
import com.paylite.invoices.dto.InvoiceRequest;
import com.paylite.invoices.dto.InvoiceResponse;
import com.paylite.invoices.dto.PageResponse;
import com.paylite.invoices.dto.SendInvoiceResponse;
import com.paylite.invoices.exception.ApiException;
import com.paylite.invoices.service.InvoiceService;
import com.paylite.invoices.service.InvoicePdfService;

import jakarta.validation.Valid;

import org.springframework.data.domain.Sort;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.UUID;

@RestController
@RequestMapping("/api/invoices")
public class InvoiceController {

    private final InvoiceService invoiceService;
    private final InvoicePdfService invoicePdfService;

    public InvoiceController(
            InvoiceService invoiceService,
            InvoicePdfService invoicePdfService) {
        this.invoiceService = invoiceService;
        this.invoicePdfService = invoicePdfService;
    }

    @GetMapping("/{invoiceId}/pdf")
    @PreAuthorize("hasAuthority('INVOICE_READ')")
    public ResponseEntity<byte[]> downloadPdf(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID invoiceId) {

        InvoiceResponse invoice =
                invoiceService.get(merchantId(jwt), invoiceId);

        byte[] pdf = invoicePdfService.generate(invoice);

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"invoice-" + invoiceId + ".pdf\"")
                .contentLength(pdf.length)
                .body(pdf);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAuthority('INVOICE_CREATE')")
    public InvoiceResponse create(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody InvoiceRequest request) {
        return invoiceService.create(merchantId(jwt), request);
    }

    @PutMapping("/{invoiceId}")
    @PreAuthorize("hasAuthority('INVOICE_UPDATE')")
    public InvoiceResponse update(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID invoiceId,
            @Valid @RequestBody InvoiceRequest request) {
        return invoiceService.update(merchantId(jwt), invoiceId, request);
    }

    @PostMapping("/{invoiceId}/send")
    @PreAuthorize("hasAuthority('INVOICE_SEND')")
    public SendInvoiceResponse send(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID invoiceId) {
        return invoiceService.send(merchantId(jwt), invoiceId);
    }

    @GetMapping("/{invoiceId}")
    @PreAuthorize("hasAuthority('INVOICE_READ')")
    public InvoiceResponse get(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID invoiceId) {
        return invoiceService.get(merchantId(jwt), invoiceId);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('INVOICE_READ')")
    public PageResponse<InvoiceResponse> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) InvoiceStatus status,
            @RequestParam(required = false) String customer,
            @RequestParam(required = false) LocalDate dueFrom,
            @RequestParam(required = false) LocalDate dueTo,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "DESC") Sort.Direction sortDirection,
            @RequestParam(required = false) String sort) {
        if (sort != null) {
            if (!sort.matches("(createdAt|dueDate|total|status|customerName),(asc|desc|ASC|DESC)")) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SORT_FIELD",
                        "Invalid sorting parameter");
            }
            String[] parts = sort.split(",");
            sortBy = parts[0];
            sortDirection = Sort.Direction.fromString(parts[1]);
        }
        return invoiceService.list(
                merchantId(jwt), status, customer, dueFrom, dueTo,
                page, size, sortBy, sortDirection);
    }

    @PostMapping("/{invoiceId}/cancel")
    @PreAuthorize("hasAuthority('INVOICE_CANCEL')")
    public InvoiceResponse cancel(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID invoiceId) {
        return invoiceService.cancel(merchantId(jwt), invoiceId);
    }

    private UUID merchantId(Jwt jwt) {
        String claim = jwt.getClaimAsString("merchantId");
        if (claim == null) {
            throw new AccessDeniedException("A merchant identity is required for invoice operations");
        }
        try {
            return UUID.fromString(claim);
        } catch (IllegalArgumentException exception) {
            throw new AccessDeniedException("A valid merchant identity is required for invoice operations",
                    exception);
        }
    }
}
