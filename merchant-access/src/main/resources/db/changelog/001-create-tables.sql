--liquibase formatted sql

--changeset merchant-access:001-create-tables

-- =============================================
-- TABLE 1: MERCHANTS
-- =============================================

CREATE TABLE merchant_access.merchants (
                                           id UUID PRIMARY KEY,

                                           name VARCHAR(150) NOT NULL,

                                           email VARCHAR(254) NOT NULL,

                                           status VARCHAR(20) NOT NULL DEFAULT 'PENDING',

                                           created_at TIMESTAMP WITH TIME ZONE NOT NULL,

                                           updated_at TIMESTAMP WITH TIME ZONE NOT NULL,

                                           CONSTRAINT uq_merchants_email
                                               UNIQUE (email),

                                           CONSTRAINT ck_merchants_status
                                               CHECK (
                                                   status IN (
                                                              'PENDING',
                                                              'ACTIVE',
                                                              'REJECTED',
                                                              'SUSPENDED'
                                                       )
                                                   )
);

CREATE INDEX idx_merchants_status
    ON merchant_access.merchants (status);


-- =============================================
-- TABLE 2: ROLES
-- =============================================

CREATE TABLE merchant_access.roles (
                                       id UUID PRIMARY KEY,

                                       name VARCHAR(30) NOT NULL,

                                       CONSTRAINT uq_roles_name
                                           UNIQUE (name),

                                       CONSTRAINT ck_roles_name
                                           CHECK (
                                               name IN (
                                                        'MERCHANT_ADMIN',
                                                        'MERCHANT_STAFF',
                                                        'PLATFORM_ADMIN'
                                                   )
                                               )
);


-- =============================================
-- TABLE 3: PERMISSIONS
-- =============================================

CREATE TABLE merchant_access.permissions (
                                             id UUID PRIMARY KEY,

                                             name VARCHAR(50) NOT NULL,

                                             description VARCHAR(200),

                                             CONSTRAINT uq_permissions_name
                                                 UNIQUE (name)
);


-- =============================================
-- TABLE 4: ROLE_PERMISSIONS
-- =============================================

CREATE TABLE merchant_access.role_permissions (
                                                  role_id UUID NOT NULL,

                                                  permission_id UUID NOT NULL,

                                                  PRIMARY KEY (role_id, permission_id),

                                                  CONSTRAINT fk_rp_role
                                                      FOREIGN KEY (role_id)
                                                          REFERENCES merchant_access.roles (id),

                                                  CONSTRAINT fk_rp_permission
                                                      FOREIGN KEY (permission_id)
                                                          REFERENCES merchant_access.permissions (id)
);


-- =============================================
-- TABLE 5: USERS
-- =============================================

CREATE TABLE merchant_access.users (
                                       id UUID PRIMARY KEY,

                                       merchant_id UUID,

                                       role_id UUID NOT NULL,

                                       email VARCHAR(254) NOT NULL,

                                       password_hash VARCHAR(255) NOT NULL,

                                       full_name VARCHAR(150) NOT NULL,

                                       enabled BOOLEAN NOT NULL DEFAULT TRUE,

                                       failed_login_count INT NOT NULL DEFAULT 0,

                                       locked_until TIMESTAMP WITH TIME ZONE,

                                       last_login_at TIMESTAMP WITH TIME ZONE,

                                       created_at TIMESTAMP WITH TIME ZONE NOT NULL,

                                       updated_at TIMESTAMP WITH TIME ZONE NOT NULL,

                                       CONSTRAINT uq_users_email
                                           UNIQUE (email),

                                       CONSTRAINT fk_users_merchant
                                           FOREIGN KEY (merchant_id)
                                               REFERENCES merchant_access.merchants (id),

                                       CONSTRAINT fk_users_role
                                           FOREIGN KEY (role_id)
                                               REFERENCES merchant_access.roles (id),

                                       CONSTRAINT ck_users_failed
                                           CHECK (failed_login_count >= 0)
);

CREATE INDEX idx_users_merchant
    ON merchant_access.users (merchant_id);


-- =============================================
-- TABLE 6: REFRESH_TOKENS
-- =============================================

CREATE TABLE merchant_access.refresh_tokens (
                                                id UUID PRIMARY KEY,

                                                user_id UUID NOT NULL,

                                                session_id UUID NOT NULL,

                                                token_hash VARCHAR(64) NOT NULL,

                                                issued_at TIMESTAMP WITH TIME ZONE NOT NULL,

                                                expires_at TIMESTAMP WITH TIME ZONE NOT NULL,

                                                revoked_at TIMESTAMP WITH TIME ZONE,

                                                CONSTRAINT uq_refresh_token_hash
                                                    UNIQUE (token_hash),

                                                CONSTRAINT fk_refresh_user
                                                    FOREIGN KEY (user_id)
                                                        REFERENCES merchant_access.users (id),

                                                CONSTRAINT ck_refresh_expiry
                                                    CHECK (expires_at > issued_at),

                                                CONSTRAINT ck_refresh_revocation
                                                    CHECK (
                                                        revoked_at IS NULL
                                                            OR revoked_at >= issued_at
                                                        )
);

CREATE INDEX idx_refresh_user
    ON merchant_access.refresh_tokens (user_id);

CREATE INDEX idx_refresh_session
    ON merchant_access.refresh_tokens (session_id);


-- =============================================
-- TABLE 7: AUDIT_EVENTS
-- =============================================

CREATE TABLE merchant_access.audit_events (
                                              id UUID PRIMARY KEY,

                                              event_type VARCHAR(40) NOT NULL,

                                              actor_user_id UUID,

                                              merchant_id UUID,

                                              target_type VARCHAR(30),

                                              target_id UUID,

                                              outcome VARCHAR(10) NOT NULL,

                                              details VARCHAR(1000),

                                              correlation_id VARCHAR(64) NOT NULL,

                                              created_at TIMESTAMP WITH TIME ZONE NOT NULL,

                                              CONSTRAINT ck_audit_outcome
                                                  CHECK (
                                                      outcome IN (
                                                                  'SUCCESS',
                                                                  'FAILURE'
                                                          )
                                                      )
);

CREATE INDEX idx_audit_created
    ON merchant_access.audit_events (created_at);

CREATE INDEX idx_audit_type
    ON merchant_access.audit_events (event_type);

CREATE INDEX idx_audit_actor
    ON merchant_access.audit_events (actor_user_id);