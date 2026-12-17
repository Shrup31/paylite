--liquibase formatted sql

--changeset merchant-access:003-seed-platform-admin context:@local-admin-seed

-- =============================================
-- INSERT DEFAULT PLATFORM ADMIN
-- =============================================

INSERT INTO merchant_access.users (id,
                                   merchant_id,
                                   role_id,
                                   email,
                                   password_hash,
                                   full_name,
                                   enabled,
                                   failed_login_count,
                                   locked_until,
                                   last_login_at,
                                   created_at,
                                   updated_at)
SELECT '30000000-0000-4000-8000-000000000001',
       NULL,
       r.id,
       'platform@paylite.test',
       '$2a$12$mYsqfUdBvDl1vu09XrNDaeokNU.GWTIrZXF5XOv.yGt5jlh1hGfZu',
       'Platform Administrator',
       TRUE,
       0,
       NULL,
       NULL,
       CURRENT_TIMESTAMP,
       CURRENT_TIMESTAMP
FROM merchant_access.roles r
WHERE r.name = 'PLATFORM_ADMIN'
  AND NOT EXISTS (SELECT 1
                  FROM merchant_access.users u
                           JOIN merchant_access.roles existing_role
                                ON u.role_id = existing_role.id
                  WHERE existing_role.name = 'PLATFORM_ADMIN');