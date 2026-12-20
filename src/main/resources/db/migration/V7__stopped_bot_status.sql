ALTER TABLE bots DROP CONSTRAINT bots_status_check;
ALTER TABLE bots ADD CONSTRAINT bots_status_check
    CHECK (status IN ('PENDING', 'ACTIVE', 'FAILED', 'DISABLED', 'STOPPED'));
