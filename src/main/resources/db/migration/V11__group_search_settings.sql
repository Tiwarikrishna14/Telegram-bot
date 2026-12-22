CREATE TABLE group_search_settings (
    bot_id bigint PRIMARY KEY REFERENCES bots ON DELETE CASCADE,
    default_scope varchar(16) NOT NULL CHECK (default_scope IN ('ALL', 'GROUPS', 'CHANNELS')),
    page_size integer NOT NULL CHECK (page_size IN (3, 5, 10)),
    hide_flagged boolean NOT NULL
);
