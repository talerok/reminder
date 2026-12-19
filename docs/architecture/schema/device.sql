-- Reference DDL for a NEW device-protected database. Not a migration script.
PRAGMA foreign_keys = ON;
BEGIN;
CREATE TABLE control (
    singleton INTEGER NOT NULL PRIMARY KEY CHECK (singleton = 1),
    revision INTEGER NOT NULL CHECK (revision >= 0),
    generation INTEGER NOT NULL CHECK (generation >= 0),
    import_state TEXT NOT NULL CHECK (import_state IN ('PENDING','COPYING','VERIFIED','ACTIVE')),
    import_cursor TEXT
);
INSERT INTO control VALUES (1, 0, 0, 'PENDING', NULL);

-- One aggregate per row. next_ms is due, retry, or resume according to state.
CREATE TABLE series (
    id TEXT NOT NULL PRIMARY KEY,
    definition_version INTEGER NOT NULL CHECK (definition_version > 0),
    content_key TEXT NOT NULL,
    first_local TEXT NOT NULL,
    recurrence TEXT NOT NULL CHECK (recurrence IN ('ONCE','DAILY','WEEKDAYS','WEEKLY')),
    state TEXT NOT NULL CHECK (state IN ('CALENDAR','DEFERRED','RETRYING','REVIEW','FINISHED','DELETED')),
    ordinal INTEGER,
    revision INTEGER,
    anchor_local TEXT,
    covered_local TEXT,
    last_attempt INTEGER,
    next_ms INTEGER,
    intended_ms INTEGER,
    decided_ms INTEGER,
    missed_ms INTEGER,
    quarantined INTEGER NOT NULL DEFAULT 0 CHECK (quarantined IN (0,1)),
    CHECK (state <> 'FINISHED' OR recurrence = 'ONCE'),
    CHECK (
        (state IN ('FINISHED','DELETED') AND ordinal IS NULL AND revision IS NULL
          AND anchor_local IS NULL AND covered_local IS NULL AND last_attempt IS NULL)
        OR
        (state NOT IN ('FINISHED','DELETED') AND ordinal IS NOT NULL AND ordinal > 0
          AND revision IS NOT NULL AND revision > 0 AND last_attempt IS NOT NULL AND last_attempt >= 0
          AND anchor_local IS NOT NULL AND covered_local IS NOT NULL AND covered_local >= anchor_local)
    ),
    CHECK (
        (state IN ('CALENDAR','DEFERRED') AND next_ms IS NOT NULL)
        OR (state = 'RETRYING' AND next_ms IS NOT NULL AND intended_ms IS NOT NULL AND last_attempt > 0)
        OR (state = 'REVIEW' AND missed_ms IS NOT NULL
            AND ((recurrence = 'ONCE' AND next_ms IS NULL) OR (recurrence <> 'ONCE' AND next_ms IS NOT NULL)))
        OR (state IN ('FINISHED','DELETED') AND next_ms IS NULL)
    ),
    CHECK (state = 'RETRYING' OR (intended_ms IS NULL AND decided_ms IS NULL)),
    CHECK (state = 'REVIEW' OR missed_ms IS NULL)
);
CREATE INDEX series_due ON series(quarantined, next_ms, id);
CREATE INDEX series_status ON series(quarantined, state, intended_ms, id);
CREATE INDEX series_content ON series(content_key);

CREATE TABLE attempts (
    series_id TEXT NOT NULL REFERENCES series(id),
    ordinal INTEGER NOT NULL CHECK (ordinal > 0),
    number INTEGER NOT NULL CHECK (number > 0),
    intended_ms INTEGER NOT NULL,
    decided_ms INTEGER,
    PRIMARY KEY (series_id, ordinal, number)
);
CREATE TABLE closed_slots (
    series_id TEXT NOT NULL REFERENCES series(id),
    ordinal INTEGER NOT NULL CHECK (ordinal > 0),
    content_key TEXT NOT NULL,
    anchor_local TEXT NOT NULL,
    covered_local TEXT NOT NULL,
    ended_ms INTEGER NOT NULL,
    reason TEXT NOT NULL CHECK (reason IN ('COMPLETED','REPLACED','DELETED')),
    PRIMARY KEY (series_id, ordinal)
);
CREATE INDEX closed_content ON closed_slots(content_key);
CREATE TABLE receipts (
    request_id TEXT NOT NULL PRIMARY KEY,
    series_id TEXT NOT NULL REFERENCES series(id),
    operation TEXT NOT NULL CHECK (operation IN ('CREATE','EDIT','DELETE','COMPLETE','DEFER')),
    expected_version INTEGER,
    expected_ordinal INTEGER,
    expected_revision INTEGER,
    replacement_content_key TEXT,
    replacement_first_local TEXT,
    replacement_rule TEXT,
    outcome TEXT NOT NULL CHECK (outcome IN ('SAVED','RESCHEDULED','COMPLETED','DELETED','UNCHANGED')),
    version_at_commit INTEGER NOT NULL CHECK (version_at_commit > 0),
    ordinal_at_commit INTEGER,
    revision_at_commit INTEGER,
    CHECK ((expected_ordinal IS NULL) = (expected_revision IS NULL)),
    CHECK ((ordinal_at_commit IS NULL) = (revision_at_commit IS NULL)),
    CHECK ((replacement_first_local IS NULL) = (replacement_rule IS NULL))
);
CREATE INDEX receipts_series ON receipts(series_id);

CREATE TABLE registrations (
    id TEXT NOT NULL,
    generation INTEGER NOT NULL CHECK (generation > 0),
    at_ms INTEGER NOT NULL,
    mode TEXT NOT NULL CHECK (mode IN ('EXACT','APPROXIMATE','RECOVERY')),
    phase TEXT NOT NULL CHECK (phase IN ('REQUESTED','APPLIED','FAILED','CANCELLING')),
    refusal_code TEXT,
    PRIMARY KEY (id, generation)
);
CREATE INDEX registration_time ON registrations(at_ms, mode, phase);

CREATE TABLE outbox (
    resource_kind TEXT NOT NULL CHECK (resource_kind IN ('ALARM','NOTIFICATION','SPEAKER','WIDGET','HISTORY','ERASURE')),
    resource_id TEXT NOT NULL,
    generation INTEGER NOT NULL CHECK (generation > 0),
    codec_version INTEGER NOT NULL CHECK (codec_version > 0),
    payload BLOB NOT NULL,
    failures INTEGER NOT NULL CHECK (failures >= 0),
    available_ms INTEGER NOT NULL,
    PRIMARY KEY (resource_kind, resource_id)
);
CREATE INDEX outbox_ready ON outbox(available_ms, generation);

CREATE TABLE session (
    singleton INTEGER NOT NULL PRIMARY KEY CHECK (singleton = 1),
    session_id TEXT NOT NULL,
    generation INTEGER NOT NULL CHECK (generation > 0)
);
CREATE TABLE session_members (
    owner INTEGER NOT NULL DEFAULT 1 REFERENCES session(singleton) ON DELETE CASCADE,
    series_id TEXT NOT NULL,
    ordinal INTEGER NOT NULL,
    number INTEGER NOT NULL,
    expires_ms INTEGER NOT NULL,
    PRIMARY KEY (series_id, ordinal, number),
    FOREIGN KEY (series_id, ordinal, number) REFERENCES attempts(series_id, ordinal, number)
);
CREATE INDEX session_owner ON session_members(owner);
CREATE TABLE observations (
    seq INTEGER PRIMARY KEY,
    at_ms INTEGER NOT NULL,
    event_code TEXT NOT NULL,
    session_id TEXT, session_generation INTEGER,
    series_id TEXT, ordinal INTEGER, attempt_no INTEGER,
    wake_id TEXT, wake_generation INTEGER,
    is_test INTEGER NOT NULL DEFAULT 0 CHECK (is_test IN (0,1)),
    CHECK ((session_id IS NULL) = (session_generation IS NULL)),
    CHECK ((series_id IS NULL) = (ordinal IS NULL) AND (ordinal IS NULL) = (attempt_no IS NULL)),
    CHECK ((wake_id IS NULL) = (wake_generation IS NULL))
);
CREATE INDEX observation_test ON observations(is_test, seq);
COMMIT;
