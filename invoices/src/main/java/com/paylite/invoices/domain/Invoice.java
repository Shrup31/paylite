
package com.paylite.invoices.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "invoices")
public class Invoice {

    @Id
    private UUID id;

    @Column(name = "merchant_id", nullable = false)
    private UUID merchantId;

    // Newly added: unique invoice number
    @Column(name = "invoice_number", nullable = false, unique = true, length = 40)
    private String invoiceNumber;

    @Column(name = "customer_name", nullable = false, length = 200)
    private String customerName;

    @Column(name = "customer_email", nullable = false, length = 320)
    private String customerEmail;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 24)
    private InvoiceStatus status;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal subtotal;

    @Column(name = "tax_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal taxAmount;

    @Column(name = "tax_rate", nullable = false, precision = 9, scale = 4)
    private BigDecimal taxRate;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal total;

    @Column(name = "payment_id")
    private UUID paymentId;

    @Column(name = "last_payment_failure_code", length = 80)
    private String lastPaymentFailureCode;

    @Column(name = "payment_outcome_unresolved", nullable = false)
    private boolean paymentOutcomeUnresolved;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(nullable = false)
    private long version;

    @OneToMany(mappedBy = "invoice", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<InvoiceItem> items = new ArrayList<>();

    protected Invoice() {
    }

    private Invoice(Builder builder) {
        this.id = UUID.randomUUID();

        // Newly added: generate a unique invoice number
        this.invoiceNumber = "INV-" + UUID.randomUUID().toString().replace("-", "");

        this.merchantId = builder.merchantId;
        this.customerName = builder.customerName;
        this.customerEmail = builder.customerEmail;
        this.currency = builder.currency;
        this.dueDate = builder.dueDate;
        this.status = InvoiceStatus.DRAFT;
        this.subtotal = builder.subtotal;
        this.taxAmount = builder.taxAmount;
        this.taxRate = builder.taxRate;
        this.total = builder.total;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
        replaceItems(builder.items);
    }

    public static Builder builder(UUID merchantId, String customerName, String customerEmail,
                                  String currency, LocalDate dueDate) {
        return new Builder(merchantId, customerName, customerEmail, currency, dueDate);
    }

    public void updateDraft(String customerName, String customerEmail, String currency, LocalDate dueDate,
                            List<InvoiceItem> newItems, BigDecimal taxRate,
                            BigDecimal subtotal, BigDecimal taxAmount, BigDecimal total) {
        status.edit();
        this.customerName = customerName;
        this.customerEmail = customerEmail;
        this.currency = currency;
        this.dueDate = dueDate;
        this.taxRate = taxRate;
        this.subtotal = subtotal;
        this.taxAmount = taxAmount;
        this.total = total;
        replaceItems(newItems);
        touch();
    }

    public void send() {
        status = status.send();
        touch();
    }

    public void markPaid(UUID paymentId) {
        status = status.pay();
        this.paymentId = paymentId;
        this.lastPaymentFailureCode = null;
        this.paymentOutcomeUnresolved = false;
        touch();
    }

    public void recordPaymentFailure(String failureCode) {
        this.lastPaymentFailureCode = failureCode;
        this.paymentOutcomeUnresolved = false;
        touch();
    }

    public void markPaymentOutcomeUnresolved() {
        this.paymentOutcomeUnresolved = true;
        touch();
    }

    public void resolvePaymentOutcome() {
        this.paymentOutcomeUnresolved = false;
        touch();
    }

    public boolean markOverdueIfRequired(LocalDate today) {
        if (status == InvoiceStatus.SENT && dueDate.isBefore(today)) {
            status = status.overdue();
            touch();
            return true;
        }
        return false;
    }

    public void cancel() {
        status = status.cancel();
        touch();
    }

    private void replaceItems(List<InvoiceItem> newItems) {
        items.clear();
        for (InvoiceItem item : newItems) {
            item.attachTo(this);
            items.add(item);
        }
    }

    private void touch() {
        updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getMerchantId() {
        return merchantId;
    }

    // Newly added getter
    public String getInvoiceNumber() {
        return invoiceNumber;
    }

    public String getCustomerName() {
        return customerName;
    }

    public String getCustomerEmail() {
        return customerEmail;
    }

    public String getCurrency() {
        return currency;
    }

    public LocalDate getDueDate() {
        return dueDate;
    }

    public InvoiceStatus getStatus() {
        return status;
    }

    public BigDecimal getSubtotal() {
        return subtotal;
    }

    public BigDecimal getTaxAmount() {
        return taxAmount;
    }

    public BigDecimal getTaxRate() {
        return taxRate;
    }

    public BigDecimal getTotal() {
        return total;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public String getLastPaymentFailureCode() {
        return lastPaymentFailureCode;
    }

    public boolean isPaymentOutcomeUnresolved() {
        return paymentOutcomeUnresolved;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public List<InvoiceItem> getItems() {
        return List.copyOf(items);
    }

    public static final class Builder {
        private final UUID merchantId;
        private final String customerName;
        private final String customerEmail;
        private final String currency;
        private final LocalDate dueDate;
        private final List<InvoiceItem> items = new ArrayList<>();
        private BigDecimal taxRate;
        private BigDecimal subtotal;
        private BigDecimal taxAmount;
        private BigDecimal total;

        private Builder(UUID merchantId, String customerName, String customerEmail,
                        String currency, LocalDate dueDate) {
            this.merchantId = merchantId;
            this.customerName = customerName;
            this.customerEmail = customerEmail;
            this.currency = currency;
            this.dueDate = dueDate;
        }

        public Builder items(List<InvoiceItem> values) {
            items.clear();
            items.addAll(values);
            return this;
        }

        public Builder totals(BigDecimal taxRate, BigDecimal subtotal, BigDecimal taxAmount, BigDecimal total) {
            this.taxRate = taxRate;
            this.subtotal = subtotal;
            this.taxAmount = taxAmount;
            this.total = total;
            return this;
        }

        public Invoice build() {
            if (items.isEmpty() || taxRate == null || subtotal == null || taxAmount == null || total == null) {
                throw new IllegalStateException("Invoice items and calculated totals are required");
            }
            return new Invoice(this);
        }
    }
}
