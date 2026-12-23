# Phase 11.7 — Bot-specific feature configuration

## Owner workflow

In **Modify Bot**, choose an active managed bot. Open **Manage Features → Group Search** to change a default or use **Reset search defaults**. The HTTPS editor also shows the current values under **Current saved configuration**. Its **Group Search** section offers two actions.

- **Change or reset search defaults** changes one option or restores all public chats, five results per page and hidden scam or fake chats.
- **Copy search defaults only** requires confirmation and an active source bot owned by the same account. Both bots must have Group Search enabled. The target keeps its own assignments, keyboard visibility and favourites.

Changes apply to the next search or newly opened favourites list. Open pages keep their original filters and page size so a button still identifies the item the user saw. Settings changes require no restart or Telegram command refresh.

## Storage and validation

[V12](../src/main/resources/db/migration/V12__bot_feature_configuration.sql) adds an object-only JSONB column to the existing bot and feature pair. It moves the V11 Group Search values onto their assignments before removing the old table. Existing enablement and keyboard preferences are preserved, including those of disabled assignments. A settings row missing its assignment is attached to a disabled row. Deploy the new application with V12 because the previous application reads the retired table.

Only `bot_features.enabled` controls assignment enablement. An empty configuration uses the feature’s defaults. Disabling a feature retains its configuration. Resetting only the configuration writes an empty object. The existing platform-wide defaults operation still resets assignments and keyboard preferences as well.

[BotFeatureService](../src/main/java/com/smartai/telegrambot/service/BotFeatureService.java) checks active ownership and resolves configuration support through the feature registry. Assignment copies, selected copies and registration from an owned source include supported settings. Configuration-only operations leave command registration unchanged.

[GroupSearchSettings](../src/main/java/com/smartai/telegrambot/feature/groupsearch/GroupSearchSettings.java) owns the defaults and validation for Group Search, the current configurable feature. Its immutable record contains only a scope, a page size of 3, 5 or 10, and a flag for hiding scam or fake chats. The editor accepts a fixed choice per update. The persistence boundary merges missing fields with defaults and converts the result to the feature’s record. No raw JSON editor is exposed. Credentials remain in the existing encrypted or external configuration paths.

## Verification

Tests exercise the V11 upgrade, an unchanged disabled assignment, initial values, invalid choices, unsupported features, foreign owners, confirmed settings-only copies, isolation, reset, runtime refresh on cached results and favourite retention. The editor script also passed a Node syntax check and a simulated control and request-payload check.

Java 21 Maven `spotless:apply verify` passed with 122 tests, zero failures, zero errors and zero skips. Spotless checked 82 Java files. The packaged JAR contains V12, the typed configuration and the updated editor. Verification used embedded PostgreSQL, mocked Telegram calls and the local native smoke test. No live Telegram session, browser test or deployment was performed.
