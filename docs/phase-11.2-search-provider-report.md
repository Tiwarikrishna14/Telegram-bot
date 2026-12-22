# Phase 11.2 — Public chat search provider

## Contract and configuration

[GroupSearchProvider](../src/main/java/com/smartai/telegrambot/feature/groupsearch/GroupSearchProvider.java) exposes one asynchronous operation, `search(keywords, scope)`. Choose `GROUPS`, `CHANNELS` or `ALL`. The returned `CompletionStage<Results>` contains an immutable ordered list of [PublicChat](../src/main/java/com/smartai/telegrambot/feature/groupsearch/PublicChat.java) records. Use `results.page(pageIndex, pageSize)` on that same snapshot. Page indexes start at zero. An out-of-range page is empty and causes no Telegram calls.

[TdLibGroupSearchProvider](../src/main/java/com/smartai/telegrambot/feature/groupsearch/tdlib/TdLibGroupSearchProvider.java) reuses the single [Phase 11.1 client](phase-11.1-tdlib-report.md). An authorized regular user session is required. Set `GROUP_SEARCH_RESULT_LIMIT` (Spring property `telegram.group-search.result-limit`) to an integer from 1 to 100. The default is 10. The optional Compose override forwards this variable. A numeric value outside the range makes searches unavailable.

The provider normalizes keywords to Unicode NFC, collapses whitespace and trims the result. It accepts 1–128 Unicode code points after normalization and rejects remaining control characters, missing keywords or missing scope with `IllegalArgumentException`. These are local input bounds. Telegram may reject a short query.

## Discovery and metadata

1. Issue one [searchPublicChats](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1search_public_chats.html) request with the normalized query. Telegram searches titles and usernames, can return people, and excludes chats in the session's chat list and private chats with contacts. Results depend on the account and Telegram ranking. The method provides no offset, exhaustive total or continuation token.
2. Deduplicate chat IDs in first-seen order. Resolve up to four candidates concurrently per search. [getChat](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1get_chat.html) supplies the title and [chatTypeSupergroup](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1chat_type_supergroup.html) supplies the supergroup ID and channel flag. Discard unsupported, mismatched and out-of-scope results before requesting details.
3. Call `getSupergroup` with the supergroup ID. Require a valid primary [active username](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1usernames.html) to establish public visibility and construct the HTTPS t.me link. Skip banned, access-restricted and direct-message groups. Use the [verification status](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1verification_status.html) for verified, scam and fake flags. Preserve explicit false values and leave absent flags null.
4. Use `getSupergroupFullInfo` for the description and count. Prefer a positive [full-info count](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1supergroup_full_info.html), then a positive [supergroup count](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1supergroup.html). Zero means unknown. Missing counts and blank descriptions or titles remain null. `retrievedAt` records the local retrieval instant. TDLib may serve cached metadata.
5. Collect the batch in discovery order and stop when the configured number of usable results is reached or the available IDs run out. No joins, member lists, message history, application cache, database migrations or menus are involved.

## Failure behavior

- An unavailable session fails the request before discovery. A TDLib 401 withdraws session readiness. Authentication requires operator intervention.
- Each request retains the configured TDLib timeout. The provider also applies a 30-second search deadline and stops starting new batches after it expires. Work already sent to Telegram can finish later.
- Per-chat errors 400, 403 and 404 skip that candidate. A timeout or transient server failure during optional full-info retrieval retains the basic public result. Discovery failures, required lookup timeouts, authorization errors and flood waits are surfaced to the caller. An empty successful result means no usable matches.
- The client now preserves status and wait information through the existing `TelegramApiException`. It recognizes [Telegram flood waits](https://core.telegram.org/api/errors) and [TDLib 429 retry intervals](https://github.com/tdlib/td/blob/master/td/telegram/net/NetQueryDelayer.cpp). A 420 or 429 produces status 429 with remaining seconds in `getRetryAfter()`. If no interval is recognizable, the local fallback is 60 seconds. The shared client rejects new and queued work during the wait, including after a late error. Longer waits extend the in-memory deadline. There is no automatic retry or account rotation.

## Verification

The Java 21 focused run passed **34 of 34 tests**. These include 14 mocked provider cases and 20 client cases, with the optional native version and close check enabled. Coverage includes all three scopes, normalization, filtering, missing fields, ordering, pagination, limits, concurrency, authorization loss, timeout, and both flood-wait formats. The optional Compose file validated with `docker compose config -q`. No live Telegram discovery was performed.

Java 21 compilation and repository-wide `spotless:check` passed. The full `mvn -o -B test` run failed with **92 total, 89 passed, 2 failed, 0 errors and 1 skipped**. The optional native test was skipped in this run and passed in the focused run. Both failures match the existing cancellation regression documented in [Phase 11.1](phase-11.1-tdlib-report.md):

- `IndependentFeatureRoutingTest.routesLegacyChatCallbacksAndRejectsMalformedOrOversizedCallbacks` line 159
- `MasterBotTest.sameTelegramUserHasIsolatedStateHistoryPreferencesAndUpdateIds` line 476

No routing changes were made in this phase.
