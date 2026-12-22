# Phase 11.3 — Group Search persistence and caching

## Search flow

[GroupSearchService](../src/main/java/com/smartai/telegrambot/feature/groupsearch/GroupSearchService.java) runs under the `database` profile. Call `search(botId, keywords, scope)` with the internal bot ID resolved by the platform. The asynchronous response contains a source and the existing ordered, pageable `Results`. The caller remains responsible for feature authorization.

- `CACHE` means the ordered result set came from a valid bot-scoped cache entry. This includes cached empty results and an entry already committed by a concurrent writer.
- `TELEGRAM` means this request populated the result set through the provider. TDLib can supply cached metadata of its own. Each chat's `retrievedAt` reflects the stored metadata synchronization time, which can differ from the query time.

A single [Query](../src/main/java/com/smartai/telegrambot/feature/groupsearch/GroupSearchProvider.java) applies the Phase 11.2 Unicode normalization, whitespace handling and validation before lookup. Case is preserved. Existing callers can still use `provider.search(keywords, scope)`. No local directory search, text index, menu or bot command was added.

## Schema and isolation

[V9__group_search_cache.sql](../src/main/resources/db/migration/V9__group_search_cache.sql) follows V8. V1–V8 are unchanged. Hibernate continues to validate the schema.

| Table | Stored data and constraints |
| --- | --- |
| `telegram_public_chats` | One shared row per unique BIGINT Telegram chat ID. The supergroup ID is also BIGINT. Nullable metadata keeps absent counts and flags distinct from known values. Links are rebuilt from the provider-validated username. The V2 trigger maintains the update timestamp. |
| `group_search_queries` | One entry per bot, normalized keyword fingerprint, search scope and configured result limit. Expiration and per-bot creation indexes support cleanup. Bot deletion cascades to entries. |
| `group_search_results` | Foreign keys to query and public chat, a composite primary key preventing duplicate chats, and unique zero-based positions per query. Removing a query removes its mappings. A reverse index supports orphan detection. |

The `normalized_query` column holds a 32-byte HMAC-SHA-256 fingerprint of the normalized keywords with a version prefix and bot ID, using the deployment's existing external bot encryption key. This supports exact cache lookup without retaining readable search text. Rotating that key invalidates lookups. The cache contains no requesting user IDs, individual search history, member lists, messages, preferences, favourites or workflow state. Only public chat metadata is shared. The current provider uses one operator account. Purge the cache when switching provider accounts because account-specific exclusions can change.

## Transactions and concurrency

A dedicated bounded search executor handles database work. A short read transaction locks a valid query for shared access while loading its ordered, available chats. The transaction ends before the provider call. A provider failure propagates without writing an empty entry or serving expired data.

Identical in-flight requests for one bot share a future in the same process. Separate processes may call Telegram concurrently. On completion, a new transaction locks the bot row using PostgreSQL `FOR NO KEY UPDATE`, checks again for a valid entry, then evicts, upserts and writes the complete mapping atomically. Public chat upserts use `ON CONFLICT` in Telegram ID order to avoid taking shared row locks in different orders. Older metadata cannot overwrite more recent observations. Mapping positions use the provider's first occurrence order. A missing result in a subsequent search does not prove global unavailability. Rows marked unavailable are filtered from reads.

## Retention and operations

- `GROUP_SEARCH_CACHE_TTL` sets `telegram.group-search.cache-ttl` and defaults to **15 minutes**. Use a Spring duration from 1 second through 24 hours. The optional Compose override forwards this setting. Changes affect new entries. Hits do not extend expiry.
- `GROUP_SEARCH_RESULT_LIMIT` retains its default of 10 and range of 1–100. Changing the limit creates a distinct cache identity. Each bot retains at most 500 query entries through this service, evicting the oldest first.
- Expired entries cannot be served. Writes prune expired entries for that bot. Scheduled cleanup runs with a 60-second delay between passes and deletes up to 500 expired entries and 1,000 unreferenced public chats per pass. It skips locked rows. Physical deletion can lag expiration during downtime or a backlog. Public metadata remains while referenced by another retained result.
- These are application retention choices. Review the [Telegram bot developer terms, sections 4.2–4.4](https://telegram.org/tos/bot-developers) and [API terms](https://core.telegram.org/api/terms) before rollout. Limit processing to requested discovery, disclose caching, protect database and backup storage, keep keys separate and honor applicable removal requests promptly. For immediate removal, delete the affected bot's query entries and run cleanup. For a public chat removal, remove its mappings and metadata in one transaction. No bulk directory collection or background Telegram crawling is performed.

## Verification

Java 21 compilation, repository-wide Spotless and optional Compose validation passed. The targeted PostgreSQL 14.15 run passed **13 of 13** tests in `GroupSearchPersistenceTest` and `BotPersistenceTest`. The new tests use an embedded PostgreSQL database and a mocked provider. They exercise cache hits, misses, empty results, provider failure outside a transaction, expiration, ordering, uniqueness, nullable metadata, stale updates, isolation, cleanup, capacity and concurrent population across two service instances. Flyway successfully initialized empty databases and upgraded populated V1 and V8 schemas to V9. Reapplying the migrations made no changes. No live Telegram search or production database migration was run.

The final Java 21 regression run (`mvn -o -B test`) failed with **99 total, 96 passed, 2 failed, 0 errors and 1 skipped**. All 13 persistence tests passed in the full suite. The optional native smoke test was skipped. Both failures match the [Phase 11.2 baseline](phase-11.2-search-provider-report.md) for chat cancellation:

- `IndependentFeatureRoutingTest.routesLegacyChatCallbacksAndRejectsMalformedOrOversizedCallbacks` line 159
- `MasterBotTest.sameTelegramUserHasIsolatedStateHistoryPreferencesAndUpdateIds` line 476

This phase leaves navigation and cancellation behavior unchanged.
