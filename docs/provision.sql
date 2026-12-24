-- Historical database reference only. The BFF no longer provisions or queries this database.
-- Connect to the configured PostgreSQL database before executing. For fresh installations only.

-- 1. Create schema
CREATE SCHEMA IF NOT EXISTS core;

-- 2. Tenant master table
CREATE TABLE IF NOT EXISTS core.tenants (
    tenant_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),

    tenant_name VARCHAR(200) NOT NULL,
    tenant_code VARCHAR(50) NOT NULL UNIQUE,

    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',

    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- 3. User master table
CREATE TABLE IF NOT EXISTS core.users (
    user_id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id UUID NOT NULL CONSTRAINT fk_users_tenant REFERENCES core.tenants (tenant_id),
    username VARCHAR(150) NOT NULL
        CONSTRAINT chk_users_username CHECK (username COLLATE "C" ~ '^[A-Za-z0-9._@+-]{3,150}$'),
    first_name VARCHAR(100),
    middle_name VARCHAR(100),
    last_name VARCHAR(100),
    password_hash TEXT NOT NULL, -- Store BCrypt hashes only.
    email VARCHAR(254),
    role VARCHAR(100) NOT NULL DEFAULT 'ADMIN',
    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE'
        CONSTRAINT chk_users_status CHECK (status IN ('ACTIVE', 'INACTIVE', 'LOCKED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_users_tenant_email UNIQUE (tenant_id, email)
);

-- 4. Indexes
CREATE UNIQUE INDEX IF NOT EXISTS uq_users_tenant_username_ci
    ON core.users (tenant_id, lower(username));

CREATE INDEX IF NOT EXISTS idx_users_username
    ON core.users (username);

CREATE INDEX IF NOT EXISTS idx_users_tenant_id
    ON core.users (tenant_id);

CREATE INDEX IF NOT EXISTS idx_users_email
    ON core.users (email);

-- 5. Optional demo data. Run the INSERT statements inside this block once
-- on an empty development database only. Both users share a password.
/*
INSERT INTO core.tenants (
    tenant_id,
    tenant_name,
    tenant_code,
    status,
    created_at
)
VALUES
(
    '11111111-1111-4111-8111-111111111111',
    'HDFC Bank',
    'HDFC',
    'ACTIVE',
    CURRENT_TIMESTAMP
),
(
    '22222222-2222-4222-8222-222222222222',
    'ICICI Bank',
    'ICICI',
    'ACTIVE',
    CURRENT_TIMESTAMP
),
(
    '33333333-3333-4333-8333-333333333333',
    'Axis Bank',
    'AXIS',
    'ACTIVE',
    CURRENT_TIMESTAMP
);

INSERT INTO core.users (
    user_id, tenant_id, username, password_hash, email, role, status
)
VALUES
(
    'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    '11111111-1111-4111-8111-111111111111',
    'hdfc_admin',
    '$2a$12$puWzdtUGlCA7OE/5Pb.veO1Wx8VxpCUlAQmjDAu2jrKV.hTw/4Y86',
    'rahul@hdfc.example',
    'ADMIN',
    'ACTIVE'
),
(
    'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    '22222222-2222-4222-8222-222222222222',
    'icici_admin',
    '$2a$12$puWzdtUGlCA7OE/5Pb.veO1Wx8VxpCUlAQmjDAu2jrKV.hTw/4Y86',
    'amit@icici.example',
    'ADMIN',
    'ACTIVE'
);

-- Includes password hashes. Keep output private.
SELECT * FROM core.users;
*/
