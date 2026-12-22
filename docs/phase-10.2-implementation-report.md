# Phase 10.2 — Implementation Report

## Architectural gaps resolved

- Removed `ConversationService` from `FeatureRegistry` and removed chat selection side effects from feature execution.
- Added metadata for feature-owned callback actions and an explicitly configured unmatched-input fallback.
- Routed callbacks by feature code and declared action, while retaining feature-code-only callbacks and the existing `chats:` namespace.
- Ordered message routing as commands/menu actions, pending continuations, enabled fallback, then unsupported-input response.
- Used `FeatureConversations` for transient feature replies, scoped by bot, chat, and user. Explicit navigation clears pending replies.
- Added a feature cancellation hook so `/cancel` and `/back` can clear a feature's own pending state without selecting or creating a chat.

## Modified classes

- `BotFeature`: callback/fallback metadata and optional cancellation hook.
- `FeatureRegistry`: callback resolution, enabled fallback lookup, feature execution without chat dependencies, and feature cancellation dispatch.
- `TelegramMessageHandler`: generic callback, command, menu, continuation, fallback, and cancellation routing.
- `ChatHandler`: declares its callback actions/fallback policy and owns chat-specific cancellation behavior.
- `FeatureConversations`: supports explicitly clearing a bot/chat/user pending reply.
- `ConversationService`: clears an existing chat confirmation on navigation without creating a conversation or selecting a feature.

## Final routing behavior

1. Explicit commands and recognized menu actions are resolved through the registry.
2. Pending text or media replies go to the feature that requested them, only if it remains enabled.
3. Otherwise, only the enabled feature explicitly marked as the unmatched-input fallback receives text or media. `chats` retains this policy when enabled.
4. Unsupported input receives the existing user-facing response. Disabled chats are not invoked for unmatched input.
5. `/back` and `/cancel` clear transient pending replies and let enabled features clear their own pending state.

## Callback convention

Features declare callback actions in metadata and use `featureCode:action:payload` (for example `flow:next:page_2`). The registry validates the feature and declared action, applies Telegram's 64-byte limit, and passes the original callback to the feature to parse. A callback containing only a feature code remains supported. Existing `chats:` callbacks continue to route to `ChatHandler`.

## Feature continuation behavior

`FeatureConversations` remains an in-memory, bounded single-reply map keyed by bot ID, chat ID, and user ID. Features can request subsequent replies to implement transient multi-step flows; each continuation is re-authorized against current feature enablement. Durable multi-step state remains feature-owned.

The test-only `WorkflowFeature` demonstrates a command, menu action, callback parsing, independent execution, and a two-step reply flow. It is not part of the production feature catalog.

## Database changes

None. Existing Flyway migrations and bot-scoped persistence constraints were inspected; general feature routing needs no schema changes.

## Regression and new test results

- Spotless formatting ran as part of `mvn -o -B spotless:apply test`.
- Latest completed full run: **58 tests, 57 passed, 1 failed**. The remaining failure is `MasterBotTest.sameTelegramUserHasIsolatedStateHistoryPreferencesAndUpdateIds`, which expects `/cancel` to clear a pending chat confirmation.
- The independent routing test class passed all 8 tests in that run. A subsequent adjustment to its legacy callback test was not rerun because permission to execute the follow-up Maven command was denied.

## Remaining limitations

- Full-suite success is not verified. The chat-cancellation regression must be resolved and the full suite rerun.
- Pending replies are intentionally in-memory and are lost on restart. Features needing durable workflows must own their persistence.
- Named templates, dependency management, and future business features remain out of scope.
