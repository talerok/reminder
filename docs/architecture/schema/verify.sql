-- Run only from this directory using sqlite3 -bail :memory: < verify.sql
.bail on
.open :memory:
.read device.sql
CREATE TEMP TABLE assertion(ok INTEGER NOT NULL CHECK(ok = 1));
INSERT INTO assertion SELECT foreign_keys FROM pragma_foreign_keys;
INSERT INTO series VALUES
    ('A',1,'v1','2026-03-27T09:00','DAILY','RETRYING',1,2,'2026-03-27T09:00','2026-03-27T09:00',1,300,0,0,NULL,0),
    ('B',1,'v2','2026-03-27T09:05','ONCE','CALENDAR',1,1,'2026-03-27T09:05','2026-03-27T09:05',0,300,NULL,NULL,NULL,0),
    ('C',1,'v3','2026-03-27T10:00','ONCE','CALENDAR',1,1,'2026-03-27T10:00','2026-03-27T10:00',0,400,NULL,NULL,NULL,1);
INSERT INTO assertion SELECT count(*) = 1 FROM
    (SELECT DISTINCT next_ms FROM series WHERE quarantined=0 AND next_ms IS NOT NULL ORDER BY next_ms LIMIT 8);
INSERT INTO assertion SELECT count(*) = 2 FROM series WHERE quarantined=0 AND next_ms <= 300;
INSERT INTO attempts VALUES ('A',1,1,0,0);
INSERT OR IGNORE INTO attempts VALUES ('A',1,1,0,5);
INSERT INTO assertion SELECT changes() = 0;
UPDATE OR IGNORE series SET last_attempt=0 WHERE id='A';
INSERT INTO assertion SELECT changes() = 0;
UPDATE OR IGNORE series SET state='FINISHED' WHERE id='B';
INSERT INTO assertion SELECT changes() = 0;
INSERT INTO session VALUES (1,'play',7);
INSERT INTO session_members VALUES (1,'A',1,1,60);
DELETE FROM session WHERE singleton=1;
INSERT INTO assertion SELECT count(*)=0 FROM session_members;
INSERT INTO outbox VALUES ('SPEAKER','device',8,1,X'01',0,0);
DELETE FROM outbox WHERE resource_kind='SPEAKER' AND resource_id='device' AND generation=7;
INSERT INTO assertion SELECT count(*)=1 FROM outbox WHERE generation=8;
BEGIN;
UPDATE series SET state='DEFERRED', revision=3, next_ms=900, intended_ms=NULL, decided_ms=NULL WHERE id='A';
INSERT INTO receipts (request_id,series_id,operation,outcome,version_at_commit)
VALUES ('q1','A','DEFER','RESCHEDULED',1);
DELETE FROM outbox;
ROLLBACK;
INSERT INTO assertion SELECT count(*)=1 FROM series WHERE id='A' AND revision=2 AND state='RETRYING';
INSERT INTO assertion SELECT count(*)=0 FROM receipts;
INSERT INTO assertion SELECT count(*)=1 FROM outbox;
INSERT INTO assertion SELECT count(*)=0 FROM pragma_foreign_key_check;
INSERT INTO assertion SELECT count(*)=0 FROM pragma_table_info('series') WHERE name='title';
INSERT INTO registrations VALUES ('r',1,300,'EXACT','CANCELLING',NULL);
INSERT INTO registrations VALUES ('r',2,350,'EXACT','REQUESTED',NULL);
DELETE FROM registrations WHERE id='r' AND generation=1 AND phase='CANCELLING';
INSERT INTO assertion SELECT count(*)=1 FROM registrations WHERE id='r' AND generation=2;
INSERT INTO receipts (request_id,series_id,operation,outcome,version_at_commit)
VALUES ('q1','A','DEFER','RESCHEDULED',1);
INSERT OR IGNORE INTO receipts (request_id,series_id,operation,outcome,version_at_commit)
VALUES ('q1','A','DELETE','DELETED',1);
INSERT INTO assertion SELECT changes()=0;
INSERT INTO assertion SELECT count(*)=1 FROM receipts WHERE request_id='q1' AND operation='DEFER';
EXPLAIN QUERY PLAN SELECT DISTINCT next_ms FROM series
  WHERE quarantined=0 AND next_ms IS NOT NULL ORDER BY next_ms LIMIT 8;
SELECT 'DE checks',count(*) FROM assertion;

.open :memory:
.read private.sql
CREATE TEMP TABLE assertion(ok INTEGER NOT NULL CHECK(ok = 1));
INSERT INTO assertion SELECT foreign_keys FROM pragma_foreign_keys;
INSERT INTO content_versions VALUES ('v1','A','q1','Example');
INSERT OR IGNORE INTO content_versions VALUES ('v2','B','q1','Conflicting request');
INSERT INTO assertion SELECT changes()=0;
INSERT INTO content_versions VALUES ('v2','B','q2','Another title');
INSERT INTO assertion SELECT count(*)=2 FROM content_versions;
INSERT INTO history VALUES ('A',1,'v1','2026-03-27T09:00','2026-03-27T09:00',100,'COMPLETED');
INSERT OR IGNORE INTO history VALUES ('A',1,'v1','2026-03-27T09:00','2026-03-27T09:00',100,'COMPLETED');
INSERT INTO assertion SELECT changes()=0;
BEGIN;
DELETE FROM history WHERE series_id='A';
DELETE FROM content_versions WHERE series_id='A';
COMMIT;
INSERT INTO assertion SELECT count(*)=0 FROM history;
INSERT INTO assertion SELECT count(*)=0 FROM content_versions WHERE series_id='A';
INSERT INTO assertion SELECT count(*)=1 FROM content_versions WHERE series_id='B';
INSERT INTO assertion SELECT count(*)=0 FROM pragma_foreign_key_check;
SELECT 'CE checks',count(*) FROM assertion;
