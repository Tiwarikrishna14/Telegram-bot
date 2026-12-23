# Phase 11.4 — Extensible multi-bot feature catalog

## Owner workflow

In the Master Bot, open **Manage Features**, choose an active bot, then select a category or a feature name. The same catalog is available from **My Bots**. Each row shows the assignment and current availability separately. Existing enable and disable buttons still work.

- Selecting a feature opens its description, category, requirements and status. Enabled features have a **Show keyboard** or **Hide keyboard** action. This controls reply markup when that feature responds. It does not revoke command access.
- **Copy features from another bot** lists other active bots owned by the caller. Confirming replaces the target's assignments and keyboard settings using the same operation as the HTTPS editor. This leaves credentials, profile settings and user data untouched. Cancel or navigate away to discard the pending confirmation.
- The handler checks the active owner and selected bot. Source selection checks ownership and active status. On confirmation, `BotEditService` and `BotFeatureService.replace` recheck both bots. Confirmation uses the existing single-use bot/chat/user reply state. A stale or replayed confirmation without a matching pending selection is rejected.

## Catalog and execution

[BotFeature](../src/main/java/com/smartai/telegrambot/feature/BotFeature.java) retains its existing metadata constructors. They default to System with no required capabilities. Categories are AI, Telegram, Document, Image, Career, Utility and System. The Master Bot only shows populated categories.

| Production feature | Code | Category | Default |
| --- | --- | --- | --- |
| Main menu | `welcome` | System | Enabled |
| Help | `help` | System | Enabled |
| Conversations | `chats` | Telegram | Enabled in the database profile |

The existing Group Search provider, TDLib client and persistence service are infrastructure. They do not register a user-facing feature. No new business feature, placeholder, marketplace service or plugin loader was added.

| Question | Source |
| --- | --- |
| Is the feature installed? | [FeatureRegistry](../src/main/java/com/smartai/telegrambot/feature/FeatureRegistry.java) discovers Spring implementations. [BotFeatureService](../src/main/java/com/smartai/telegrambot/service/BotFeatureService.java) includes only installed implementations with active catalog rows. |
| Is it enabled for this bot? | The existing bot assignment and active bot/owner checks govern access. Bot-specific keyboard preferences remain independent of provider health. |
| Can it run now? | Each required capability has a display name and a readiness check receiving the bot ID. The registry evaluates all requirements on catalog access and checks the target again before execution. No requirements means available. A failed check affects only its feature. |

Use fast, local readiness checks against feature-owned services. Optional providers must initialize independently of bot startup. Avoid remote calls in a capability check. Runtime exceptions and linkage failures during checks are logged without raw provider messages and treated as unavailable. A temporary outage leaves assignments and command registration intact. Commands, menu actions, callbacks and pending replies all pass through the execution check. Once the capability recovers, the next invocation can run without re-enabling the feature.

Features keep their own services, callback parsing and workflow state. [FeatureConversations](../src/main/java/com/smartai/telegrambot/feature/FeatureConversations.java) still handles a single transient pending reply per bot, chat and user. Only Conversations opts into unmatched input. The [message handler](../src/main/java/com/smartai/telegrambot/handler/TelegramMessageHandler.java) now checks the normalized Back or Cancel command before dispatching the resolved feature code. This restores cancellation of feature-owned pending actions and fixes both regressions reported in [Phase 11.3](phase-11.3-persistence-report.md).

## Persistence and scope

No migration was needed. V1 already provides unique feature codes and bot assignments, and V3 stores keyboard visibility. Categories and readiness belong to installed code. V1–V9, feature codes, default assignments, stored preferences and all Group Search infrastructure remain unchanged by this phase.

## Verification

Java 21 compilation and Spotless passed. All 108 regression tests passed with zero failures, errors or skips, including the 22 focused Master Bot and independent routing tests. Coverage includes category browsing, owner checks, confirmed assignment copying, keyboard settings, provider failure and recovery, and feature execution with Conversations disabled.

The suite used embedded PostgreSQL, mocked Telegram interactions and a local native TDLib smoke test. This phase did not perform live Telegram authentication or deploy the application.
