package com.paylite.invoices.service;

import com.paylite.invoices.domain.Invoice;
import com.paylite.invoices.domain.InvoiceEvent;
import com.paylite.invoices.domain.InvoiceItem;
import com.paylite.invoices.domain.InvoiceStatus;
import com.paylite.invoices.domain.PaymentLink;
import com.paylite.invoices.dto.InvoiceRequest;
import com.paylite.invoices.dto.InvoiceResponse;
import com.paylite.invoices.dto.PageResponse;
import com.paylite.invoices.dto.PayRequest;
import com.paylite.invoices.dto.PaymentResultResponse;
import com.paylite.invoices.dto.PublicInvoiceResponse;
import com.paylite.invoices.dto.SendInvoiceResponse;
import com.paylite.invoices.exception.ApiException;
import com.paylite.invoices.repository.ExchangeRateRepository;
import com.paylite.invoices.repository.InvoiceEventRepository;
import com.paylite.invoices.repository.InvoiceRepository;
import com.paylite.invoices.repository.PaymentLinkRepository;
import jakarta.persistence.criteria.Predicate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

@Service
public class InvoiceService {

    private static final BigDecimal MIN_TAX_RATE = BigDecimal.ZERO;
    private static final BigDecimal MAX_TAX_RATE = BigDecimal.ONE;
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final InvoiceRepository invoiceRepository;
    private final PaymentLinkRepository paymentLinkRepository;
    private final InvoiceEventRepository eventRepository;
    private final InvoicePricingCalculator calculator;
    private final ExchangeRateService exchangeRateService;
    private final PaymentClient paymentClient;
    private final EmailSender emailSender;
    private final BigDecimal taxRate;
    private final String publicBaseUrl;

    public InvoiceService(InvoiceRepository invoiceRepository, PaymentLinkRepository paymentLinkRepository,
                          InvoiceEventRepository eventRepository, InvoicePricingCalculator calculator,
                          ExchangeRateService exchangeRateService, PaymentClient paymentClient,
                          EmailSender emailSender, @Value("${paylite.tax.rate:0.18}") BigDecimal taxRate,
                          @Value("${paylite.public-base-url}") String publicBaseUrl) {
        this.invoiceRepository = invoiceRepository;
        this.paymentLinkRepository = paymentLinkRepository;
        this.eventRepository = eventRepository;
        this.calculator = calculator;
        this.exchangeRateService = exchangeRateService;
        this.paymentClient = paymentClient;
        this.emailSender = emailSender;
        if (taxRate.compareTo(MIN_TAX_RATE) < 0 || taxRate.compareTo(MAX_TAX_RATE) > 0) {
            throw new IllegalArgumentException("Invoice tax rate must be between 0 and 1");
        }
        this.taxRate = taxRate;
        this.publicBaseUrl = publicBaseUrl.replaceAll("/+$", "");
    }

    @Transactional
    public InvoiceResponse create(UUID merchantId, InvoiceRequest request) {
        List<InvoiceItem> items = toItems(request.items());
        InvoicePricingCalculator.Totals totals = calculator.calculate(items, taxRate);
        Invoice invoice = Invoice.builder(merchantId, request.customerName(), request.customerEmail(),
                        request.currency(), request.dueDate())
                .items(items)
                .totals(totals.taxRate(), totals.subtotal(), totals.taxAmount(), totals.total())
                .build();
        invoiceRepository.save(invoice);
        eventRepository.save(new InvoiceEvent(invoice.getId(), "CREATED", null));
        return toResponse(invoice);
    }

    @Transactional
    public InvoiceResponse update(UUID merchantId, UUID invoiceId, InvoiceRequest request) {
        Invoice invoice = findOwnedForUpdate(merchantId, invoiceId);
        List<InvoiceItem> items = toItems(request.items());
        InvoicePricingCalculator.Totals totals = calculator.calculate(items, taxRate);
        invoice.updateDraft(request.customerName(), request.customerEmail(), request.currency(), request.dueDate(),
                items, totals.taxRate(), totals.subtotal(), totals.taxAmount(), totals.total());
        eventRepository.save(new InvoiceEvent(invoice.getId(), "UPDATED", null));
        return toResponse(invoice);
    }

    @Transactional
    public SendInvoiceResponse send(UUID merchantId, UUID invoiceId) {
        Invoice invoice = findOwnedForUpdate(merchantId, invoiceId);
        invoice.send();
        String token = newToken();
        paymentLinkRepository.save(new PaymentLink(invoice.getId(), hashToken(token)));
        String paymentUrl = publicBaseUrl + "/api/public/payment-links/" + token;
        eventRepository.save(new InvoiceEvent(invoice.getId(), "SENT", null));
        emailSender.sendInvoice(invoice.getCustomerEmail(), invoice.getCustomerName(), invoice.getTotal(),
                invoice.getCurrency(), paymentUrl);
        return new SendInvoiceResponse(toResponse(invoice), paymentUrl, java.time.Instant.now());
    }

    @Transactional
    public InvoiceResponse get(UUID merchantId, UUID invoiceId) {
        Invoice invoice = findOwnedForUpdate(merchantId, invoiceId);
        markOverdue(invoice);
        return toResponse(invoice);
    }

    @Transactional
    public PageResponse<InvoiceResponse> list(UUID merchantId, InvoiceStatus status, String customer,
                                               LocalDate dueFrom, LocalDate dueTo, int page, int size,
                                               String sortBy, Sort.Direction direction) {
        if (dueFrom != null && dueTo != null && dueFrom.isAfter(dueTo)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_DUE_DATE_RANGE",
                    "dueFrom must be on or before dueTo");
        }
        if (page < 0 || size < 1 || size > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGE", "Page must be non-negative and size 1-100");
        }
        List<String> sortable = List.of("createdAt", "dueDate", "total", "status", "customerName");
        if (!sortable.contains(sortBy)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SORT_FIELD", "Unsupported invoice sort field");
        }
        Pageable pageable = PageRequest.of(page, size, Sort.by(direction, sortBy));
        Page<Invoice> invoices = invoiceRepository.findAll(specification(merchantId, status, customer, dueFrom, dueTo),
                pageable);
        List<InvoiceResponse> responses = invoices.getContent().stream().map(invoice -> {
            markOverdue(invoice);
            return toResponse(invoice);
        }).toList();
        return new PageResponse<>(invoices.getNumber(), invoices.getSize(), invoices.getTotalElements(),
                invoices.getTotalPages(), responses);
    }

    @Transactional
    public InvoiceResponse cancel(UUID merchantId, UUID invoiceId) {
        Invoice invoice = findOwnedForUpdate(merchantId, invoiceId);
        if (invoice.isPaymentOutcomeUnresolved()) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_OUTCOME_UNRESOLVED",
                    "Invoice cannot be cancelled while its payment outcome is unresolved");
        }
        invoice.cancel();
        eventRepository.save(new InvoiceEvent(invoice.getId(), "CANCELLED", null));
        return toResponse(invoice);
    }

    @Transactional
    public PublicInvoiceResponse getPublicInvoice(String token) {
        Invoice invoice = findByToken(token);
        markOverdue(invoice);
        return toPublicResponse(invoice);
    }

    @Transactional(noRollbackFor = ApiException.class)
    public PaymentResultResponse pay(String token, PayRequest request) {
        PaymentLink link = findLink(token);
        Invoice invoice = invoiceRepository.findByIdForUpdate(link.getInvoiceId())
                .orElseThrow(() -> notFound("INVOICE_NOT_FOUND", "Invoice was not found"));
        markOverdue(invoice);
        if (invoice.getStatus() == InvoiceStatus.PAID) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_LINK_ALREADY_PAID", "This invoice has already been paid");
        }
        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_LINK_CANCELLED", "This invoice has been cancelled");
        }
        if (invoice.getStatus() != InvoiceStatus.SENT && invoice.getStatus() != InvoiceStatus.OVERDUE) {
            throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_LINK_NOT_PAYABLE",
                    "This invoice is not currently payable");
        }
<<<<<<< Updated upstream
        PaymentClient.PaymentResult result = paymentClient.pay(new PaymentClient.PaymentRequest(
                invoice.getId(),
                invoice.getMerchantId(),
                invoice.getId().toString(),
                invoice.getInvoiceNumber(),
                invoice.getTotal(),
                invoice.getCurrency(),
                request.method(),
                request.cardNumber(),
                request.expiryMonth(),
                request.expiryYear(),
                request.cvv(),
                request.upiId()));
=======
        boolean alreadyUnresolved = invoice.isPaymentOutcomeUnresolved();
        invoice.markPaymentOutcomeUnresolved();
        PaymentClient.PaymentResult result;
        try {
            result = paymentClient.pay(new PaymentClient.PaymentRequest(
                    invoice.getId(),
                    invoice.getMerchantId(),
                    invoice.getInvoiceNumber(),
                    invoice.getTotal(),
                    invoice.getCurrency(),
                    request.method(),
                    request.cardNumber(),
                    request.expiryMonth(),
                    request.expiryYear(),
                    request.cvv(),
                    request.upiId()));
        } catch (ApiException exception) {
            boolean authenticationNotConfigured =
                    "PAYMENT_SERVICE_AUTH_NOT_CONFIGURED".equals(exception.getCode())
                            || "PAYMENT_SERVICE_AUTH_REJECTED".equals(exception.getCode());
            if (!alreadyUnresolved
                    && (exception.getStatus() != HttpStatus.SERVICE_UNAVAILABLE || authenticationNotConfigured)) {
                invoice.resolvePaymentOutcome();
            }
            throw exception;
        }
>>>>>>> Stashed changes
        if (result.status() == PaymentClient.PaymentStatus.CAPTURED) {
            invoice.markPaid(result.paymentId());
            eventRepository.save(new InvoiceEvent(invoice.getId(), "PAID", result.paymentId().toString()));
        } else {
            invoice.recordPaymentFailure(result.code());
            eventRepository.save(new InvoiceEvent(invoice.getId(), "PAYMENT_FAILED", result.code()));
        }
        return new PaymentResultResponse(result.status().name(), result.code(), result.paymentId());
    }

    private Invoice findByToken(String token) {
        PaymentLink link = findLink(token);
        return invoiceRepository.findById(link.getInvoiceId())
                .orElseThrow(() -> notFound("INVOICE_NOT_FOUND", "Invoice was not found"));
    }

    private PaymentLink findLink(String token) {
        if (token == null || token.length() < 32 || token.length() > 128) {
            throw notFound("PAYMENT_LINK_NOT_FOUND", "Payment link was not found");
        }
        return paymentLinkRepository.findByTokenHash(hashToken(token))
                .orElseThrow(() -> notFound("PAYMENT_LINK_NOT_FOUND", "Payment link was not found"));
    }

    private Invoice findOwnedForUpdate(UUID merchantId, UUID invoiceId) {
        return invoiceRepository.findByIdAndMerchantIdForUpdate(invoiceId, merchantId)
                .orElseThrow(() -> notFound("INVOICE_NOT_FOUND", "Invoice was not found"));
    }

    private void markOverdue(Invoice invoice) {
        if (invoice.markOverdueIfRequired(LocalDate.now(java.time.Clock.systemUTC()))) {
            eventRepository.save(new InvoiceEvent(invoice.getId(), "OVERDUE", null));
        }
    }

    private List<InvoiceItem> toItems(List<InvoiceRequest.LineItemRequest> requestedItems) {
        return requestedItems.stream()
                .map(item -> new InvoiceItem(item.itemName(), item.quantity(), item.unitPrice()))
                .toList();
    }

    private InvoiceResponse toResponse(Invoice invoice) {
        ExchangeRateService.RupeeAmount rupeeAmount = exchangeRateService.convert(invoice.getCurrency(),
                invoice.getTotal());
        List<InvoiceResponse.InvoiceItemResponse> items = invoice.getItems().stream()
                .map(item -> new InvoiceResponse.InvoiceItemResponse(item.getItemName(), item.getQuantity(),
                        item.getUnitPrice(), item.getLineTotal()))
                .toList();
        return new InvoiceResponse(invoice.getId(), invoice.getInvoiceNumber(), invoice.getCustomerName(),
                invoice.getCustomerEmail(),
                invoice.getCurrency(), invoice.getDueDate(), invoice.getStatus(), invoice.getSubtotal(),
                invoice.getTaxRate(), invoice.getTaxAmount(), invoice.getTotal(), rupeeAmount.amount(),
                rupeeAmount.warning(), invoice.getLastPaymentFailureCode(), invoice.getPaymentId(),
                invoice.getCreatedAt(), items);
    }

    private PublicInvoiceResponse toPublicResponse(Invoice invoice) {
        ExchangeRateService.RupeeAmount rupeeAmount = exchangeRateService.convert(invoice.getCurrency(),
                invoice.getTotal());
        List<PublicInvoiceResponse.PublicInvoiceItemResponse> items = invoice.getItems().stream()
                .map(item -> new PublicInvoiceResponse.PublicInvoiceItemResponse(item.getItemName(),
                        item.getQuantity(), item.getUnitPrice(), item.getLineTotal()))
                .toList();
        return new PublicInvoiceResponse(invoice.getCustomerName(), invoice.getCurrency(), invoice.getDueDate(),
                invoice.getStatus(), invoice.getSubtotal(), invoice.getTaxAmount(), invoice.getTotal(),
                rupeeAmount.amount(), rupeeAmount.warning(), items);
    }

    private Specification<Invoice> specification(UUID merchantId, InvoiceStatus status, String customer,
                                                  LocalDate dueFrom, LocalDate dueTo) {
        return (root, query, builder) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(builder.equal(root.get("merchantId"), merchantId));
            LocalDate today = LocalDate.now(Clock.systemUTC());
            if (status == InvoiceStatus.OVERDUE) {
                predicates.add(builder.or(
                        builder.equal(root.get("status"), InvoiceStatus.OVERDUE),
                        builder.and(
                                builder.equal(root.get("status"), InvoiceStatus.SENT),
                                builder.lessThan(root.get("dueDate"), today))));
            } else if (status == InvoiceStatus.SENT) {
                predicates.add(builder.and(
                        builder.equal(root.get("status"), InvoiceStatus.SENT),
                        builder.greaterThanOrEqualTo(root.get("dueDate"), today)));
            } else if (status != null) {
                predicates.add(builder.equal(root.get("status"), status));
            }
            if (customer != null && !customer.isBlank()) {
                predicates.add(builder.like(builder.lower(root.get("customerName")),
                        "%" + customer.toLowerCase(java.util.Locale.ROOT) + "%"));
            }
            if (dueFrom != null) {
                predicates.add(builder.greaterThanOrEqualTo(root.get("dueDate"), dueFrom));
            }
            if (dueTo != null) {
                predicates.add(builder.lessThanOrEqualTo(root.get("dueDate"), dueTo));
            }
            return builder.and(predicates.toArray(Predicate[]::new));
        };
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private String hashToken(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is required but unavailable", exception);
        }
    }

    private ApiException notFound(String code, String message) {
        return new ApiException(HttpStatus.NOT_FOUND, code, message);
    }
}
