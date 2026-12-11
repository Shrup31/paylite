# PAYLITE – FEES AND CHARGES POLICY

**Document ID:** PL-POL-002  
**Version:** 1.0  
**Effective Date:** 09 December 2026  
**Document Type:** Payment Pricing Policy  
**Status:** Draft – For Project Use

---

## 1. Introduction

PayLite is a fictional digital payment platform designed to support electronic transactions between customers and
merchants.

This Fees and Charges Policy explains the fees that may apply when users make payments, merchants receive payments,
funds are settled, or additional payment-related services are used.

This document is a proposed policy for the PayLite project. The rates and examples are fictional and do not represent
Razorpay's pricing or the prices of any actual payment provider.

## 2. Purpose

The objectives of this policy are:

- To define the types of fees that may apply to PayLite transactions.
- To explain how transaction charges are calculated.
- To clarify which party is responsible for each charge.
- To describe how taxes are applied to eligible fees.
- To establish rules for refunds, settlements and failed transactions.
- To ensure that merchants and customers can review applicable charges.

## 3. Scope

This policy applies to payment-related services provided through the fictional PayLite platform, including:

1. Customer payments.
2. Merchant payment processing.
3. Merchant settlements.
4. Refund processing.
5. Payment reversals and failed transactions.
6. Additional platform services, where applicable.

The actual charges applicable to a merchant may depend on the merchant's agreement with PayLite and the payment methods
enabled for that merchant.

## 4. Types of Fees and Charges

PayLite may apply the following categories of charges.

### 4.1 Transaction Processing Fee

A transaction processing fee is a charge applied to a merchant for processing a successful payment through PayLite.

For the purpose of this fictional project, the standard transaction processing fee is:

**1.5% of the successful transaction amount, plus applicable taxes.**

Example:

- Transaction amount: ₹1,000
- Processing fee rate: 1.5%
- Processing fee: ₹15
- GST on processing fee at an illustrative rate of 18%: ₹2.70
- Total fee including illustrative GST: ₹17.70
- Net amount before other adjustments: ₹982.30

The illustrative tax rate is used only for this example. Actual tax treatment and rates must be determined under
applicable law.

### 4.2 Payment Method Charges

Different payment methods may involve different processing costs.

For the initial PayLite project, the following fictional pricing schedule is proposed:

| Payment method |    Proposed processing fee |
|----------------|---------------------------:|
| UPI            | 0% platform processing fee |
| Debit Card     |                       1.5% |
| Credit Card    |                       1.8% |
| Net Banking    |                       1.5% |
| Wallet         |                       1.5% |

These are fictional project configuration values, not statements about legally permitted or actual market pricing. In a
real deployment, payment-method charges must comply with applicable regulations and provider agreements.

### 4.3 Settlement Charges

A settlement is the transfer of collected merchant funds to the merchant's registered bank account.

For the initial PayLite project:

- Standard settlements will have no separate PayLite platform settlement fee.
- Any bank, payment-provider or third-party charge must be disclosed separately if applicable.
- Settlement timing will depend on the configured settlement cycle and payment-provider confirmation.

### 4.4 Refund Charges

For the fictional PayLite platform:

- Customers will not pay a separate fee to request a refund.
- PayLite will not deduct an undisclosed refund fee from an approved customer refund.
- Any merchant-side processing cost or non-refundable charge must be clearly stated in the merchant agreement before the
  transaction.
- The refundable amount will be calculated using the original transaction details and applicable refund rules.

Refer to **PL-POL-001 – Refund Policy** for refund eligibility and processing procedures.

### 4.5 Failed Transaction Charges

If a payment fails and no amount is successfully captured, PayLite will not apply its platform transaction processing
fee to that unsuccessful payment.

If a customer's account is debited despite a failed or incomplete transaction, the transaction will be reconciled with
the payment provider or bank. Any eligible reversal or refund will be handled according to the applicable payment
process.

### 4.6 Chargeback and Dispute-Related Charges

A dispute or chargeback may involve fees imposed by a bank, card network or payment provider.

For the fictional PayLite project:

- PayLite will record dispute-related charges separately.
- Merchants will be informed of any applicable charge under their merchant agreement.
- No dispute fee will be presented as a customer payment-processing fee.
- Dispute outcomes and any related adjustments will be recorded against the original transaction.

## 5. Fee Calculation

PayLite calculates transaction processing fees using the following general formula:

**Processing Fee = Eligible Transaction Amount × Applicable Fee Rate**

Where applicable:

**Tax on Fee = Processing Fee × Applicable Tax Rate**

**Total Fee = Processing Fee + Tax on Fee**

**Net Merchant Amount = Eligible Transaction Amount − Total Fee − Other Disclosed Adjustments**

### Calculation Example

Assume a merchant receives a successful card payment of ₹5,000.

| Description                    |    Amount |
|--------------------------------|----------:|
| Transaction amount             | ₹5,000.00 |
| Processing fee rate            |      1.5% |
| Processing fee                 |    ₹75.00 |
| Illustrative GST at 18% on fee |    ₹13.50 |
| Total fee                      |    ₹88.50 |
| Net merchant amount            | ₹4,911.50 |

This example assumes that the full transaction amount is eligible for the stated fee and that no other adjustments
apply.

## 6. Fee Disclosure

PayLite will display or make available applicable charges before a user confirms a payment or a merchant enters into a
pricing agreement.

Fee disclosures should include:

- Applicable fee category.
- Fee rate or fixed amount.
- Tax treatment, where applicable.
- Party responsible for the fee.
- Any conditions or exceptions.
- Effective date of the pricing schedule.

PayLite will not intentionally hide mandatory charges or present an incomplete fee amount as the final payable amount.

## 7. Merchant Responsibilities

Merchants using PayLite are responsible for:

1. Reviewing the applicable merchant pricing agreement.
2. Providing accurate business and settlement information.
3. Informing customers of any merchant-imposed charges before payment.
4. Maintaining transaction and settlement records.
5. Reviewing fee deductions in settlement reports.
6. Raising fee-related complaints with supporting transaction references.

Merchants must not add undisclosed charges or misrepresent PayLite fees to customers.

## 8. Customer Responsibilities

Customers are responsible for:

- Reviewing the payment amount before confirming a transaction.
- Checking any disclosed additional charges.
- Using the correct payment method and account details.
- Keeping payment confirmations and transaction references.
- Contacting support if a charge appears incorrect or duplicated.

## 9. Fee Deductions and Settlement Reports

Where transaction fees are deducted from merchant funds, PayLite will maintain a transaction-level record of the
calculation.

A merchant settlement report should include:

| Field             | Description                                |
|-------------------|--------------------------------------------|
| Transaction ID    | Unique payment reference                   |
| Gross Amount      | Original successful payment amount         |
| Fee Rate          | Applicable processing fee rate             |
| Processing Fee    | Calculated platform fee                    |
| Tax Amount        | Applicable tax on the fee                  |
| Other Adjustments | Disclosed additional deductions or credits |
| Net Settlement    | Amount payable to the merchant             |
| Settlement ID     | Reference for the settlement batch         |
| Settlement Date   | Date the settlement was processed          |

Merchants should be able to review settlement records through their PayLite dashboard or an authorized report.

## 10. Fee Corrections and Disputes

If a merchant or customer identifies an incorrect charge, the issue may be reported to PayLite Support.

The complaint should include:

- Transaction ID.
- Merchant ID, if applicable.
- Date of transaction.
- Amount charged.
- Fee amount in question.
- Description of the suspected error.

PayLite will review the transaction record, pricing configuration and applicable agreement.

If an error is confirmed, PayLite will record the correction and communicate the outcome to the affected party. Any
adjustment will be reflected in the relevant transaction or settlement records.

## 11. Pricing Changes

PayLite may revise its fee schedule due to changes in platform services, payment-provider costs, operational
requirements or applicable regulations.

For the fictional project, the proposed process is:

1. The revised pricing is approved by the authorized PayLite administrator.
2. The new fee schedule is assigned an effective date.
3. Affected merchants are notified before the change takes effect.
4. The previous pricing version is retained for audit purposes.
5. Transactions are charged according to the pricing configuration applicable at the time of processing, subject to the
   merchant agreement.

## 12. Prohibited Fee Practices

The following practices are prohibited under this fictional policy:

- Applying fees that were not disclosed or agreed upon.
- Charging a transaction processing fee for an unsuccessful payment where no payment was captured.
- Deducting duplicate processing fees for the same payment.
- Changing a merchant's agreed pricing without the required notice or authorization.
- Misrepresenting taxes or third-party charges.
- Modifying fee records without an authorized audit trail.

## 13. Roles and Responsibilities

### 13.1 PayLite Administrator

- Configure and maintain approved fee schedules.
- Review pricing changes.
- Monitor fee calculation accuracy.
- Investigate fee-related complaints.
- Ensure that changes are recorded in audit logs.

### 13.2 Finance Team

- Reconcile transaction fees.
- Review settlement reports.
- Verify tax calculations and accounting records.
- Investigate discrepancies.
- Maintain financial records.

### 13.3 Merchant

- Follow the applicable pricing agreement.
- Review fee and settlement reports.
- Report incorrect deductions.
- Disclose merchant-imposed charges to customers where applicable.

### 13.4 PayLite System

- Apply the configured fee rate to eligible transactions.
- Calculate applicable taxes using approved configuration.
- Store fee calculation details.
- Generate settlement reports.
- Maintain an audit history of fee changes.

## 14. Record Retention and Audit

PayLite will maintain records of:

- Fee schedules and their effective dates.
- Transaction-level fee calculations.
- Tax calculations.
- Settlement deductions and adjustments.
- Fee-related complaints and resolutions.
- Administrator changes to pricing configurations.

Access to financial records will be restricted according to assigned roles and permissions. Records will be retained in
accordance with the project's retention configuration and applicable legal requirements.

## 15. Policy Updates

PayLite may update this policy to reflect changes in its services, pricing structure, payment-provider arrangements or
applicable legal requirements.

Significant changes will be communicated to affected users and merchants through the platform or another appropriate
communication channel.

The latest approved version will replace earlier versions from its stated effective date.

## 16. Disclaimer

This document is a fictional policy created for the PayLite academic/software development project.

All fee rates, amounts, examples and operational rules in this document are illustrative project assumptions. They are
not Razorpay pricing, a representation of any actual payment provider's fees, or a statement that a particular fee may
legally be charged for every payment method.

Before a real payment platform is launched, its pricing and fee practices must be reviewed against applicable laws and
regulations, payment-provider agreements, tax requirements and merchant contracts.

---

**Document Owner:** PayLite Finance and Administration Team  
**Document ID:** PL-POL-002  
**Version:** 1.0  
**End of Document**
