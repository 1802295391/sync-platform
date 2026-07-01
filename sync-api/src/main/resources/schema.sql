CREATE TABLE IF NOT EXISTS agents (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    agent_id    VARCHAR(64)  NOT NULL UNIQUE COMMENT 'Agent 唯一标识',
    host        VARCHAR(128) NOT NULL,
    port        INT          NOT NULL DEFAULT 8200,
    status      VARCHAR(16)  NOT NULL DEFAULT 'offline' COMMENT 'online/offline',
    last_heartbeat_at DATETIME,
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS devices (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    udid            VARCHAR(64)  NOT NULL UNIQUE COMMENT '设备序列号',
    model           VARCHAR(128),
    brand           VARCHAR(64),
    android_version VARCHAR(16),
    resolution_w    INT          NOT NULL DEFAULT 1080,
    resolution_h    INT          NOT NULL DEFAULT 2400,
    agent_id        VARCHAR(64)  NOT NULL COMMENT '归属 Agent',
    platform        INT          NOT NULL DEFAULT 1 COMMENT '1=Android 2=iOS',
    status          VARCHAR(16)  NOT NULL DEFAULT 'offline' COMMENT 'online/offline/occupied',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_agent_id (agent_id),
    INDEX idx_status (status)
);

CREATE TABLE IF NOT EXISTS sync_sessions (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    name             VARCHAR(128) NOT NULL,
    master_device_id BIGINT       NOT NULL,
    status           VARCHAR(16)  NOT NULL DEFAULT 'active' COMMENT 'active/closed',
    created_by       VARCHAR(64),
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    closed_at        DATETIME,
    INDEX idx_sync_sessions_master (master_device_id),
    FOREIGN KEY (master_device_id) REFERENCES devices(id)
);

CREATE TABLE IF NOT EXISTS session_slaves (
    session_id BIGINT NOT NULL,
    device_id  BIGINT NOT NULL,
    PRIMARY KEY (session_id, device_id),
    INDEX idx_session_slaves_device (device_id),
    FOREIGN KEY (session_id) REFERENCES sync_sessions(id),
    FOREIGN KEY (device_id)  REFERENCES devices(id)
);

CREATE TABLE IF NOT EXISTS replay_scripts (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    device_udid VARCHAR(64)  NOT NULL COMMENT '录制时使用的设备（提示信息，回放不强制匹配）',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_replay_scripts_udid (device_udid)
);

CREATE TABLE IF NOT EXISTS replay_steps (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    script_id    BIGINT       NOT NULL,
    step_order   INT          NOT NULL COMMENT '步骤顺序，从 0 开始',
    type         VARCHAR(16)  NOT NULL COMMENT 'TAP_TEXT | TAP_IMAGE | SWIPE | KEY_EVENT | LONG_PRESS | INPUT_EVENT | ASSERT',
    text_target  VARCHAR(256) COMMENT 'TAP_TEXT: OCR 目标文字',
    image_tpl    MEDIUMTEXT   COMMENT 'TAP_IMAGE: 模板截图 base64（SIFT 匹配用）',
    hint_x       DOUBLE       NOT NULL DEFAULT 0 COMMENT '点击 hint 归一化 x（0~1）',
    hint_y       DOUBLE       NOT NULL DEFAULT 0,
    x2           DOUBLE       NOT NULL DEFAULT 0 COMMENT 'SWIPE 终点 x',
    y2           DOUBLE       NOT NULL DEFAULT 0,
    duration_ms  INT          NOT NULL DEFAULT 300,
    key_code     INT          COMMENT 'KEY_EVENT keyCode',
    input_text   VARCHAR(512) COMMENT 'INPUT_EVENT text',
    assert_texts TEXT         COMMENT 'ASSERT: JSON 数组，如 ["支付成功","返回首页"]',
    INDEX idx_replay_steps_script (script_id),
    FOREIGN KEY (script_id) REFERENCES replay_scripts(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS replay_step_logs (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id       VARCHAR(36)  NOT NULL COMMENT 'UUID from replayAsync',
    step_idx     INT          NOT NULL COMMENT '0-based step index',
    action_type  VARCHAR(16)  NOT NULL COMMENT 'Click | Swipe | Wait | Key | Text',
    params       VARCHAR(512) COMMENT 'human-readable params, e.g. text:确认下单',
    status       VARCHAR(16)  NOT NULL DEFAULT 'ok' COMMENT 'ok | error',
    duration_ms  INT          NOT NULL DEFAULT 0,
    executed_at  DATETIME(3)  NOT NULL,
    INDEX idx_replay_step_logs_run (run_id)
);

-- Migration: add assert_texts column if not exists (for existing databases)
ALTER TABLE replay_steps
  ADD COLUMN IF NOT EXISTS assert_texts TEXT
  COMMENT 'ASSERT: JSON 数组，如 ["支付成功","返回首页"]';

-- 回放任务（一次启动 = 一个任务，可包含多轮）
CREATE TABLE IF NOT EXISTS replay_runs (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id        VARCHAR(36)  NOT NULL UNIQUE COMMENT 'UUID',
    script_id     BIGINT       NOT NULL,
    script_name   VARCHAR(128) NOT NULL,
    target_udid   VARCHAR(64)  NOT NULL,
    suite_run_id  VARCHAR(64)  NULL COMMENT '所属测试集批次(单脚本回放为 NULL)',
    repeat_count  INT          NOT NULL DEFAULT 1,
    status        VARCHAR(16)  NOT NULL DEFAULT 'running' COMMENT 'running|done|error|stopped',
    passed_rounds INT          NOT NULL DEFAULT 0,
    failed_rounds INT          NOT NULL DEFAULT 0,
    started_at    DATETIME(3)  NOT NULL,
    finished_at   DATETIME(3),
    INDEX idx_replay_runs_script (script_id)
);

-- 每一轮执行记录
CREATE TABLE IF NOT EXISTS replay_rounds (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id      VARCHAR(36)  NOT NULL,
    round_idx   INT          NOT NULL COMMENT '从 0 开始',
    status      VARCHAR(16)  NOT NULL DEFAULT 'running' COMMENT 'running|passed|failed',
    fail_reason VARCHAR(512) COMMENT '失败原因',
    started_at  DATETIME(3)  NOT NULL,
    finished_at DATETIME(3),
    INDEX idx_replay_rounds_run (run_id)
);

-- Migration: add round_idx and debug_log to step logs
ALTER TABLE replay_step_logs
  ADD COLUMN IF NOT EXISTS round_idx  INT  NOT NULL DEFAULT 0 COMMENT '所属轮次';
ALTER TABLE replay_step_logs
  ADD COLUMN IF NOT EXISTS debug_log  TEXT COMMENT 'OCR/断言调试信息';
ALTER TABLE replay_step_logs
  ADD COLUMN IF NOT EXISTS failure_img MEDIUMTEXT COMMENT 'base64 JPEG，重试用尽后最终失败现场截图';

-- Migration: replay_runs 关联测试集批次
ALTER TABLE replay_runs
  ADD COLUMN IF NOT EXISTS suite_run_id VARCHAR(64) NULL COMMENT '所属测试集批次(单脚本回放为 NULL)';

-- 测试集(一组有序脚本)
CREATE TABLE IF NOT EXISTS test_suites (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(128) NOT NULL,
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE IF NOT EXISTS test_suite_scripts (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    suite_id   BIGINT NOT NULL,
    script_id  BIGINT NOT NULL,
    seq_order  INT    NOT NULL COMMENT '集内执行顺序,从 0 开始',
    INDEX idx_test_suite_scripts_suite (suite_id)
);

-- 一次测试集回放批次
CREATE TABLE IF NOT EXISTS suite_runs (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    suite_run_id  VARCHAR(64)  NOT NULL UNIQUE COMMENT 'UUID',
    suite_id      BIGINT       NOT NULL,
    suite_name    VARCHAR(128) NOT NULL,
    status        VARCHAR(16)  NOT NULL DEFAULT 'running' COMMENT 'running|done|stopped',
    total_devices INT          NOT NULL DEFAULT 0,
    started_at    DATETIME(3)  NOT NULL,
    finished_at   DATETIME(3),
    INDEX idx_suite_runs_suite (suite_id)
);

-- 批次里某台设备这一路的聚合状态
CREATE TABLE IF NOT EXISTS suite_device_runs (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    suite_run_id   VARCHAR(64) NOT NULL,
    target_udid    VARCHAR(64) NOT NULL,
    status         VARCHAR(16) NOT NULL DEFAULT 'running' COMMENT 'running|passed|failed|stopped',
    passed_scripts INT         NOT NULL DEFAULT 0,
    failed_scripts INT         NOT NULL DEFAULT 0,
    fail_reason    VARCHAR(512),
    started_at     DATETIME(3) NOT NULL,
    finished_at    DATETIME(3),
    INDEX idx_suite_device_runs_run (suite_run_id)
);

-- 定时任务
CREATE TABLE IF NOT EXISTS scheduled_task (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    name          VARCHAR(128) NOT NULL,
    target_type   VARCHAR(16)  NOT NULL COMMENT 'suite|script',
    target_id     BIGINT       NOT NULL,
    cron          VARCHAR(64)  NOT NULL,
    target_udids  TEXT         NOT NULL COMMENT '逗号分隔 udid 列表',
    enabled       TINYINT(1)   NOT NULL DEFAULT 1,
    next_fire_at  DATETIME     NULL,
    last_fire_at  DATETIME     NULL,
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Migration: suite_runs 关联定时任务 + suite_id 允许为空(单脚本批次)
ALTER TABLE suite_runs
  ADD COLUMN IF NOT EXISTS scheduled_task_id BIGINT NULL COMMENT '来源定时任务 id';
ALTER TABLE suite_runs MODIFY COLUMN suite_id BIGINT NULL;

-- 设备健康检测:最后确认在线时间
ALTER TABLE devices
  ADD COLUMN IF NOT EXISTS last_seen DATETIME NULL COMMENT '最后确认在线时间';

-- 失败根因 AI 诊断结果列(均可空,仅失败步骤填充)
ALTER TABLE replay_step_logs
  ADD COLUMN IF NOT EXISTS diag_category    VARCHAR(32)  NULL COMMENT '根因分类枚举',
  ADD COLUMN IF NOT EXISTS diag_bucket      VARCHAR(16)  NULL COMMENT 'ENV|REAL|UNKNOWN',
  ADD COLUMN IF NOT EXISTS diag_confidence  DOUBLE       NULL COMMENT '置信度 0~1',
  ADD COLUMN IF NOT EXISTS diag_explanation TEXT         NULL COMMENT '判断依据',
  ADD COLUMN IF NOT EXISTS diag_suggestion  TEXT         NULL COMMENT '建议动作',
  ADD COLUMN IF NOT EXISTS diag_label       VARCHAR(32)  NULL COMMENT '人工标注真实根因(评估用)';
