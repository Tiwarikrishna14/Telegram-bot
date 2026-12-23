# Phase 11.0 — Group Search architecture and TDLib feasibility

**Decision** — Public group and channel discovery is technically feasible with an authorized Telegram user account. Keep it opt-in per deployment and per managed bot. Defer rollout until the Phase 10.2 cancellation regression is fixed, the proposed account use is reviewed and the native build and login are tested. This is a design assessment only.

## Routing audit

The working tree contains the independent routing changes described in [10.2](phase-10.2-implementation-report.md), addressing the main coupling identified in [10.1](phase-10.1-feature-readiness.md). **Phase 10.2 is incomplete.** Independent execution works without chat services, but navigation does not invoke feature cancellation correctly.

The full Java 21 run of `mvn -o -B test` reached Surefire and failed with 58 tests, 56 passed, 2 failed, 0 errors and 0 skipped. Seven of eight independent routing tests passed, covering chat-free execution, switching, scoped continuations, disabled features and mal
formed input among other cases. The current run includes the revised legacy callback test that the previous report had left unverified.

| Failure | Observed behavior |
| --- | --- |
| `IndependentFeatureRoutingTest.routesLegacyChatCallbacksAndRejectsMalformedOrOversizedCallbacks` line 159 | `chats:cancel:123` reaches `cancelRemoval`. The following `/cancel` never invokes `cancelPendingActionIfPresent`. |
| `MasterBotTest.sameTelegramUserHasIsolatedStateHistoryPreferencesAndUpdateIds` line 476 | After the second bot receives the keyboard action `Cancel`, confirming the pending clear still succeeds. The expected security exception is absent. |

[TelegramMessageHandler](../src/main/java/com/smartai/telegrambot/handler/TelegramMessageHandler.java) normalizes Back and Cancel, then compares the **resolved feature code** with `/back` and `/cancel`. [FeatureRegistry.action](../src/main/java/com/smartai/telegrambot/feature/FeatureRegistry.java) returns `welcome` for both commands. Taking the pending reply still clears the transient map entry, which explains why prompt navigation tests can pass while the chat confirmation survives. In a separate fix, check the normalized command before dispatch, exercise both commands and keyboard labels, and verify that enabled features cancel only the originating bot/user's state. No fix was applied here.

## Existing extension points and proposed flow

1. Register a Spring `BotFeature` in the database-backed deployment with code `group_search`, command `groupsearch`, menu action **Find groups and channels**, both metadata flags false and no callback actions initially. Keep `chats` as the sole unmatched-input fallback. The Master Bot continues to handle management separately. Legacy default assignments remain unchanged.
2. Let `FeatureRegistry` discover and validate the feature. `BotFeatureService` synchronizes the catalog, handles owner-authorized assignments, defaults, copy/reset and post-commit command refresh. Reuse `MasterBotHandler` for toggles and `BotEditService` for configuration including keyboard visibility. Custom command lists may omit the new command. Keyboard visibility controls reply markup and does not authorize execution.
3. Use the existing private-chat checks and registry authorization. A plain `/groupsearch` or menu action prompts for a query. The registry matches whole actions, so inline arguments are outside this design. Require an identifiable sender. When ready, call `FeatureConversations.awaitReply(bot.id(), chatId, userId, "group_search")` before rendering `TelegramKeyboardService.replyKeyboard(request)` so Back and Cancel appear when keyboards are enabled.
4. Commands and recognized actions take precedence. The next text or supported media reply consumes the pending code and the registry checks enablement again. On continuation, trim and bound the query once, reject media and prompt again for invalid input. The synchronized map holds one code per bot/chat/user, evicts beyond 10,000 entries and disappears on restart. No active chat or `ConversationService` is needed.
5. Return a short list of titles, types and public links through `TelegramApiService.sendMessage` and the existing DTOs using the originating `BotContext`. Treat titles as untrusted plain text. Distinguish empty results, temporary throttling and unavailable search. Never pass the bot token or webhook secret to TDLib. If callbacks are added later, declare their actions, use `group_search:action:payload` within 64 UTF-8 bytes and validate payload ownership inside the feature. A bare feature code also routes, so handle it as a prompt.

## Provider boundary and packages

Keep all components inside `com.smartai.telegrambot` in the current Spring Boot process.

| Proposed location | Responsibility |
| --- | --- |
| `handler.GroupSearchHandler` | Implement the feature, prompt, validate input and render replies. |
| `feature.groupsearch.GroupSearchService` | Enforce scoped quotas, deadlines, result limits and deduplication. Keep request identity here for delivery checks. |
| `feature.groupsearch.GroupSearchProvider` | Expose one asynchronous operation, `CompletionStage<List<PublicChat>> search(String query, int limit)`. A public result contains title, group/channel kind and active username. Surface unavailable and rate-limited outcomes distinctly, with retry duration when known. |
| `feature.groupsearch.tdlib` | Own conditional configuration, session lifecycle, TDLib update handling, filtering and error translation. Keep generated classes and native loading inside this package. |

Keep the feature and service independent of JNI types. Supply an unavailable provider when the adapter is absent or disabled. Only load the adapter configuration when explicitly enabled and the binding is on the classpath. Isolate native initialization from Spring bean construction, run it after startup, and handle missing configuration, inaccessible storage and linkage failures locally with a sanitized operator diagnostic. Never block application readiness on login. A registered but unavailable feature can still appear in management. If assigned, respond immediately without collecting a query. Do not silently change saved assignments.

Use bounded asynchronous work. Keep TDLib callback threads and polling/webhook handlers free of blocking lookups and Bot API sends. Before delivery, resolve the current bot, recheck active assignment and discard stale, cancelled or superseded work keyed by bot/chat/user. Keep this state bounded and short-lived. A shared provider must never return account-specific state or share request results between tenants.

## Search capabilities and authorization

The [HTTP Bot API](https://core.telegram.org/bots/api#getchat) supports lookup by known ID or username and has no global public chat keyword search. The current REST client remains responsible for bot transport. Telegram marks [contacts.search](https://core.telegram.org/method/contacts.search) user-only. TDLib's [request handlers](https://github.com/tdlib/td/blob/master/td/telegram/Requests.cpp) explicitly check user status for plural public search. All four operations below are ordinary post-authorization requests.

| TDLib operation | Authorized account | Use and limits |
| --- | --- | --- |
| [searchPublicChats](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1search_public_chats.html) | User required. TDLib bot login cannot perform this search. | Matches title and username. Returns chat IDs including possible public user chats. Omits private chats with contacts and chats already in the account's chat list. No offset or caller-controlled result count. |
| [getChat](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1get_chat.html) | User or bot with access. Offline for users. | Resolve each known chat ID. Keep only `chatTypeSupergroup`, extract its supergroup ID and channel flag, and use the chat title. |
| [getSupergroup](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1get_supergroup.html) | User or bot with access. Offline for users. | Use the extracted supergroup ID. Require an active public username, discard inaccessible or private entries and construct a validated HTTPS t.me link. |
| [getSupergroupFullInfo](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1get_supergroup_full_info.html) | User or bot subject to access. | Optional description or detail lookup, cached by TDLib for up to one minute. Skip in the first list to avoid extra network calls and exposure of unrelated fields. |

Preserve Telegram order, bound the number of IDs inspected and stop at the local display limit. Skip individual stale entries. Propagate systemic failures. Results depend on the account, availability and Telegram ranking. Do not promise exhaustive coverage, exact totals or pagination.

## Java 21 and native deployment

Use **TDLib 1.8.72** as the compatibility candidate observed in [upstream CMake](https://raw.githubusercontent.com/tdlib/td/master/CMakeLists.txt). The branch moves. Record an immutable source commit and checksums before building, and generate the Java API and native library from that same revision. This version is a source-level assessment, without a verified binary or Java 21 runtime test.

- Prefer the [official Java JNI binding](https://github.com/tdlib/td/blob/master/example/java/README.md). Its documented JDK minimum is 1.6, so Java 21 is a viable target. Build with the target JDK headers and compile the generated `org.drinkless.tdlib.TdApi` and `Client` with JDK 21. The official build also offers `JsonClient` via `TD_JSON_JAVA=ON`, which still needs native code.
- The official instructions describe a CMake build. No official self-contained Maven Central distribution was verified. Package the matched Java classes as an internal Maven artifact for the optional build and ship the native binary separately. [TDLight Java](https://github.com/tdlight-team/tdlight-java) is a third-party alternative documenting Java 21, an MCHV Maven repository, BOM, Java wrapper and platform-specific `tdlight-natives` classifiers. Review its provenance, bundled version and runtime dependencies separately. Avoid mixing binding families.
- Follow the [build guide](https://tdlib.github.io/td/build.html?language=Java) and [dependencies](https://github.com/tdlib/td#building). Use CMake, a C++17 compiler, gperf, OpenSSL, zlib and a JDK. Build TDLib with `TD_ENABLE_JNI=ON`, install it, then build `example/java` pointing `Td_DIR` to its CMake package. Match JVM architecture and native ABI. Configure `java.library.path` before JVM startup and ensure the OS loader can resolve transitive dependencies.
- **Linux and Docker** — Build `libtdjni.so` for each target CPU and compatible libc in a separate build stage. The current Dockerfile copies only the app JAR into `eclipse-temurin:21-jre`. For the optional image include JNI and required runtime libraries, verify `ldd` and run a Java 21 load/close smoke test as UID/GID 10001. Add a private writable session volume separate from Compose's PostgreSQL volume. Permit outbound Telegram data-center connections. Keep secrets out of image layers. Retain a native-free default build.
- **Windows** — Build `tdjni.dll` with matching MSVC architecture, JDK and vcpkg toolchain. Supply required runtime DLLs on the loader path and protect the session directory with service-account ACLs. Test on Windows separately. Native crashes can terminate the JVM, so an optional classpath guard cannot replace platform testing.

## Configuration and authentication lifecycle

Proposed settings apply only to the optional provider. Missing values leave search unavailable while existing bots continue running.

| Setting | Purpose |
| --- | --- |
| `GROUP_SEARCH_ENABLED` | Deployment switch, false by default. Each managed bot also requires its own assignment. |
| `TDLIB_API_ID`, `TDLIB_API_HASH` | Application credentials from [my.telegram.org](https://core.telegram.org/api/obtaining_api_id). Inject securely. These do not authorize a user. |
| `TDLIB_SESSION_DIR`, `TDLIB_DATABASE_KEY_FILE` | Persistent per-account directory and separately mounted stable encryption key. Restrict access to the service identity. |
| `GROUP_SEARCH_TIMEOUT`, `GROUP_SEARCH_RESULT_LIMIT` | Local deadline and display cap. Tune together with per-user, per-bot and account-wide request budgets during the pilot. |

1. For a pilot, propose one dedicated operator-controlled user account, with explicit consent for the intended service. This shares search exclusions and flood waits across participating bots. Confirm the use case is permitted before activation. Never borrow a customer's personal session. Run one client per session directory with exclusive ownership. Keep the provider disabled on other replicas.
2. Subscribe to [authorization updates](https://core.telegram.org/tdlib/getting-started). At `authorizationStateWaitTdlibParameters`, send [setTdlibParameters](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1set_tdlib_parameters.html) with production DC selection, application credentials, database directory and key, files path, language, device, OS and application version. Disable unnecessary message storage and secret chats.
3. Provision interactively via a protected operator console with the runtime client stopped. Follow the states received for phone number, login code, email verification, device confirmation or two-step password. Stop for operator intervention on unexpected states or registration. Never collect credentials through managed bots, persist one-time codes or log authentication updates.
4. On restart reopen the same directory with the same key. Gate searches on `authorizationStateReady` and a verified user identity. If authorization expires or is revoked, withdraw readiness, stop accepting work and request operator reauthorization. A bot token cannot substitute for this session.
5. On normal shutdown drain work, send [close](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1close.html) and wait for `authorizationStateClosed` before releasing storage. Reserve logout/revocation for deliberate deprovisioning. Treat session files and backups as credentials.

## Persistence

No PostgreSQL change is required for a single prompt and live results. Reuse [V1](../src/main/resources/db/migration/V1__bot_foundation.sql) and [V3](../src/main/resources/db/migration/V3__feature_keyboard_preference.sql) through the current entities and repositories. The unique feature code and `(bot_id, feature_id)` assignment already cover enablement and keyboard preference. Catalog synchronization supplies metadata. Do not seed a migration, store queries, copy session secrets with bot settings or write search state into chat conversations.

TDLib's local session database requires separate durable storage. If durable user state is later justified, use a new versioned Flyway migration following [V6](../src/main/resources/db/migration/V6__bot_conversations.sql), with bot-scoped indexes, uniqueness, a composite foreign key to `bot_users(bot_id, telegram_user_id)` and bot-scoped Spring Data queries.

## Telegram restrictions and rate limits

Follow the [API terms](https://core.telegram.org/api/terms), [bot developer terms §4.3](https://telegram.org/tos/bot-developers) and [content licensing terms](https://telegram.org/tos/content-licensing). Use the application's own API ID, disclose the processing of queries and minimize data. Limit access to explicit user searches and public metadata. Exclude crawling, bulk indexing, member or message harvesting, AI ingestion, automated joins and unsolicited outreach. Technical access does not establish permission to relay searches through a shared account. Review that arrangement and privacy disclosures before launch.

Telegram documents [MTProto flood waits](https://core.telegram.org/api/errors) including 420 `FLOOD_WAIT_X` in seconds. [TDLib's network scheduler](https://github.com/tdlib/td/blob/master/td/telegram/net/NetQueryDelayer.cpp) can delay requests internally or surface 429 with a retry interval. No fixed safe search quota was established. Bound concurrency and queue length, throttle each requester and bot, and pause the shared account for at least the indicated wait. If unavailable, use conservative increasing backoff with jitter. Reject excess work promptly, discard late responses and invite a later retry. Do not retry in a tight loop, rotate accounts to bypass limits or reuse Bot API transport retry rules. Log only sanitized status, counts and timing.

## Environment blockers and implementation sequence

The inspected Linux x86-64 workspace has JDK 21 available alongside default Java 25. No TDLib binding appears in the POM, no tdjni or tdjson library was found in the loader cache or inspected library locations, and no TDLib credentials were apparent in the shell environment. The current container configuration lacks a session mount. No operator login, live Telegram search, Windows build or native Docker test was performed. The regression failures above remain open.

Recommended order for separately authorized work:

1. Repair navigation cancellation and rerun the full Java 21 suite. Verify disabled features stay inaccessible and confirmation state remains isolated.
2. Confirm account authorization and terms, pin the native build and test load, login, restart, search and clean shutdown on target platforms. Verify the default deployment starts without JNI, credentials or session storage.
3. Implement the provider contract and feature with a fake provider. Test chat-free routing, owner opt-in, copy/reset, media rejection, cancellation, cross-bot isolation and disablement during an outstanding request.
4. Wire the conditional adapter and test mixed results, stale IDs, timeouts, shared flood waits, revoked sessions and missing or incompatible libraries. Pilot on one opted-in bot. Disable the deployment switch to withdraw search without losing assignments.

Phase 11.0 ends with this assessment.
