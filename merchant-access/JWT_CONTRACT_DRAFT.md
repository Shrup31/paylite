# PayLite JWT profile draft

This is the Module 1 P2 working profile. The original project requires RS256, independent public-key verification and the four core claims `userId`, `merchantId`, `role` and `permissions`. The wire
types, validation settings, public-key placement and downstream grants are pending consumer confirmation.

| Claim         | Wire value and validation                                                                                                                                                |
|---------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `userId`      | Required canonical lowercase UUID string.                                                                                                                                |
| `merchantId`  | Required canonical lowercase UUID string for `MERCHANT_ADMIN` and `MERCHANT_STAFF`. Required explicit JSON null for `PLATFORM_ADMIN`. Missing is invalid for every role. |
| `role`        | Exactly `PLATFORM_ADMIN`, `MERCHANT_ADMIN` or `MERCHANT_STAFF`.                                                                                                          |
| `permissions` | JSON array of unique, case-sensitive permission strings, possibly empty. Module 1 loads these grants from the current persisted role at issuance.                        |
| `iss`         | Required string matching the configured issuer. Default `paylite-merchant-access`.                                                                                       |
| `aud`         | Required JSON array of strings containing the configured audience. Module 1 emits one entry, default `paylite-api`.                                                      |
| `iat`         | Required integer UTC NumericDate in epoch seconds. Must be at or before the verifier's clock.                                                                            |
| `exp`         | Required integer UTC NumericDate in epoch seconds. Must be after issuance and the verifier's clock. Zero expiry skew.                                                    |

The issuer emits these eight claims. If presented, an `nbf` must be an integer NumericDate at or before the verifier's clock. Verify RS256 using the matching RSA SPKI public PEM, at least 2048 bits,
configured locally in each consumer. Trust claims only after signature and contract validation. Derive actor identity and tenant from the claims and check the exact grant and resource ownership in the
consuming service. Module 1 internal authorities use the `ROLE_` and `PERMISSION_` prefixes.

Module 1 defaults to a five-minute access token. Refresh sessions last seven days from login at whole-second precision. Rotation can shorten a new JWT to the original refresh deadline. Logout revokes
that refresh session. An independently verified JWT remains valid until expiry. Synchronize verifier clocks and coordinate public-key changes.

Use the disposable test helper and its matching public PEM for offline contract checks. Fixture keys and tokens are for isolated consumers. Production key placement, final permission grants, fixture
sharing and interoperability still require Modules 2–5 to verify the profile. [Offline fixture instructions](README.md#offline-jwt-fixtures)
