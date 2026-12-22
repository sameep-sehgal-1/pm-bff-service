-- Connect to the outseer database before executing.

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

    username VARCHAR(100) NOT NULL,

    first_name VARCHAR(100) NOT NULL,
    middle_name VARCHAR(100),
    last_name VARCHAR(100) NOT NULL,

    email VARCHAR(255) NOT NULL,

    password_hash VARCHAR(255) NOT NULL,

    tenant_id UUID NOT NULL,

    status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',

    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

    CONSTRAINT fk_users_tenant
        FOREIGN KEY (tenant_id)
        REFERENCES core.tenants (tenant_id),

    CONSTRAINT uq_users_tenant_username
        UNIQUE (tenant_id, username),

    CONSTRAINT uq_users_tenant_email
        UNIQUE (tenant_id, email)
);

-- 4. Indexes
CREATE INDEX IF NOT EXISTS idx_users_tenant_id
    ON core.users (tenant_id);

CREATE INDEX IF NOT EXISTS idx_users_email
    ON core.users (email);

CREATE INDEX IF NOT EXISTS idx_users_username
    ON core.users (username);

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
    user_id,
    username,
    first_name,
    middle_name,
    last_name,
    email,
    password_hash,
    tenant_id,
    status,
    created_at,
    updated_at
)
VALUES
(
    'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    'hdfc_admin',
    'Rahul',
    'Kumar',
    'Sharma',
    'rahul@hdfc.example',
    '$2a$12$puWzdtUGlCA7OE/5Pb.veO1Wx8VxpCUlAQmjDAu2jrKV.hTw/4Y86',
    '11111111-1111-4111-8111-111111111111',
    'ACTIVE',
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP
),
(
    'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    'icici_admin',
    'Amit',
    NULL,
    'Verma',
    'amit@icici.example',
    '$2a$12$puWzdtUGlCA7OE/5Pb.veO1Wx8VxpCUlAQmjDAu2jrKV.hTw/4Y86',
    '22222222-2222-4222-8222-222222222222',
    'ACTIVE',
    CURRENT_TIMESTAMP,
    CURRENT_TIMESTAMP
);

-- Includes password hashes. Keep output private.
SELECT * FROM core.users;
*/
