CREATE TABLE IF NOT EXISTS devices (
    public_key TEXT PRIMARY KEY,
    enc_public_key TEXT NOT NULL,
    name TEXT NOT NULL,
    registered_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
