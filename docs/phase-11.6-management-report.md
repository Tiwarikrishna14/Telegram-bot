# Phase 11.6 — Master Bot Group Search configuration

## Owner workflow

Open **Manage Features**, select an active bot you own and choose **Telegram**. Group Search is opt-in. **Enable Group Search** adds `/groupsearch` and `/favourites` to the available commands. Select **Group Search** to change keyboard visibility and defaults. The check marks show the current choices.

| Bot use | Group Search | Conversations |
| --- | --- | --- |
| Search only | Enabled | Disabled |
| Chat only | Disabled | Enabled |
| Hybrid | Enabled | Enabled |

Main menu and Help remain independently selectable. Keeping Main menu enabled provides `/start` and `/menu`. Search works without a conversation, including when it is the only enabled feature.

| Setting | Choices | Initial value |
| --- | --- | --- |
| Default search type | All, groups, channels | All |
| Results per page | 3, 5, 10 | 5 |
| Scam or fake flags | Hide, show | Hide |

A new search applies the defaults to the available result set. Users can still change the filters. Page size also applies when opening favourites. Open views keep their original page size so an existing save or remove button continues to identify the same item. The provider result limit is unchanged.

**Hide keyboard** removes the feature from newly rendered shared reply keyboards and hides the reply keyboard on its prompts. Commands and inline result controls remain usable. Previously delivered Telegram keyboards can stay visible until the next reply.

## Copying and storage

From the target bot, choose **Copy features from another bot**, select another active bot you own and confirm replacement. The existing ownership and confirmation checks apply. Copying an enabled Group Search assignment includes its keyboard visibility and an independent copy of its three defaults. Registration from a source bot and selected-feature copies follow the same rule. Copying a different selected feature leaves search settings alone. Copying a full configuration without search disables it on the target. No copy transfers favourites or search sessions.

[V11](../src/main/resources/db/migration/V11__group_search_settings.sql) stores the three defaults in a single row keyed by bot ID. The existing settings JSON is specific to keyboard preferences. Bots without a search settings row use the initial values. Temporarily disabling search retains settings and favourites. Restoring platform defaults resets the search preferences and leaves favourites intact.

## Runtime behaviour

The existing registry discovers the database-profile handler. Startup synchronization upserts its catalog metadata without a seed migration. The Master Bot uses the existing feature catalog, owner checks, edit service and post-commit command refresh. Custom command lists still restrict what Telegram displays. No restart or central dispatcher change is required.

After a committed disable, the handler invalidates that bot’s local search views, pending search completions and prompts. A stale reply is consumed once to prevent keywords falling through to Conversations. The registry checks the active assignment on commands, menu actions, callbacks and continuations. A rollback leaves the previous state intact. Sessions remain process-local as in Phase 11.5.

## Verification

Master Bot tests exercise catalog discovery, owner checks, runtime toggles, all three feature combinations, keyboard rendering, command updates, confirmed and selected copies, independent defaults, stale callbacks, rollback and saved favourites. Handler tests cover searches completing after disablement. The suite uses embedded PostgreSQL and test doubles for Telegram requests and search results.

Java 21 Maven `spotless:apply verify` passed with 119 tests, zero failures, zero errors and zero skips. The run included the existing offline native TDLib smoke test. The registration editor script passed `node --check`. No live Telegram calls or deployment were performed.
