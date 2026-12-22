# Phase 10.1 — Feature Architecture Readiness

## Scope

This audit reviews the existing multi-bot feature model and its surrounding dispatch, persistence, management, and test code. It does not change production code or database migrations. Group Search and other new business features are out of scope. The referenced `docs/multi-bot-migration-plan.md` was not present in this checkout.

## Existing feature architecture

`BotFeature` is the runtime contract. Each Spring-managed implementation supplies metadata (stable code, display name, description, commands, menu actions, and default enablement) and an `execute` method receiving the bot context, message or callback, continuation flag, and menu context. The current implementations are `MenuHandler` (`welcome`), `CommandHandler` (`help`), and database-profile `ChatHandler` (`chats`). Chat is the only current business feature; welcome and help are navigation/support features.

`FeatureRegistry` receives Spring's `List<BotFeature>`, orders and validates implementations, builds command/menu action lookup, reads per-bot enablement from `bot_features`, and checks enablement again at execution. `BotFeatureService` synchronizes metadata with the `features` table, sets defaults, enables/disables features, copies feature assignments, and refreshes Telegram commands after committed changes. `BotEditService` and the Master Bot interface expose enablement, keyboard visibility, copy configuration, and reset-to-default operations.

`TelegramUpdateDispatcher` resolves a bot and delegates updates to `TelegramMessageHandler`. The handler routes recognized commands and menu actions through the registry. Callback routing treats a callback equal to a feature code as that feature, with a special `chats:` namespace. Unmatched private text and media fall back to `chats` when it is installed. `TelegramKeyboardService` builds the reply keyboard from enabled feature menu actions and bot/user settings.

`FeatureConversations` stores one pending reply code per `(botId, chatId, userId)` in a bounded, synchronized in-memory map. It supports a feature asking for a subsequent text reply, but is not durable and does not model multiple workflow steps. Chat's durable conversation state is separate: `ConversationService` and the bot-scoped conversation tables own active chat, selected feature, and clear/delete confirmation state.

Persistence has a unique feature code and a `(bot_id, feature_id)` key. `bot_features` stores enablement and `show_keyboard`; there is no general feature configuration JSON. `bot_users` and chat tables scope records by bot. Chat conversations and message ownership are protected with composite bot/user foreign keys. Existing database tests cover feature catalog synchronization, runtime enable/disable, callback rejection, configuration copy, and bot ownership.

## Requirement verification

| # | Requirement | Status | Evidence and limitation |
|---|---|---|---|
| 1 | A managed bot can operate without the chat feature | PARTIALLY_IMPLEMENTED | Chat can be disabled independently and commands/actions from other enabled features still route. However, generic unmatched text/media has no route without `chats`, and `FeatureRegistry.execute` calls `ConversationService.selectFeature` for non-chat managed features when that service is available. No independent business feature currently demonstrates a chat-free bot. |
| 2 | Features define their commands, callbacks, and menu options | PARTIALLY_IMPLEMENTED | Metadata declares commands and reply-menu actions. There is no callback declaration or callback routing contract; callbacks are raw feature code except the hard-coded `chats:` case. |
| 3 | Features maintain independent multi-step workflows | PARTIALLY_IMPLEMENTED | `FeatureConversations` can route a pending text reply to a feature, keyed by bot, chat, and user. It holds only one ephemeral pending feature code and does not provide durable or multi-step state. Features can implement their own state storage, but there is no established reusable per-feature state facility. |
| 4 | Feature execution is independent of chat conversation management | PARTIALLY_IMPLEMENTED | The feature interface does not require chat services, but the registry optionally injects `ConversationService` and invokes it for non-chat execution. Chat persistence and fallback routing are also special cases in the central handler. |
| 5 | The central dispatcher supports new features without modification | PARTIALLY_IMPLEMENTED | Standard declared commands, menu actions, and callbacks named exactly by feature code dispatch generically. Callback namespace recognition and text/media fallback include chat-specific logic; a feature needing another callback namespace or generic input route would require central changes. |
| 6 | New Spring-managed feature implementations are discovered automatically | IMPLEMENTED | Spring injects `List<BotFeature>` into `FeatureRegistry`; duplicate codes/actions are rejected at initialization. |
| 7 | Features can be enabled or disabled at runtime | IMPLEMENTED | `BotFeatureService` persists per-bot assignment changes and refreshes command registration after transaction commit. |
| 8 | Disabled features cannot execute through old commands or callbacks | IMPLEMENTED | Registry execution checks current bot enablement. Callback and command execution fail closed; tests cover disabled callback rejection. |
| 9 | Different bots can use different feature combinations | IMPLEMENTED | `bot_features` stores each bot/feature assignment and the registry reads enabled rows per bot. Registration defaults and same-owner copying are supported. |
| 10 | Feature data and user state are isolated by bot | PARTIALLY_IMPLEMENTED | Existing bot users and chat state are bot-scoped, and `FeatureConversations` includes bot ID in its key. There is no general feature-owned persistence convention or database helper; each future feature must preserve bot scope in its own tables and queries. |
| 11 | Existing bots can modify feature configuration | PARTIALLY_IMPLEMENTED | Management supports enable/disable, keyboard visibility, copying assignments/configuration from an owned bot, and resetting defaults. Current feature-specific configuration is limited to `show_keyboard`; arbitrary feature settings are not represented. |
| 12 | Feature dependencies are handled where required | NOT_IMPLEMENTED | Feature metadata has no dependency declaration and the registry/service do not validate or resolve dependency enablement. |
| 13 | Bot templates or predefined feature configurations are supported | PARTIALLY_IMPLEMENTED | Bots can receive metadata-defined defaults or copy all/selected feature settings from another owned bot. There are no named reusable templates or template persistence. |

## Chat-specific dependencies

- `TelegramMessageHandler` owns the fallback from otherwise unhandled user text and media to feature code `chats`.
- Callback dispatch recognizes the `chats:` prefix explicitly; other feature callback payload conventions are not declared centrally.
- `FeatureRegistry.execute` selects a feature on the active chat conversation for non-chat features, coupling execution to `ConversationService` even though the selected-feature field is not a workflow state store.
- `ConversationService` owns durable active-conversation, selected-feature, and chat clear/delete state. A separate business feature should not need to create or select a chat conversation to execute.
- The generic pending-reply map is suitable only for a simple in-process prompt. It is lost on restart and cannot represent a durable sequence or arbitrary workflow payload.
- The default assignment currently enables `chats`, `help`, and `welcome`; this default must not be mistaken for a hard runtime dependency.

## Required code changes

No code changes are required for feature discovery, per-bot enablement, command synchronization, or enabled-state authorization. Before adding independent business features, address the following small extension gaps:

1. Remove the non-chat `ConversationService.selectFeature` side effect from registry execution, or make chat selection explicitly part of the chat feature's own behavior.
2. Define a small callback/action convention in feature metadata (or document feature-code callbacks as the supported convention) so feature callbacks do not require dispatcher special cases. Keep parsing and workflow behavior inside the feature.
3. Keep unrecognized text/media policy explicit. A feature can receive its declared command/action or its own continuation; do not route all text to a feature unless that is an intentional bot-level behavior.
4. Let a feature own its workflow state and persistence. Use `FeatureConversations` only for transient one-reply prompts; do not turn it into a generic workflow engine.
5. Add dependency metadata/validation only when an actual feature has a required dependency. Dependency handling should reject an invalid enablement set or enable prerequisites predictably.
6. Add named templates only if product flows require reusable configurations beyond existing defaults and same-owner configuration copy.

These changes should be followed by a minimal independent feature proving command/callback routing and a multi-step flow without chat services. No Group Search implementation is part of this audit.

## Required database changes

There is no database change required to close the general dispatch and discovery gaps. Existing schemas already isolate bot users and chat data, while feature assignments are bot-specific. If a future feature needs durable state, add feature-owned tables with `bot_id` in every row and enforce bot-scoped ownership with foreign keys and unique/index constraints. If general feature configuration becomes necessary, add a new Flyway migration for a JSONB configuration column or a feature-specific settings table; do not change applied migrations. Named templates would need a separate schema only if they become a real product requirement.

## Existing reusable components

- `BotFeature` for execution, metadata, bot context, and continuation input.
- `FeatureRegistry` for automatic discovery, duplicate validation, metadata lookup, per-bot availability, and execution authorization.
- `BotFeatureService` for feature catalog synchronization, enable/disable, defaults, copying, and post-commit command refresh.
- `BotEditService` and `MasterBotHandler` for owner-authorized changes to existing bot assignments.
- `TelegramKeyboardService` for menus generated from enabled menu actions and bot settings.
- `FeatureConversations` for short-lived, bot/user-scoped single-reply prompts.
- `ConversationService` and composite-key persistence for the current chat feature only.
- Existing tests in `BotRuntimeTest`, `BotPersistenceTest`, `BotRegistrationTest`, and `MasterBotTest` for registry, routing, persistence, and management regression coverage.

## Recommended implementation sequence

1. Add a minimal test feature with a command, menu action, callback action, and independent prompt continuation; prove a bot with `chats` disabled can run it.
2. Remove feature selection's dependency on active chat state and define the callback convention while preserving existing `chats:` callbacks.
3. Add a feature-owned persistence example only when a real feature requires durable state; enforce bot ID in repositories and database constraints.
4. Add dependency validation when an actual feature declares dependencies.
5. Add named templates only after a concrete product requirement; retain existing defaults and authorized bot-to-bot copy behavior.
6. Run the existing regression suite plus focused tests for each extension point before implementing any new business feature.

## Verification

Ran `JAVA_HOME=/usr/local/sdkman/candidates/java/21.0.13.0+2-ms mvn -o -B test`: **50 tests passed, 0 failures, 0 errors, 0 skipped** (`BUILD SUCCESS`). The first sandboxed attempt could not open Maven's local cache lock; rerunning with access to the cache completed successfully.
