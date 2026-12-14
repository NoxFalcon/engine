CREATE TABLE IF NOT EXISTS device_heartbeats (
    public_key TEXT PRIMARY KEY,
    os TEXT NOT NULL,
    arch TEXT NOT NULL,
    agent_version TEXT NOT NULL,
    last_seen_at INTEGER NOT NULL,
    FOREIGN KEY (public_key) REFERENCES devices(public_key) ON DELETE CASCADE
);
