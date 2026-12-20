-- Keep timestamps current for SQL imports and maintenance outside Hibernate.
CREATE FUNCTION maintain_bot_updated_at() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.updated_at IS NOT DISTINCT FROM OLD.updated_at THEN
        NEW.updated_at := clock_timestamp();
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER bot_owners_updated_at BEFORE UPDATE ON bot_owners
    FOR EACH ROW EXECUTE FUNCTION maintain_bot_updated_at();
CREATE TRIGGER bots_updated_at BEFORE UPDATE ON bots
    FOR EACH ROW EXECUTE FUNCTION maintain_bot_updated_at();
CREATE TRIGGER bot_users_updated_at BEFORE UPDATE ON bot_users
    FOR EACH ROW EXECUTE FUNCTION maintain_bot_updated_at();
CREATE TRIGGER bot_features_updated_at BEFORE UPDATE ON bot_features
    FOR EACH ROW EXECUTE FUNCTION maintain_bot_updated_at();
CREATE TRIGGER bot_settings_updated_at BEFORE UPDATE ON bot_settings
    FOR EACH ROW EXECUTE FUNCTION maintain_bot_updated_at();
