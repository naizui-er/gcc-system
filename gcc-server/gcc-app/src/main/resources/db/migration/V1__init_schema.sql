-- =============================================================================
-- GCC (网格管控中心) PostgreSQL 16 生产级全量初始化 DDL
-- 基准来源：docs/04-GCC数据库DDL与OpenAPI核心接口规范.md
-- 兼容性：PostgreSQL 16（兼容 openGauss / KingbaseES PG 模式）
-- =============================================================================

-- =============================================================================
-- 1.1 系统状态与 5 级网格目录（补全接入模式与路径前缀）
-- =============================================================================

-- 1. 系统全局配置（如 kill_switch、auth_mode、ecc_gateway_url）
CREATE TABLE sys_state (
    state_key   VARCHAR(128) PRIMARY KEY,
    state_val   TEXT NOT NULL,
    updated_by  VARCHAR(64),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 2. 五级网格树（属地 > 数据中心 > 机房 > 网络分区 > 元网格）
CREATE TABLE grids (
    grid_id           VARCHAR(64) PRIMARY KEY,
    parent_id         VARCHAR(64) REFERENCES grids(grid_id),
    level             VARCHAR(24) NOT NULL CHECK (level IN ('region','datacenter','room','zone','meta_grid')),
    name              VARCHAR(128) NOT NULL,
    code              VARCHAR(64) NOT NULL UNIQUE,
    path_codes        VARCHAR(512) NOT NULL, -- 例如 '/GRD-REG-SH/GRD-DC-SH1/.../' 用于权限与范围前缀匹配
    description       TEXT NOT NULL DEFAULT '',
    phase             VARCHAR(64) NOT NULL DEFAULT '',
    vendor_summary    VARCHAR(256) NOT NULL DEFAULT '',
    responsible_unit  VARCHAR(128) NOT NULL DEFAULT '',
    grid_mode         VARCHAR(16) NOT NULL DEFAULT 'newborn' CHECK (grid_mode IN ('newborn','legacy')),
    vendor_platform   VARCHAR(32) NOT NULL DEFAULT 'gcc_native',
    capability_level  VARCHAR(8)  NOT NULL DEFAULT 'L3' CHECK (capability_level IN ('L1','L2','L3')),
    adapter_endpoint  VARCHAR(256) NOT NULL DEFAULT '',
    declared_types    JSONB NOT NULL DEFAULT '[]'::jsonb,
    declared_actions  JSONB NOT NULL DEFAULT '[]'::jsonb,
    sort_order        INT NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_grids_parent ON grids(parent_id);
CREATE INDEX idx_grids_path ON grids(path_codes text_pattern_ops);

-- =============================================================================
-- 1.2 权限中心、统一认证 SPI 与四眼审批表
-- =============================================================================

-- 3. 用户主表（支持统一认证中心 SSO 与本地认证双模）
CREATE TABLE sys_users (
    user_id            VARCHAR(64) PRIMARY KEY,
    username           VARCHAR(64) NOT NULL UNIQUE,
    real_name          VARCHAR(64) NOT NULL,
    emp_no             VARCHAR(64),
    dept_name          VARCHAR(128),
    auth_source        VARCHAR(16) NOT NULL DEFAULT 'local' CHECK (auth_source IN ('sso','local')),
    external_subject   VARCHAR(128), -- 统一认证中心全局唯一标识
    password_hash      VARCHAR(128), -- SM3(salt + password)
    password_salt      VARCHAR(64),
    mfa_secret_enc     TEXT,         -- SM4-GCM 加密的 TOTP 密钥
    mobile_enc         TEXT,         -- SM4-GCM 加密手机号
    status             VARCHAR(16) NOT NULL DEFAULT 'active' CHECK (status IN ('active','locked','disabled')),
    failed_login_count INT NOT NULL DEFAULT 0,
    locked_until       TIMESTAMPTZ,
    pwd_updated_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX uk_sys_users_ext ON sys_users(auth_source, external_subject) WHERE external_subject IS NOT NULL;

-- 4. 角色表
CREATE TABLE sys_roles (
    role_id              VARCHAR(64) PRIMARY KEY,
    role_code            VARCHAR(32) NOT NULL UNIQUE,
    role_name            VARCHAR(64) NOT NULL,
    max_risk_level       VARCHAR(16) NOT NULL DEFAULT 'low' CHECK (max_risk_level IN ('low','medium','high')),
    allowed_categories   JSONB NOT NULL DEFAULT '[]'::jsonb, -- '["*"]' 表示全分类
    is_builtin           BOOLEAN NOT NULL DEFAULT FALSE,
    status               VARCHAR(16) NOT NULL DEFAULT 'active',
    created_at           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 5. 用户-角色绑定（支持值班临时授权有效期）
CREATE TABLE sys_user_roles (
    id          BIGSERIAL PRIMARY KEY,
    user_id     VARCHAR(64) NOT NULL REFERENCES sys_users(user_id) ON DELETE CASCADE,
    role_id     VARCHAR(64) NOT NULL REFERENCES sys_roles(role_id) ON DELETE CASCADE,
    expires_at  TIMESTAMPTZ,
    granted_by  VARCHAR(64),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (user_id, role_id)
);

-- 6. 权限点字典 & 角色权限关联
CREATE TABLE sys_permissions (
    perm_id      VARCHAR(64) PRIMARY KEY,
    perm_code    VARCHAR(128) NOT NULL UNIQUE, -- 如 'manage:cmdb:edit'
    perm_name    VARCHAR(128) NOT NULL,
    perm_type    VARCHAR(16) NOT NULL CHECK (perm_type IN ('menu','button','api')),
    domain       VARCHAR(32) NOT NULL,
    api_pattern  VARCHAR(256),
    http_method  VARCHAR(16),
    parent_id    VARCHAR(64)
);

CREATE TABLE sys_role_permissions (
    role_id  VARCHAR(64) NOT NULL REFERENCES sys_roles(role_id) ON DELETE CASCADE,
    perm_id  VARCHAR(64) NOT NULL REFERENCES sys_permissions(perm_id) ON DELETE CASCADE,
    PRIMARY KEY (role_id, perm_id)
);

-- 7. 用户多级网格与业务数据域授权
CREATE TABLE sys_user_grid_scopes (
    scope_id             VARCHAR(64) PRIMARY KEY,
    user_id              VARCHAR(64) NOT NULL REFERENCES sys_users(user_id) ON DELETE CASCADE,
    grid_id              VARCHAR(64) NOT NULL REFERENCES grids(grid_id) ON DELETE CASCADE,
    grid_path_prefix     VARCHAR(512) NOT NULL,
    allowed_type_codes   JSONB NOT NULL DEFAULT '[]'::jsonb, -- 空数组表示全部 CI 类型
    allowed_biz_systems  JSONB NOT NULL DEFAULT '[]'::jsonb, -- 空数组表示全部业务系统
    access_mode          VARCHAR(16) NOT NULL DEFAULT 'operate' CHECK (access_mode IN ('read','operate','admin')),
    created_at           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_grid_scope_user ON sys_user_grid_scopes(user_id);

-- 8. 高风险双人复核（四眼原则）策略与审批单
CREATE TABLE sys_approval_policies (
    approval_policy_id        VARCHAR(64) PRIMARY KEY,
    name                      VARCHAR(128) NOT NULL,
    trigger_type              VARCHAR(32) NOT NULL CHECK (trigger_type IN ('risk_high','action_id','kill_switch','ci_unlock','policy_enable')),
    target_ref                VARCHAR(64),
    require_distinct_approver BOOLEAN NOT NULL DEFAULT TRUE,
    approver_roles            JSONB NOT NULL DEFAULT '["lead","admin"]'::jsonb,
    expire_minutes            INT NOT NULL DEFAULT 120,
    enabled                   BOOLEAN NOT NULL DEFAULT TRUE
);

CREATE TABLE sys_approval_requests (
    request_id          VARCHAR(64) PRIMARY KEY,
    grid_id             VARCHAR(64) NOT NULL,
    approval_policy_id  VARCHAR(64) REFERENCES sys_approval_policies(approval_policy_id),
    applicant_id        VARCHAR(64) NOT NULL,
    applicant_name      VARCHAR(64) NOT NULL,
    action_code         VARCHAR(64) NOT NULL,
    target_summary      VARCHAR(256) NOT NULL,
    payload_json        JSONB NOT NULL,
    payload_sm3_digest  VARCHAR(64) NOT NULL,
    status              VARCHAR(16) NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','approved','rejected','expired','executed')),
    approver_id         VARCHAR(64),
    approver_name       VARCHAR(64),
    approve_comment     TEXT,
    approved_at         TIMESTAMPTZ,
    expires_at          TIMESTAMPTZ NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_four_eyes CHECK (approver_id IS NULL OR approver_id <> applicant_id)
);
CREATE INDEX idx_approval_grid_status ON sys_approval_requests(grid_id, status);

-- 9. 带内/带外凭据托管库（SM4-GCM 加密）与南北向服务账号
CREATE TABLE sys_credentials (
    cred_id            VARCHAR(64) PRIMARY KEY,
    cred_name          VARCHAR(128) NOT NULL,
    cred_type          VARCHAR(24) NOT NULL CHECK (cred_type IN ('ssh_key','ssh_pwd','snmpv3','ipmi_bmc','redfish','openapi')),
    grid_id            VARCHAR(64) NOT NULL,
    username           VARCHAR(128),
    secret_ciphertext  TEXT NOT NULL,
    extra_meta_json    JSONB NOT NULL DEFAULT '{}'::jsonb,
    key_version        INT NOT NULL DEFAULT 1,
    last_rotated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_by         VARCHAR(64) NOT NULL
);

CREATE TABLE sys_service_accounts (
    svc_id           VARCHAR(64) PRIMARY KEY,
    svc_name         VARCHAR(128) NOT NULL,
    svc_type         VARCHAR(24) NOT NULL CHECK (svc_type IN ('ecc_gateway','vendor_adapter','webhook_source')),
    app_key          VARCHAR(64) NOT NULL UNIQUE,
    app_secret_sm3   VARCHAR(128) NOT NULL,
    sm2_public_key   TEXT,
    allowed_grids    JSONB NOT NULL DEFAULT '[]'::jsonb,
    ip_whitelist     JSONB NOT NULL DEFAULT '[]'::jsonb,
    status           VARCHAR(16) NOT NULL DEFAULT 'active'
);

-- =============================================================================
-- 1.3 管域（Manage）核心表（万台级索引优化）
-- =============================================================================

CREATE TABLE ci_types (
    type_id       VARCHAR(64) PRIMARY KEY,
    code          VARCHAR(64) NOT NULL UNIQUE,
    name          VARCHAR(128) NOT NULL,
    category      VARCHAR(64) NOT NULL,
    attr_schema   JSONB NOT NULL,
    draft_schema  JSONB,
    version       INT NOT NULL DEFAULT 1,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE ci_type_versions (
    version_id     VARCHAR(64) PRIMARY KEY,
    type_id        VARCHAR(64) NOT NULL REFERENCES ci_types(type_id),
    version        INT NOT NULL,
    attr_schema    JSONB NOT NULL,
    change_summary TEXT NOT NULL,
    published_by   VARCHAR(64) NOT NULL,
    published_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE cis (
    ci_id            VARCHAR(64) PRIMARY KEY,
    name             VARCHAR(128) NOT NULL,
    type_code        VARCHAR(64) NOT NULL,
    type_name        VARCHAR(64) NOT NULL,
    ip               INET NOT NULL,
    room             VARCHAR(64) NOT NULL,
    biz_system       VARCHAR(128) NOT NULL,
    platform         VARCHAR(64) NOT NULL,
    status           VARCHAR(24) NOT NULL CHECK (status IN ('active','maintenance','manual_locked','retired')),
    collect_status   VARCHAR(16) NOT NULL DEFAULT 'healthy' CHECK (collect_status IN ('healthy','unreachable','unmonitored')),
    owner            VARCHAR(64) NOT NULL,
    tags             JSONB NOT NULL DEFAULT '[]'::jsonb,
    attrs            JSONB NOT NULL DEFAULT '{}'::jsonb,
    source           VARCHAR(16) NOT NULL CHECK (source IN ('discovery','import','manual')),
    external_source  VARCHAR(32),
    external_id      VARCHAR(128),
    serial_number    VARCHAR(128),
    grid_id          VARCHAR(64) NOT NULL REFERENCES grids(grid_id),
    last_collect_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
-- 万台级核心索引
CREATE INDEX idx_cis_grid_status_type ON cis(grid_id, status, type_code);
CREATE INDEX idx_cis_ip ON cis(ip);
CREATE INDEX idx_cis_biz ON cis(biz_system);
CREATE INDEX idx_cis_attrs_gin ON cis USING GIN (attrs);
CREATE UNIQUE INDEX uk_cis_external ON cis(external_source, external_id) WHERE external_source IS NOT NULL AND external_id IS NOT NULL;
CREATE INDEX idx_cis_sn ON cis(serial_number) WHERE serial_number IS NOT NULL;

CREATE TABLE ci_relations (
    relation_id    VARCHAR(64) PRIMARY KEY,
    source_ci_id   VARCHAR(64) NOT NULL REFERENCES cis(ci_id),
    target_ci_id   VARCHAR(64) NOT NULL REFERENCES cis(ci_id),
    relation_type  VARCHAR(24) NOT NULL CHECK (relation_type IN ('connects','hosts','depends_on','replicates_to','belongs_to')),
    source         VARCHAR(16) NOT NULL,
    confidence     NUMERIC(3,2) NOT NULL DEFAULT 1.00,
    UNIQUE (source_ci_id, target_ci_id, relation_type)
);
CREATE INDEX idx_rel_target ON ci_relations(target_ci_id);

CREATE TABLE discovery_queue (
    item_id             VARCHAR(64) PRIMARY KEY,
    task_id             VARCHAR(64) NOT NULL,
    name                VARCHAR(128) NOT NULL,
    type_code           VARCHAR(64) NOT NULL,
    ip                  INET NOT NULL,
    room                VARCHAR(64) NOT NULL DEFAULT '',
    biz_system          VARCHAR(128) NOT NULL DEFAULT '',
    platform            VARCHAR(64) NOT NULL,
    external_source     VARCHAR(32),
    external_id         VARCHAR(128),
    attrs               JSONB NOT NULL DEFAULT '{}'::jsonb,
    inferred_relations  JSONB NOT NULL DEFAULT '[]'::jsonb,
    status              VARCHAR(16) NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','confirmed','ignored')),
    grid_id             VARCHAR(64) NOT NULL,
    discovered_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_discovery_grid_status ON discovery_queue(grid_id, status);

CREATE TABLE config_baselines (
    baseline_id   VARCHAR(64) PRIMARY KEY,
    ci_id         VARCHAR(64) NOT NULL REFERENCES cis(ci_id),
    ci_name       VARCHAR(128) NOT NULL,
    config_item   VARCHAR(128) NOT NULL,
    baseline_val  TEXT NOT NULL,
    current_val   TEXT NOT NULL,
    is_compliant  BOOLEAN NOT NULL,
    risk_level    VARCHAR(16) NOT NULL,
    snapshot_uri  VARCHAR(256),
    rule_note     TEXT NOT NULL DEFAULT '',
    checked_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_baselines_ci_comp ON config_baselines(ci_id, is_compliant);

CREATE TABLE ci_lifecycle_events (
    event_id     VARCHAR(64) PRIMARY KEY,
    ci_id        VARCHAR(64) NOT NULL,
    stage        VARCHAR(24) NOT NULL,
    from_status  VARCHAR(24) NOT NULL,
    to_status    VARCHAR(24) NOT NULL,
    reason       TEXT NOT NULL,
    operator     VARCHAR(64) NOT NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_lce_ci_ts ON ci_lifecycle_events(ci_id, created_at DESC);

-- =============================================================================
-- 1.4 监、控、维、审核心表（含按月分区表设计）
-- =============================================================================

-- 采集任务与阈值规则
CREATE TABLE collect_tasks (
    task_id       VARCHAR(64) PRIMARY KEY,
    grid_id       VARCHAR(64) NOT NULL,
    name          VARCHAR(128) NOT NULL,
    protocol      VARCHAR(16) NOT NULL,
    detect_mode   VARCHAR(16) NOT NULL DEFAULT 'interval',
    target_scope  VARCHAR(256) NOT NULL,
    cred_id       VARCHAR(64) REFERENCES sys_credentials(cred_id),
    interval_sec  INT NOT NULL DEFAULT 60,
    success_rate  NUMERIC(5,2) NOT NULL DEFAULT 100.0,
    status        VARCHAR(16) NOT NULL DEFAULT 'running',
    last_run_at   TIMESTAMPTZ
);

CREATE TABLE threshold_rules (
    rule_id              VARCHAR(64) PRIMARY KEY,
    grid_id              VARCHAR(64) NOT NULL DEFAULT 'ALL',
    scope_type           VARCHAR(16) NOT NULL CHECK (scope_type IN ('type','ci')),
    scope_value          VARCHAR(64) NOT NULL,
    scope_label          VARCHAR(128) NOT NULL,
    metric_name          VARCHAR(64) NOT NULL,
    metric_label         VARCHAR(128) NOT NULL,
    base_threshold       NUMERIC(10,2) NOT NULL,
    window_range         VARCHAR(32) NOT NULL,
    window_threshold     NUMERIC(10,2) NOT NULL,
    learning_offset_pct  NUMERIC(5,2) NOT NULL DEFAULT 18.0,
    alarm_level          VARCHAR(16) NOT NULL DEFAULT 'major',
    enabled              BOOLEAN NOT NULL DEFAULT TRUE,
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 告警中心（核心高频表：按 fingerprint 去重聚合）
CREATE TABLE alarms (
    alarm_id          VARCHAR(64) PRIMARY KEY,
    fingerprint       VARCHAR(128) NOT NULL,
    grid_id           VARCHAR(64) NOT NULL,
    ci_id             VARCHAR(64) NOT NULL,
    ci_name           VARCHAR(128) NOT NULL,
    ci_ip             INET NOT NULL,
    type_code         VARCHAR(64) NOT NULL,
    biz_system        VARCHAR(128) NOT NULL,
    rule_id           VARCHAR(64) NOT NULL,
    level             VARCHAR(16) NOT NULL CHECK (level IN ('critical','major','minor','warning')),
    title             VARCHAR(256) NOT NULL,
    description       TEXT NOT NULL,
    metric_name       VARCHAR(64) NOT NULL,
    metric_value      NUMERIC(12,2) NOT NULL,
    threshold         NUMERIC(12,2) NOT NULL,
    status            VARCHAR(16) NOT NULL CHECK (status IN ('active','acked','handling','recovered','closed','suppressed')),
    occur_count       INT NOT NULL DEFAULT 1,
    converged_count   INT NOT NULL DEFAULT 1,
    ecc_reported      BOOLEAN NOT NULL DEFAULT FALSE,
    ticket_id         VARCHAR(64),
    external_source   VARCHAR(32),
    external_alarm_id VARCHAR(128),
    first_at          TIMESTAMPTZ NOT NULL,
    last_at           TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_alarms_grid_status ON alarms(grid_id, status, level);
CREATE INDEX idx_alarms_fp_active ON alarms(fingerprint) WHERE status IN ('active','acked','handling');

-- 原子动作、门户应用、策略、编排与工单
CREATE TABLE actions (
    action_id                   VARCHAR(64) PRIMARY KEY,
    name                        VARCHAR(128) NOT NULL,
    category                    VARCHAR(64) NOT NULL,
    version                     VARCHAR(24) NOT NULL,
    impl_type                   VARCHAR(24) NOT NULL CHECK (impl_type IN ('script','api','platform_rpc')),
    param_schema                JSONB NOT NULL,
    risk_level                  VARCHAR(16) NOT NULL CHECK (risk_level IN ('low','medium','high')),
    read_only                   BOOLEAN NOT NULL DEFAULT FALSE,
    verify_delay_sec            INT NOT NULL DEFAULT 20,
    rollback_action_id          VARCHAR(64),
    whitelist_types             JSONB NOT NULL,
    supported_vendors           JSONB NOT NULL DEFAULT '[]'::jsonb,
    supported_integrators       JSONB NOT NULL DEFAULT '[]'::jsonb,
    supported_service_vendors   JSONB NOT NULL DEFAULT '[]'::jsonb,
    source                      VARCHAR(16) NOT NULL,
    playbook_ref                VARCHAR(256) NOT NULL DEFAULT '',
    description                 TEXT NOT NULL,
    command_template            TEXT NOT NULL DEFAULT '',
    principle                   TEXT NOT NULL DEFAULT ''
);

CREATE TABLE apps (
    app_id                     VARCHAR(64) PRIMARY KEY,
    name                       VARCHAR(128) NOT NULL,
    category                   VARCHAR(64) NOT NULL,
    icon                       VARCHAR(64) NOT NULL,
    target_types               JSONB NOT NULL,
    supported_vendors          JSONB NOT NULL DEFAULT '[]'::jsonb,
    supported_integrators      JSONB NOT NULL DEFAULT '[]'::jsonb,
    supported_service_vendors  JSONB NOT NULL DEFAULT '[]'::jsonb,
    multi_select               BOOLEAN NOT NULL DEFAULT FALSE,
    param_schema               JSONB NOT NULL,
    action_id                  VARCHAR(64) NOT NULL REFERENCES actions(action_id),
    result_view                VARCHAR(24) NOT NULL,
    risk_level                 VARCHAR(16) NOT NULL,
    help_text                  TEXT NOT NULL,
    is_deep                    BOOLEAN NOT NULL DEFAULT FALSE,
    flow_id                    VARCHAR(64),
    author_type                VARCHAR(16) NOT NULL DEFAULT 'builtin',
    author_name                VARCHAR(64) NOT NULL DEFAULT '平台内置能力',
    skill_spec                 JSONB NOT NULL DEFAULT '{}'::jsonb
);

CREATE TABLE policies (
    policy_id      VARCHAR(64) PRIMARY KEY,
    grid_id        VARCHAR(64) NOT NULL DEFAULT 'ALL',
    name           VARCHAR(128) NOT NULL,
    policy_type    VARCHAR(24) NOT NULL CHECK (policy_type IN ('self_heal','failover','ticket_auto','custom')),
    trigger_cfg    JSONB NOT NULL,
    target_cfg     JSONB NOT NULL,
    action_cfg     JSONB NOT NULL,
    constraints    JSONB NOT NULL,
    priority       INT NOT NULL DEFAULT 10,
    status         VARCHAR(16) NOT NULL CHECK (status IN ('draft','dry_run','enabled','paused','retired')),
    hit_count      INT NOT NULL DEFAULT 0,
    success_count  INT NOT NULL DEFAULT 0,
    last_hit_at    TIMESTAMPTZ,
    created_by     VARCHAR(64) NOT NULL
);

CREATE TABLE workflows (
    flow_id      VARCHAR(64) PRIMARY KEY,
    name         VARCHAR(128) NOT NULL,
    description  TEXT NOT NULL,
    nodes_json   JSONB NOT NULL,
    edges_json   JSONB NOT NULL,
    version      VARCHAR(24) NOT NULL,
    status       VARCHAR(16) NOT NULL,
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE ecc_tickets (
    ticket_id        VARCHAR(64) PRIMARY KEY,
    grid_id          VARCHAR(64) NOT NULL,
    ticket_type      VARCHAR(64) NOT NULL,
    priority         VARCHAR(16) NOT NULL,
    targets          JSONB NOT NULL,
    actions          JSONB NOT NULL,
    alarm_info       JSONB,
    key_info         TEXT NOT NULL,
    window_cfg       JSONB NOT NULL,
    idempotency_key  VARCHAR(128) NOT NULL UNIQUE,
    status           VARCHAR(24) NOT NULL,
    reason_code      VARCHAR(48),
    reason_msg       TEXT,
    receipt          JSONB NOT NULL DEFAULT '{}'::jsonb,
    job_id           VARCHAR(64),
    created_at       TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 作业主表与人工待办
CREATE TABLE jobs (
    job_id             VARCHAR(64) PRIMARY KEY,
    grid_id            VARCHAR(64) NOT NULL,
    source_type        VARCHAR(24) NOT NULL,
    source_ref         VARCHAR(64) NOT NULL,
    action_id          VARCHAR(64) NOT NULL,
    action_name        VARCHAR(128) NOT NULL,
    targets            JSONB NOT NULL,
    params             JSONB NOT NULL,
    status             VARCHAR(24) NOT NULL,
    verify_status      VARCHAR(24) NOT NULL,
    verify_detail      TEXT NOT NULL DEFAULT '',
    operator           VARCHAR(128) NOT NULL,
    approval_req_id    VARCHAR(64),
    started_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at        TIMESTAMPTZ,
    ecc_report_id      VARCHAR(64),
    ecc_report_status  VARCHAR(16)
);
CREATE INDEX idx_jobs_grid_started ON jobs(grid_id, started_at DESC);

CREATE TABLE manual_tasks (
    task_id       VARCHAR(64) PRIMARY KEY,
    grid_id       VARCHAR(64) NOT NULL,
    title         VARCHAR(256) NOT NULL,
    source_type   VARCHAR(32) NOT NULL,
    source_ref    VARCHAR(64) NOT NULL,
    ci_id         VARCHAR(64) NOT NULL,
    ci_name       VARCHAR(128) NOT NULL,
    reason        TEXT NOT NULL,
    context       JSONB NOT NULL DEFAULT '{}'::jsonb,
    status        VARCHAR(16) NOT NULL DEFAULT 'open',
    assignee      VARCHAR(64) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_manual_grid_status ON manual_tasks(grid_id, status);

-- 作业步骤流水（按月分区表，支撑万台级高频执行日志）
CREATE TABLE job_steps (
    step_id       VARCHAR(64) NOT NULL,
    job_id        VARCHAR(64) NOT NULL,
    seq           INT NOT NULL,
    ci_id         VARCHAR(64) NOT NULL,
    ci_name       VARCHAR(128) NOT NULL,
    action_name   VARCHAR(128) NOT NULL,
    rendered_cmd  TEXT NOT NULL,
    output        TEXT NOT NULL,
    duration_ms   INT NOT NULL,
    status        VARCHAR(16) NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (step_id, created_at)
) PARTITION BY RANGE (created_at);

CREATE TABLE job_steps_2026_12 PARTITION OF job_steps
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');
CREATE TABLE job_steps_2027_01 PARTITION OF job_steps
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');
CREATE TABLE job_steps_default PARTITION OF job_steps DEFAULT;

-- ECC 上报台账与本地事务 Outbox 表
CREATE TABLE ecc_reports (
    record_id      VARCHAR(64) PRIMARY KEY,
    grid_id        VARCHAR(64) NOT NULL,
    alarm_id       VARCHAR(64) NOT NULL,
    ci_id          VARCHAR(64) NOT NULL,
    ci_name        VARCHAR(128) NOT NULL,
    report_type    VARCHAR(24) NOT NULL,
    payload        JSONB NOT NULL,
    status         VARCHAR(16) NOT NULL,
    retry_count    INT NOT NULL DEFAULT 0,
    fail_reason    TEXT,
    response_body  JSONB,
    sent_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE outbox_events (
    event_id      BIGSERIAL PRIMARY KEY,
    aggregate_id  VARCHAR(64) NOT NULL,
    event_type    VARCHAR(64) NOT NULL,
    payload       JSONB NOT NULL,
    status        VARCHAR(16) NOT NULL DEFAULT 'pending',
    retry_count   INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE INDEX idx_outbox_pending ON outbox_events(status, next_retry_at) WHERE status IN ('pending','failed');

-- 操作审计链（按月分区 + 国密 SM3 链式防篡改 + DB 层禁止 UPDATE/DELETE）
CREATE TABLE audit_logs (
    audit_id    VARCHAR(64) NOT NULL,
    ts          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    domain      VARCHAR(24) NOT NULL,
    grid_id     VARCHAR(64) NOT NULL,
    operator    VARCHAR(128) NOT NULL,
    role        VARCHAR(64) NOT NULL,
    action_type VARCHAR(64) NOT NULL,
    target      VARCHAR(256) NOT NULL,
    before_val  TEXT NOT NULL,
    after_val   TEXT NOT NULL,
    result      VARCHAR(16) NOT NULL,
    prev_hash   VARCHAR(64) NOT NULL,
    hash        VARCHAR(64) NOT NULL, -- 国密 SM3 摘要
    job_id      VARCHAR(64),
    detail      JSONB,
    PRIMARY KEY (audit_id, ts)
) PARTITION BY RANGE (ts);
CREATE INDEX idx_audit_domain_grid_ts ON audit_logs(domain, grid_id, ts DESC);

CREATE TABLE audit_logs_2026_12 PARTITION OF audit_logs
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');
CREATE TABLE audit_logs_2027_01 PARTITION OF audit_logs
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');
CREATE TABLE audit_logs_default PARTITION OF audit_logs DEFAULT;

-- DB 层防篡改触发器：严禁对审计链执行 UPDATE / DELETE
CREATE OR REPLACE FUNCTION fn_audit_logs_immutable()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'audit_logs is append-only; % operation is forbidden', TG_OP;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_logs_immutable
BEFORE UPDATE OR DELETE ON audit_logs
FOR EACH ROW EXECUTE FUNCTION fn_audit_logs_immutable();
