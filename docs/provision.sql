-- Run manually in outseer with PostgreSQL 13+ before deployment.
BEGIN;
CREATE SCHEMA IF NOT EXISTS core;

CREATE TABLE IF NOT EXISTS core.tenants (
  tenant_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_name varchar(200) NOT NULL,
  tenant_code varchar(50) NOT NULL UNIQUE,
  status varchar(20) NOT NULL DEFAULT 'ACTIVE',
  created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS core.users (
  user_id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  username varchar(100) NOT NULL CHECK (username = lower(username)),
  first_name varchar(100),
  middle_name varchar(100),
  last_name varchar(100),
  email varchar(255),
  password_hash varchar(255) NOT NULL,
  tenant_id uuid NOT NULL REFERENCES core.tenants(tenant_id),
  status varchar(20) NOT NULL DEFAULT 'ACTIVE',
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT uq_users_tenant_username UNIQUE (tenant_id, username),
  CONSTRAINT uq_users_tenant_email UNIQUE (tenant_id, email)
);

-- Both unique indexes also cover tenant_id lookups.
CREATE INDEX IF NOT EXISTS users_username_idx ON core.users (username);
CREATE INDEX IF NOT EXISTS users_email_idx ON core.users (email);
COMMIT;
