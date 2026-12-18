-- Run on either Paylite Ledger data source.
SELECT t.reference_id,
       t.description,
       a.account_name,
       e.entry_type,
       e.amount,
       e.currency,
       e.created_at,
       e.id AS entry_id,
       t.id AS transaction_id
FROM ledger.journal_entries e
         JOIN ledger.journal_transactions t ON t.id = e.transaction_id
         JOIN ledger.accounts a ON a.id = e.account_id
WHERE t.reference_id LIKE 'demo-001-%'
ORDER BY t.created_at, e.entry_type DESC, a.account_name;

SELECT a.account_name,
       a.currency,
       a.normal_balance,
       SUM(CASE WHEN e.entry_type = a.normal_balance THEN e.amount ELSE -e.amount END) AS demo_balance
FROM ledger.accounts a
         JOIN ledger.journal_entries e ON e.account_id = a.id
         JOIN ledger.journal_transactions t ON t.id = e.transaction_id
WHERE t.reference_id LIKE 'demo-001-%'
GROUP BY a.id, a.account_name, a.currency, a.normal_balance;

SELECT *
FROM ledger.journal_transactions
WHERE reference_id LIKE 'demo-001-%';
SELECT *
FROM ledger.posting_references
WHERE reference_id LIKE 'demo-001-%';
SELECT *
FROM ledger.accounts
WHERE merchant_id = 'de000000-0000-4000-8000-000000000001';
