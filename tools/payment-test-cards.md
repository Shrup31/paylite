# Payments Simulator Test Credentials

These are synthetic test credentials for the local simulator.
Never use real customer card details.

## CARD

| Test number | Expected result |
|---|---|
| 4111111111111111 | SUCCESS |
| 4000000000009995 | INSUFFICIENT_FUNDS |
| 4000000000000002 | DECLINED |
| 4000000000000119 | TIMEOUT |

Use a valid future expiry and a synthetic CVV such as 123.

Card numbers must pass Luhn validation.
Only the last four digits may be persisted.
CVV must never be stored or logged.

## UPI

| Test ID | Expected result |
|---|---|
| success@bank | SUCCESS |
| faliure@bank | DECLINED |

The spelling of faliure@bank reflects the current simulator.
Other valid but unrecognized UPI IDs are declined.

## Fees

- CARD: 2 percent
- UPI: 0.5 percent
- Rounding: HALF_UP, two decimal places
- Refund fee: zero under the current policy