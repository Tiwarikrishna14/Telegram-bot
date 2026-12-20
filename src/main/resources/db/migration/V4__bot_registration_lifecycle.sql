ALTER TABLE bots DROP CONSTRAINT bots_status_check;
ALTER TABLE bots ADD CONSTRAINT bots_status_check
    CHECK (status IN ('PENDING', 'ACTIVE', 'FAILED', 'DISABLED'));
ALTER TABLE bots ADD COLUMN revision bigint NOT NULL DEFAULT 0;
