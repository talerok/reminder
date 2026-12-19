-- Reference DDL for a NEW credential-protected database.
PRAGMA foreign_keys = ON;
BEGIN;
CREATE TABLE content_versions (
    content_key TEXT NOT NULL PRIMARY KEY,
    series_id TEXT NOT NULL,
    request_id TEXT NOT NULL UNIQUE,
    title TEXT NOT NULL CHECK (length(trim(title)) > 0),
    UNIQUE (series_id, content_key)
);
CREATE TABLE history (
    series_id TEXT NOT NULL,
    ordinal INTEGER NOT NULL CHECK (ordinal > 0),
    content_key TEXT NOT NULL,
    anchor_local TEXT NOT NULL,
    covered_local TEXT NOT NULL,
    ended_ms INTEGER NOT NULL,
    reason TEXT NOT NULL CHECK (reason IN ('COMPLETED','REPLACED','DELETED')),
    PRIMARY KEY (series_id, ordinal),
    FOREIGN KEY (series_id, content_key) REFERENCES content_versions(series_id, content_key)
);
CREATE INDEX history_version ON history(series_id, content_key);
CREATE INDEX history_date ON history(ended_ms DESC, series_id, ordinal);
COMMIT;
