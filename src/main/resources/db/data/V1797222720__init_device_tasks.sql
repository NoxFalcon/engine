CREATE TABLE IF NOT EXISTS device_tasks (
    task_id TEXT PRIMARY KEY,
    device_public_key TEXT NOT NULL,
    action TEXT NOT NULL,
    script TEXT NOT NULL,
    timeout_seconds INTEGER NOT NULL,
    status TEXT NOT NULL,
    exit_code INTEGER,
    stdout TEXT,
    stderr TEXT,
    error TEXT,
    created_at INTEGER NOT NULL,
    finished_at INTEGER,
    FOREIGN KEY (device_public_key) REFERENCES devices(public_key) ON DELETE CASCADE
);
