CREATE TABLE IF NOT EXISTS pipeline_runs (
    run_id TEXT PRIMARY KEY,
    pipeline_id TEXT NOT NULL,
    status TEXT NOT NULL,
    device_public_key TEXT,
    workspace_path TEXT,
    error_message TEXT,
    duration_ms INTEGER,
    queued_at INTEGER NOT NULL,
    started_at INTEGER,
    finished_at INTEGER
);

CREATE INDEX IF NOT EXISTS idx_pipeline_runs_pipeline_queued ON pipeline_runs (pipeline_id, queued_at DESC);

CREATE TABLE IF NOT EXISTS pipeline_task_runs (
    id TEXT PRIMARY KEY,
    run_id TEXT NOT NULL,
    task_name TEXT NOT NULL,
    step_index INTEGER NOT NULL,
    script TEXT NOT NULL,
    device_task_id TEXT,
    status TEXT NOT NULL,
    exit_code INTEGER,
    stdout TEXT,
    stderr TEXT,
    error_message TEXT,
    started_at INTEGER NOT NULL,
    finished_at INTEGER,
    FOREIGN KEY (run_id) REFERENCES pipeline_runs(run_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_pipeline_task_runs_run ON pipeline_task_runs (run_id, step_index ASC);
