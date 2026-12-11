--liquibase formatted sql

--changeset merchant-access:002-seed-roles-permissions

-- =============================================
-- INSERT PREDEFINED ROLES
-- =============================================

INSERT INTO merchant_access.roles (id, name)
VALUES
    (
        '10000000-0000-4000-8000-000000000001',
        'PLATFORM_ADMIN'
    ),
    (
        '10000000-0000-4000-8000-000000000002',
        'MERCHANT_ADMIN'
    ),
    (
        '10000000-0000-4000-8000-000000000003',
        'MERCHANT_STAFF'
    );


-- =============================================
-- INSERT MERCHANT ACCESS PERMISSIONS
-- =============================================

INSERT INTO merchant_access.permissions
(id, name, description)
VALUES
    (
        '20000000-0000-4000-8000-000000000001',
        'MERCHANT_READ',
        'View registered merchants'
    ),
    (
        '20000000-0000-4000-8000-000000000002',
        'MERCHANT_APPROVE',
        'Approve or reject merchants'
    ),
    (
        '20000000-0000-4000-8000-000000000003',
        'MERCHANT_SUSPEND',
        'Suspend or reactivate merchants'
    ),
    (
        '20000000-0000-4000-8000-000000000004',
        'USER_MANAGE',
        'Manage merchant team users'
    );


-- =============================================
-- INSERT PAYMENT PERMISSIONS
-- =============================================

INSERT INTO merchant_access.permissions
(id, name, description)
VALUES
    (
        '20000000-0000-4000-8000-000000000005',
        'PAYMENT_CREATE',
        'Initiate a payment'
    ),
    (
        '20000000-0000-4000-8000-000000000006',
        'PAYMENT_READ',
        'View payment information'
    ),
    (
        '20000000-0000-4000-8000-000000000007',
        'PAYMENT_CANCEL',
        'Cancel an eligible payment'
    ),
    (
        '20000000-0000-4000-8000-000000000008',
        'REFUND_CREATE',
        'Create payment refunds'
    );


-- =============================================
-- INSERT LEDGER PERMISSIONS
-- =============================================

INSERT INTO merchant_access.permissions
(id, name, description)
VALUES
    (
        '20000000-0000-4000-8000-000000000009',
        'LEDGER_READ',
        'View authorized ledger information'
    ),
    (
        '20000000-0000-4000-8000-000000000010',
        'PAYOUT_CREATE',
        'Initiate a merchant payout'
    ),
    (
        '20000000-0000-4000-8000-000000000011',
        'TRIAL_BALANCE_READ',
        'View platform trial balance'
    ),
    (
        '20000000-0000-4000-8000-000000000012',
        'LEDGER_REVERSE',
        'Reverse ledger transactions'
    );


-- =============================================
-- INSERT INVOICE PERMISSIONS
-- =============================================

INSERT INTO merchant_access.permissions
(id, name, description)
VALUES
    (
        '20000000-0000-4000-8000-000000000013',
        'INVOICE_CREATE',
        'Create invoices'
    ),
    (
        '20000000-0000-4000-8000-000000000014',
        'INVOICE_READ',
        'View invoices'
    ),
    (
        '20000000-0000-4000-8000-000000000015',
        'INVOICE_UPDATE',
        'Update draft invoices'
    ),
    (
        '20000000-0000-4000-8000-000000000016',
        'INVOICE_SEND',
        'Send invoice payment links'
    ),
    (
        '20000000-0000-4000-8000-000000000017',
        'INVOICE_CANCEL',
        'Cancel unpaid invoices'
    );


-- =============================================
-- INSERT AI ASSISTANT PERMISSION
-- =============================================

INSERT INTO merchant_access.permissions
(id, name, description)
VALUES
    (
        '20000000-0000-4000-8000-000000000018',
        'ASSISTANT_USE',
        'Access the PayLite AI assistant'
    );


-- =============================================
-- PLATFORM ADMIN PERMISSION MAPPING
-- =============================================

INSERT INTO merchant_access.role_permissions
(role_id, permission_id)

SELECT r.id, p.id

FROM merchant_access.roles r

         CROSS JOIN merchant_access.permissions p

WHERE r.name = 'PLATFORM_ADMIN'

  AND p.name IN (
                 'MERCHANT_READ',
                 'MERCHANT_APPROVE',
                 'MERCHANT_SUSPEND',
                 'LEDGER_READ',
                 'PAYOUT_CREATE',
                 'TRIAL_BALANCE_READ',
                 'LEDGER_REVERSE'
    );


-- =============================================
-- MERCHANT ADMIN PERMISSION MAPPING
-- =============================================

INSERT INTO merchant_access.role_permissions
(role_id, permission_id)

SELECT r.id, p.id

FROM merchant_access.roles r

         CROSS JOIN merchant_access.permissions p

WHERE r.name = 'MERCHANT_ADMIN'

  AND p.name IN (
                 'USER_MANAGE',
                 'PAYMENT_CREATE',
                 'PAYMENT_READ',
                 'PAYMENT_CANCEL',
                 'REFUND_CREATE',
                 'LEDGER_READ',
                 'INVOICE_CREATE',
                 'INVOICE_READ',
                 'INVOICE_UPDATE',
                 'INVOICE_SEND',
                 'INVOICE_CANCEL',
                 'ASSISTANT_USE'
    );


-- =============================================
-- MERCHANT STAFF PERMISSION MAPPING
-- =============================================

INSERT INTO merchant_access.role_permissions
(role_id, permission_id)

SELECT r.id, p.id

FROM merchant_access.roles r

         CROSS JOIN merchant_access.permissions p

WHERE r.name = 'MERCHANT_STAFF'

  AND p.name IN (
                 'PAYMENT_CREATE',
                 'PAYMENT_READ',
                 'INVOICE_CREATE',
                 'INVOICE_READ',
                 'INVOICE_UPDATE',
                 'INVOICE_SEND',
                 'ASSISTANT_USE'
    );