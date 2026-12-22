ALTER TABLE bot_features ADD COLUMN configuration jsonb NOT NULL DEFAULT '{}'
    CHECK (jsonb_typeof(configuration) = 'object');

-- Keep existing enablement and keyboard preferences, including disabled assignments.
INSERT INTO bot_features (bot_id, feature_id, enabled, configuration)
SELECT s.bot_id, (SELECT id FROM features WHERE feature_code = 'group_search'), false,
       jsonb_build_object('defaultScope', s.default_scope,
                          'pageSize', s.page_size,
                          'hideFlagged', s.hide_flagged)
FROM group_search_settings s
ON CONFLICT (bot_id, feature_id) DO UPDATE SET configuration = excluded.configuration;

DROP TABLE group_search_settings;
