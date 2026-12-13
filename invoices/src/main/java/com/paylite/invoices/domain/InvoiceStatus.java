package com.paylite.invoices.domain;

public enum InvoiceStatus implements InvoiceState {
    DRAFT {
        @Override
        public InvoiceStatus edit() {
            return DRAFT;
        }

        @Override
        public InvoiceStatus send() {
            return SENT;
        }
    },
    SENT {
        @Override
        public InvoiceStatus pay() {
            return PAID;
        }

        @Override
        public InvoiceStatus cancel() {
            return CANCELLED;
        }

        @Override
        public InvoiceStatus overdue() {
            return OVERDUE;
        }
    },
    PAID,
    OVERDUE {
        @Override
        public InvoiceStatus pay() {
            return PAID;
        }

        @Override
        public InvoiceStatus cancel() {
            return CANCELLED;
        }
    },
    CANCELLED;

    @Override
    public InvoiceStatus status() {
        return this;
    }
}
