# Phase 11.5 — Search filters, pagination and favourites

## Using Group Search

The database profile now registers `group_search` in the Telegram category. The previous phases supplied the provider and cache. This phase adds the user-facing handler through the existing feature registry. The central dispatcher, default assignments and unmatched-input handling are unchanged.

Enable Group Search on a managed bot. In a private chat, send `/groupsearch` or choose **Find groups and channels**, then send the keywords. The prompt uses `FeatureConversations`. Use `/favourites` to browse saved chats even when live search is unavailable.

## Results and navigation

The handler requests all supported types once. Filters and pagination use only that bounded response, which may come from cache. A page change never requests more Telegram results. The configured result limit applies before filtering, so a filtered list can be empty even when other matches exist on Telegram.

- Tap **Type** to cycle through all public chats, groups and channels.
- **Min** cycles through any count, 100, 1,000 and 10,000. A threshold includes exact matches and excludes unknown counts. Without a threshold, missing counts display as unknown.
- **Sort** cycles through provider relevance, descending member count and case-insensitive title. Missing sort values appear last. Ties keep the provider order.
- Explicit scam or fake flags hide a result by default. The toggle reveals flagged entries with a warning. Unknown flags provide no assurance of safety.

Changing a filter returns to page one. Each page shows up to five chats, its page number and applicable navigation buttons. Back from favourites restores the filtered results page when available. Back at the top level closes the view. New search prompts for keywords.

Each rendered view gets a fresh opaque token. Callbacks carry the feature route, token and action, including a visible row index where needed. The server resolves rows from the current snapshot after matching the bot, chat and callback sender. Older buttons expire when replaced. The in-memory store retains one view per owner tuple and at most 2,000 entries per process, with a 15-minute idle timeout. Restart or eviction requires a new search or reopening favourites. Pagination requires routing updates to the same process.

## Storage

[V10](../src/main/resources/db/migration/V10__group_search_favourites.sql) references the existing bot-user composite key and public chat row. A unique constraint and conflict-safe insert prevent duplicate saves. Saves and removals use the originating bot and Telegram user. Favourites are ordered newest first and survive search-cache cleanup. Unavailable chats can still be removed. Open buttons use available public links from stored metadata, which may become stale. Saving never joins a chat.

## Verification

The handler tests cover filters, missing metadata, ordering, page boundaries, malformed and stale callbacks, owner isolation, expiration, eviction, cancellation and favourites navigation. Embedded PostgreSQL tests cover migration upgrades, ownership, duplicate inserts, removal, cross-bot isolation and cleanup. Telegram interactions use test doubles.

Java 21 Maven `spotless:apply verify` passed with 115 tests, zero failures, zero errors and zero skips. Spotless checked 80 Java files. The run included the existing local TDLib version and shutdown smoke test with `-Dtdlib.smoke.library`. No live Telegram login, search or deployment was performed.
