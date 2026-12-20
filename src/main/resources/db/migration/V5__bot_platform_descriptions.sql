ALTER TABLE bots ADD COLUMN description text;
ALTER TABLE bots ADD COLUMN short_description text;
ALTER TABLE bots ADD COLUMN commands jsonb CHECK (jsonb_typeof(commands) = 'array');
