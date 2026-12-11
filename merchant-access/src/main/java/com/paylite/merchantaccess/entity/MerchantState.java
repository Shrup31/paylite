package com.paylite.merchantaccess.entity;

import com.paylite.merchantaccess.enums.MerchantStatus;

enum MerchantState {
    PENDING {
        @Override
        MerchantStatus approve() {
            return MerchantStatus.ACTIVE;
        }

        @Override
        MerchantStatus reject() {
            return MerchantStatus.REJECTED;
        }
    },
    ACTIVE {
        @Override
        MerchantStatus suspend() {
            return MerchantStatus.SUSPENDED;
        }
    },
    SUSPENDED {
        @Override
        MerchantStatus activate() {
            return reactivate();
        }

        @Override
        MerchantStatus reactivate() {
            return MerchantStatus.ACTIVE;
        }
    },
    REJECTED;

    MerchantStatus activate() {
        return approve();
    }

    MerchantStatus approve() {
        throw invalidTransition(MerchantStatus.ACTIVE);
    }

    MerchantStatus reject() {
        throw invalidTransition(MerchantStatus.REJECTED);
    }

    MerchantStatus suspend() {
        throw invalidTransition(MerchantStatus.SUSPENDED);
    }

    MerchantStatus reactivate() {
        throw invalidTransition(MerchantStatus.ACTIVE);
    }

    IllegalStateException invalidTransition(MerchantStatus destination) {
        return new IllegalStateException("Merchant cannot move from " + name() + " to " + destination);
    }
}
