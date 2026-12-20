-- Preserve legacy rows that need operator repair while enforcing all new writes.
ALTER TABLE bots ADD CONSTRAINT active_webhook_requires_secret
    CHECK (status <> 'ACTIVE' OR update_mode <> 'WEBHOOK' OR webhook_secret IS NOT NULL)
    NOT VALID;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM bots
        WHERE status = 'ACTIVE' AND update_mode = 'WEBHOOK' AND webhook_secret IS NULL
    ) THEN
        ALTER TABLE bots VALIDATE CONSTRAINT active_webhook_requires_secret;
    ELSE
        RAISE WARNING 'Repair missing webhook secrets before validating active_webhook_requires_secret';
    END IF;
END;
$$;
