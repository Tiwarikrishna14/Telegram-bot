# Phase 11.1 — Optional TDLib client

## Integration

The Spring singleton [TdLibClient](../src/main/java/com/smartai/telegrambot/feature/groupsearch/tdlib/TdLibClient.java) runs one session after `ApplicationReadyEvent`. Its daemon thread owns native initialization, receiving updates and dispatching work. The Bot API client, feature registry, bot handlers and database schema are unchanged. This phase provides an infrastructure readiness check and asynchronous execution only. There is no search command, provider business logic or public login endpoint.

**Binding choice** — The [Phase 11.0 design](phase-11.0-group-search-design.md) preferred generated JNI classes as a candidate. The verified implementation uses JNA 5.13.0 to bind TDLib 1.8.72's [official JSON C API](https://core.telegram.org/tdlib/docs/td__json__client_8h.html) directly. The four UTF-8 calls are `td_execute`, `td_create_client_id`, `td_send` and `td_receive`. Maven supplies JNA. Supply the separate native **tdjson** library, with no generated TdApi JAR, tdjni or tdjsonjava dependency. The version check must succeed before the client submits credentials.

- Check `isReady()` for provider availability. `execute(ObjectNode)` returns a failed future while unavailable, including during login, and never starts authentication. Only trusted internal code should construct requests. Do not proxy arbitrary bot input to this method.
- One receiver matches the client ID and correlates responses by `@extra`. The client limits ordinary work to 32 in flight and 32 queued. Overflow fails immediately. Deadlines include queue time. A timeout discards the result and does not cancel Telegram's server-side operation. Keep completion callbacks short and move blocking work to another executor.
- Startup, authentication and library failures leave this component unavailable for the current run. No retry loop or account switching occurs. The client avoids logging raw exception messages, TDLib payloads and authentication data. In-process native crashes remain a JVM risk.
- On shutdown the component rejects new work, fails outstanding futures and requests `close`, waiting up to five seconds for `authorizationStateClosed`. It does not log out. One exclusive lock protects the session directory during operation.

## Operator configuration

Set these values outside source control. Existing deployments need no changes.

| Environment variable | Value |
| --- | --- |
| `TDLIB_ENABLED` | Defaults to false. Enable only on one instance. |
| `TDLIB_API_ID`, `TDLIB_API_HASH` | Positive integer ID and secret hash for the operator's [Telegram application](https://core.telegram.org/api/obtaining_api_id). Inject through the runtime environment. |
| `TDLIB_NATIVE_LIBRARY` | Absolute path to the trusted tdjson shared library for the JVM's OS and CPU. |
| `TDLIB_SESSION_DIR` | Absolute path to a private, persistent writable directory. POSIX mode 0700 is required. Use a dedicated service account and equivalent Windows ACLs. |
| `TDLIB_DATABASE_KEY_FILE` | Protected file containing exactly 32 random **raw bytes**. The client Base64-encodes the key for TDLib's bytes field. Retain the same key separately from the session. |
| `TDLIB_REQUEST_TIMEOUT` | Spring duration, default 10s, between 1ms and 5m. Applies to submitted requests, excluding the time an operator spends entering a secret. |
| `TDLIB_INTERACTIVE` | Defaults to false. Set true only for attended provisioning from a trusted TTY. |

For a new session, create the directory and generate the key once, for example using `umask 077` and `openssl rand -out /protected/tdlib.key 32` at a new path. Never regenerate a key over an existing one. Keep session files, key, backups and secrets outside the checkout and image. Protect access to the host, terminal, process environment and Docker daemon.

## Authorization

1. Stop any instance using this session or serving the same bots. Launch the application in the foreground with the required configuration and interactive mode enabled. Use an existing operator-controlled user account. Never enter login data into a managed bot, command arguments or a web form.
2. The client follows [TDLib authorization updates](https://core.telegram.org/tdlib/getting-started). On `authorizationStateWaitTdlibParameters` it provides the API credentials, encrypted database settings and device metadata. Persistent session reuse can skip the prompts.
3. On `authorizationStateWaitPhoneNumber`, `authorizationStateWaitCode` and `authorizationStateWaitPassword`, enter the international phone number, code and two-step password only as requested. Java's local console hides all three inputs. The corresponding calls are `setAuthenticationPhoneNumber`, `checkAuthenticationCode` and `checkAuthenticationPassword`. There is no stdin fallback. Unattended mode closes if a prompt would be required.
4. At `authorizationStateReady`, `getMe` must confirm `userTypeRegular`. Wait for the log message **TDLib user session ready**, shut down normally, then restart with interactive mode off using the same volume and key.
5. Logging out, closing, revocation or a rejected answer removes availability. [Email address/code, other-device confirmation, premium purchase and registration states](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1_authorization_state.html) are explicitly unsupported. Unknown states also stop the session. Resolve the issue before deliberately restarting. Never cycle accounts to avoid restrictions.

## Native setup and Docker

Build the `tdjson` shared target from a reviewed TDLib 1.8.72 source revision using the [upstream build guide](https://tdlib.github.io/td/build.html). Record the commit and binary digest. Use a matching libc, OpenSSL, zlib and C++ runtime where dynamically linked. Check Linux dependencies with `ldd` in the target environment. For Windows use the corresponding tdjson DLL and matching runtime dependencies. JNA also needs permission to load its dispatch library.

Default Compose and Dockerfile behavior is unchanged. The optional [Compose override](../compose.tdlib.yaml) enables TDLib and maps the three host paths above into the container. Pre-create them. UID/GID 10001 must be able to read the native library and key and own the session directory. The library and key mount read-only. The session bind mount persists across replacements. Use the same paths for provisioning and subsequent runs.

With the database running, the bot stopped and the image built, use a private terminal:

```sh
docker compose -f compose.yaml -f compose.tdlib.yaml run --rm --no-deps -e TDLIB_INTERACTIVE=true bot
# After readiness and graceful shutdown of the foreground process
docker compose -f compose.yaml -f compose.tdlib.yaml up -d bot
```

The foreground process runs the normal application. Do not run another bot instance concurrently. Omit the override and recreate the bot service to disable the integration. Docker must be able to mount all configured paths before the JVM can start. Missing bind sources fail at the Docker layer.

## Verification

Java 21 compilation and repository-wide Spotless check passed. Both Compose configurations passed `docker compose config -q`. No container deployment or Windows test was performed.

The focused suite passed **17 of 17** with the optional native check enabled. Mocked cases cover prompts, repeated updates, rejected codes, incompatible libraries, unsupported states, bot accounts, revocation, restored readiness, bounded queues, timeouts, out-of-order responses and shutdown. The real Linux x86-64 smoke test loaded the shared library, created a client, queried its version and observed closure without supplying credentials. For this test only, the shared object was extracted under /tmp from the [tdjson 1.8.72 Linux wheel](https://pypi.org/project/tdjson/1.8.72/), SHA-256 of the shared object `6510bde59b3353c509af00a325fc3a49d2d4b83ea72c5bbda42afddee55f2b59`. No binary is distributed with the application.

To repeat the check with a trusted library:

```sh
mvn -B -Dtest=TdLibClientTest -Dtdlib.smoke.library=/absolute/path/libtdjson.so test spotless:check
```

No operator credentials were supplied. Live phone authentication, two-factor authentication and persistent session restoration with Telegram remain unverified.

The full offline Java 21 regression run (`mvn -o -B test`) failed with **75 total, 72 passed, 2 failed, 0 errors and 1 skipped**. The skip was the opt-in native test, which passed separately. Both failures match the [Phase 11.0 baseline](phase-11.0-group-search-design.md):

- `IndependentFeatureRoutingTest.routesLegacyChatCallbacksAndRejectsMalformedOrOversizedCallbacks` line 159
- `MasterBotTest.sameTelegramUserHasIsolatedStateHistoryPreferencesAndUpdateIds` line 476

Both concern the existing chat cancellation hook. Routing changes are outside Phase 11.1.
