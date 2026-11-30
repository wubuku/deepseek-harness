-- SceneMill Cloud Agent PoC: Externalized DSH Session Persistence + PostgreSQL FORCE RLS
-- Aligned with SceneMill multitenancy rules:
--   1. scenemill_app role MUST be NOBYPASSRLS
--   2. Transaction-local GUC: SELECT set_config('app.current_tenant_id', ?, true)
--   3. Fail-closed when GUC is unset (current_setting(..., true) returns NULL -> 0 rows)
--   4. Zero SELECT ... FOR UPDATE; lease ownership uses generation CAS

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'scenemill_app') THEN
        CREATE ROLE scenemill_app LOGIN PASSWORD 'poc_app_password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
    END IF;
END
$$;

CREATE TABLE agent_session (
    id              VARCHAR(64)  PRIMARY KEY,
    tenant_id       VARCHAR(64)  NOT NULL,
    project_id      VARCHAR(64)  NOT NULL,
    owner_user_id   VARCHAR(64)  NOT NULL,
    preset          VARCHAR(64)  NOT NULL,
    format_version  INTEGER      NOT NULL DEFAULT 2,
    header_json     JSONB        NOT NULL,
    inherited_count INTEGER      NOT NULL DEFAULT 0,
    last_seq        INTEGER      NOT NULL DEFAULT -1,
    revision        BIGINT       NOT NULL DEFAULT 0,
    status          VARCHAR(32)  NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_agent_session_tenant_project
    ON agent_session (tenant_id, project_id, updated_at DESC);

CREATE TABLE agent_session_event (
    session_id      VARCHAR(64)  NOT NULL REFERENCES agent_session(id) ON DELETE CASCADE,
    tenant_id       VARCHAR(64)  NOT NULL,
    seq             INTEGER      NOT NULL,
    event_type      VARCHAR(64)  NOT NULL,
    payload_json    JSONB        NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (session_id, seq)
);

CREATE INDEX idx_agent_session_event_tenant
    ON agent_session_event (tenant_id, session_id, seq);

CREATE TABLE agent_session_lease (
    session_id       VARCHAR(64)  PRIMARY KEY REFERENCES agent_session(id) ON DELETE CASCADE,
    tenant_id        VARCHAR(64)  NOT NULL,
    owner_worker_id  VARCHAR(128) NOT NULL,
    generation       BIGINT       NOT NULL DEFAULT 1,
    lease_expires_at TIMESTAMPTZ  NOT NULL,
    updated_at       TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

-- Enable & FORCE RLS on all three tenant tables
ALTER TABLE agent_session       ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent_session       FORCE  ROW LEVEL SECURITY;
ALTER TABLE agent_session_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent_session_event FORCE  ROW LEVEL SECURITY;
ALTER TABLE agent_session_lease ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent_session_lease FORCE  ROW LEVEL SECURITY;

CREATE POLICY agent_session_tenant_isolation ON agent_session
    USING (tenant_id = current_setting('app.current_tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.current_tenant_id', true));

CREATE POLICY agent_session_event_tenant_isolation ON agent_session_event
    USING (tenant_id = current_setting('app.current_tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.current_tenant_id', true));

CREATE POLICY agent_session_lease_tenant_isolation ON agent_session_lease
    USING (tenant_id = current_setting('app.current_tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.current_tenant_id', true));

GRANT SELECT, INSERT, UPDATE, DELETE ON agent_session, agent_session_event, agent_session_lease TO scenemill_app;
