-- SceneMill Cloud Agent Production Hardening Migration (V2)
-- Forward-only migration (V1__init_agent_session_rls.sql remains strictly immutable).
-- Adds:
--   1. agent_session_lease.cancel_requested_at for multi-replica cooperative cancellation
--   2. agent_proposal table (ENABLE + FORCE RLS) for durable Tier 2 human confirmation CAS
--   3. agent_llm_usage_ledger table (ENABLE + FORCE RLS) for 100 credits = 1 CNY billing ledger
--   4. Retention/archival index on agent_session_event(tenant_id, created_at)

ALTER TABLE agent_session_lease
    ADD COLUMN cancel_requested_at TIMESTAMPTZ;

CREATE INDEX idx_agent_session_event_tenant_created
    ON agent_session_event (tenant_id, created_at);

CREATE TABLE agent_proposal (
    id                  VARCHAR(64)    PRIMARY KEY,
    tenant_id           VARCHAR(64)    NOT NULL,
    project_id          VARCHAR(64)    NOT NULL,
    session_id          VARCHAR(64)    NOT NULL REFERENCES agent_session(id) ON DELETE CASCADE,
    owner_user_id       VARCHAR(64)    NOT NULL,
    action_type         VARCHAR(64)    NOT NULL,
    action_fingerprint  VARCHAR(128)   NOT NULL,
    payload_json        JSONB          NOT NULL,
    estimated_credits   NUMERIC(18, 4) NOT NULL,
    status              VARCHAR(32)    NOT NULL DEFAULT 'PENDING',
    target_task_id      VARCHAR(64),
    error_code          VARCHAR(64),
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW(),
    confirmed_at        TIMESTAMPTZ,
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_agent_proposal_tenant_session
    ON agent_proposal (tenant_id, session_id, created_at DESC);

CREATE INDEX idx_agent_proposal_tenant_project
    ON agent_proposal (tenant_id, project_id, status);

CREATE TABLE agent_llm_usage_ledger (
    id                  VARCHAR(64)    PRIMARY KEY,
    tenant_id           VARCHAR(64)    NOT NULL,
    project_id          VARCHAR(64)    NOT NULL,
    session_id          VARCHAR(64)    NOT NULL,
    user_id             VARCHAR(64)    NOT NULL,
    public_model_id     VARCHAR(128)   NOT NULL,
    prompt_tokens       INTEGER        NOT NULL DEFAULT 0,
    completion_tokens   INTEGER        NOT NULL DEFAULT 0,
    credits_cost        NUMERIC(18, 4) NOT NULL DEFAULT 0,
    status              VARCHAR(32)    NOT NULL DEFAULT 'RECORDED',
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_agent_llm_usage_tenant_created
    ON agent_llm_usage_ledger (tenant_id, created_at DESC);

-- Enable & FORCE RLS on both new tenant tables
ALTER TABLE agent_proposal          ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent_proposal          FORCE  ROW LEVEL SECURITY;
ALTER TABLE agent_llm_usage_ledger  ENABLE ROW LEVEL SECURITY;
ALTER TABLE agent_llm_usage_ledger  FORCE  ROW LEVEL SECURITY;

CREATE POLICY agent_proposal_tenant_isolation ON agent_proposal
    USING (tenant_id = current_setting('app.current_tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.current_tenant_id', true));

CREATE POLICY agent_llm_usage_ledger_tenant_isolation ON agent_llm_usage_ledger
    USING (tenant_id = current_setting('app.current_tenant_id', true))
    WITH CHECK (tenant_id = current_setting('app.current_tenant_id', true));

GRANT SELECT, INSERT, UPDATE, DELETE ON agent_proposal, agent_llm_usage_ledger TO scenemill_app;
