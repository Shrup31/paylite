package com.paylite.ledger.security;

/** Constants for method security. JWT permission names are case-sensitive wire names. */
public final class LedgerAuthorization {
    private LedgerAuthorization() {}

    public static final String INTERNAL =
            "T(com.paylite.ledger.security.InternalTokenFilter).isPayments(principal)";
    public static final String POST = "hasRole('PLATFORM_ADMIN')";
    public static final String READ = "hasAnyRole('PLATFORM_ADMIN','MERCHANT_ADMIN','MERCHANT_STAFF') and hasAuthority('LEDGER_READ')";
    public static final String PAYOUT = "hasRole('PLATFORM_ADMIN') and hasAuthority('PAYOUT_CREATE')";
    public static final String REVERSE = "hasRole('PLATFORM_ADMIN') and hasAuthority('LEDGER_REVERSE')";
    public static final String TRIAL = "hasRole('PLATFORM_ADMIN') and hasAuthority('TRIAL_BALANCE_READ')";
}
