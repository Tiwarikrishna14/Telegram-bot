# Phase 11.8.0 · Attended Telegram voice call

**Live verification is pending.** The operator command implements a one-to-one call from a regular Telegram account. The local media test exercises two native peers. Only a recipient can confirm a real incoming call and audible playback.

## Architecture and compatibility

The [operator](../src/main/java/com/smartai/telegrambot/feature/calling/CallOperator.java) runs the packaged application in a separate JVM using PropertiesLauncher. It starts one existing [TDLib client](../src/main/java/com/smartai/telegrambot/feature/groupsearch/tdlib/TdLibClient.java) with a dedicated encrypted directory and lock. It never boots Spring, the bot dispatcher or the Group Search client. Normal application startup does not register or initialize calling. No new endpoint, database migration, reminder, automatic retry or paid service is involved.

The existing binding uses JNA 5.13.0 and TDLib 1.8.72's [JSON C interface](https://core.telegram.org/tdlib/docs/td__json__client_8h.html). The Java TdApi operations below use equivalent JSON names. One receiver handles authorization, request correlation, timeouts, flood waits and updates. The operator gets the authenticated regular user's ID through getMe. The interactive authorize and identity commands accept phone, code and two-step password through hidden terminal prompts. Close preserves the session. There is no generated Java JNI client or second native build in Maven.

1. Resolve searchPublicChat, verify the private chat, active username, regular user and numeric ID, then require [call permissions](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1user_full_info.html). Require explicit terminal approval and a fresh inbound private consent message from that identity.
2. Issue [createCall](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1create_call.html) with video off and [callProtocol](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1call_protocol.html) from the loaded engine. Correlate [updateCall](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1update_call.html) by outgoing user and call ID. Pending receipt is delivery evidence. Exchanging keys or ready indicates an answer.
3. [Telegram separates signaling and WebRTC transport](https://core.telegram.org/api/end-to-end/video-calls). TDLib performs key exchange. At [callStateReady](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1call_state_ready.html), hand the negotiated key to NTgCalls through ntg_skip_exchange, intersect protocol versions and pass WebRTC servers, reflector tags, custom parameters and Telegram's P2P permission. Forward [incoming signaling](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1update_new_call_signaling_data.html) and [outgoing signaling](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1send_call_signaling_data.html) through bounded queues. No live receive recording or microphone input is installed.
4. Play a temporary five-second 48 kHz mono signed 16-bit little-endian PCM file with three rising tones. After the file ends, allow one second for playout. [Discard](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1discard_call.html) on local completion, timeout or failure. Stop and destroy the native peer, delete the file and close TDLib. Remote [discard reasons](https://core.telegram.org/tdlib/docs/classtd_1_1td__api_1_1call_state_discarded.html) distinguish decline, missed, disconnect and hangup. TDLib error 4005000 also indicates an unanswered call. Local TIMEOUT alone cannot establish why the recipient did not answer.

### Media engine and licensing

[NTgCalls 3.0.7](https://github.com/pytgcalls/ntgcalls/releases/tag/v3.0.7) is a third-party implementation with a maintained Linux shared-library release and a C ABI. This avoids building a custom Java bridge to Telegram's C++ stack. [Official tgcalls](https://github.com/TelegramMessenger/tgcalls/blob/4f025c69cf3001c7bfac995264b9bba29c26612c/tgcalls/v2/InstanceV2Impl.cpp#L2412-L2424) supports layer 92 and versions 7, 8, 9, 12 and 13. The pinned engine reported layer 92, UDP P2P and reflectors, and versions 8.0.0, 9.0.0, 12.0.0 and 13.0.0. Two native peers carried audio at 13.0.0 locally. Unsupported peer versions fail closed. Recheck the header, structure layout, native smoke and live interoperability before upgrades.

TDLib uses the [Boost Software License 1.0](https://github.com/tdlib/td/blob/master/LICENSE_1_0.txt). [JNA](https://github.com/java-native-access/jna/blob/5.13.0/LICENSE) offers Apache 2.0 or LGPL 2.1+. [NTgCalls](https://github.com/pytgcalls/ntgcalls/blob/v3.0.7/LICENSE) uses LGPL v3. Preserve its [third-party notices](https://github.com/pytgcalls/ntgcalls/blob/v3.0.7/THIRD_PARTY_NOTICES.md) including WebRTC, Opus and FFmpeg and review source and relinking obligations before redistribution. The libraries are separately supplied and dynamically loaded. Linux x86-64 with glibc, libstdc++, libgcc, libm, pthread, dl, rt, resolv and zlib was tested. No sound card or external audio process is required.

## Setup

Use Java 21, Bash and a private terminal without tracing or recording. From the repository root, supply the [Phase 11.1 tdjson binary](phase-11.1-tdlib-report.md) under .tdlib. Download the pinned media archive and verify both binaries before loading. None are committed.

```bash
(
  set -eu
  dir=.tdlib/voice-3.0.7
  mkdir -p "$dir"
  curl -fL https://github.com/pytgcalls/ntgcalls/releases/download/v3.0.7/ntgcalls.linux-x86_64-shared_libs.zip -o "$dir/ntg.zip"
  echo "817bf6e070d96117ed3d9e96f61be1f922e699104ed9ab47a59e3b22dc1d2d6a  $dir/ntg.zip" | sha256sum -c -
  unzip -jo "$dir/ntg.zip" lib/libntgcalls.so LICENSE THIRD_PARTY_NOTICES.md -d "$dir"
  echo "8e56eb9c49af9d73202ceb954db4cf642f8a0ae5cca70f016237c2b227edcf56  $dir/libntgcalls.so" | sha256sum -c -
  echo '6510bde59b3353c509af00a325fc3a49d2d4b83ea72c5bbda42afddee55f2b59  .tdlib/libtdjson.so' | sha256sum -c -
  mvn -B -Dtdlib.smoke.library="$PWD/.tdlib/libtdjson.so" verify
  scripts/telegram-call smoke
)
```

Use a dedicated account and a fresh directory outside the repository. Never copy Group Search files or share its account or key. Use your own [Telegram application credentials](https://core.telegram.org/api/obtaining_api_id). Keep the same private files for subsequent runs. The account and recipient IDs are positive Telegram user IDs. Do not paste credentials, IDs, challenge text or session files into tickets or chat.

```bash
export CALL_HOME="$HOME/.local/share/telegram-call-poc"
scripts/telegram-call setup
```

Setup creates a private directory, generates a 32-byte key once, prompts for the API hash without echo, runs authorize, closes TDLib and runs check in another process. It refuses to generate a replacement key for a preexisting session. The secret files session.key and api-hash must be mode 600 and CALL_HOME must be 700. If an older invocation reported NoSuchFileException, verify the intended CALL_HOME in the same shell before setup. Keep the original key with its session.

If the caller ID is unknown and private files are present, run `scripts/telegram-call identity` in the same terminal. It opens or authorizes the dedicated session and displays only the signed-in Telegram user ID for local use. Check the identity privately before pinning it. This mode never resolves a recipient or dials. Never substitute phone numbers for user IDs. Use `unset CALL_ACCOUNT_ID CALL_RECIPIENT_ID` to clear incorrect shell values. Keep the jar unchanged during an operator run.

The script prompts for missing IDs and username on the terminal. To reuse those values across commands or pass them to Docker, set them in the same private shell.

```bash
read -rsp 'Telegram API ID: ' CALL_API_ID; echo
read -rsp 'Caller Telegram user ID: ' CALL_ACCOUNT_ID; echo
read -rsp 'Recipient Telegram user ID: ' CALL_RECIPIENT_ID; echo
read -rsp 'Recipient username without @: ' CALL_RECIPIENT_USERNAME; echo
export CALL_API_ID CALL_ACCOUNT_ID CALL_RECIPIENT_ID CALL_RECIPIENT_USERNAME
scripts/telegram-call check
```

Expect an account match in both setup processes and a recipient permission check in the second without another login. If the account differs, authorization is unsupported, privacy blocks calls or Telegram imposes a [rate limit](https://core.telegram.org/api/errors), stop. Keep the session private and follow [Telegram's API terms](https://core.telegram.org/api/terms).

## Attended verification

Only after both people approve a single attempt, run the following in the same private terminal.

```bash
CALL_ENABLED=true CALL_TIMEOUT_SECONDS=45 scripts/telegram-call call
```

Verify the displayed recipient, type the exact approval shown and convey the challenge privately to the recipient. The recipient must send that exact text directly to the caller within 120 seconds. This triggers one call. Do not forward it. Wait for a fresh decision and new challenge for every subsequent case. There is one process lock per session, a persistent 60-second minimum between starts and a longer wait when applicable. No redial is scheduled.

* Have the recipient independently confirm the incoming call screen and ringing before answering. Record only pass/fail. Ask what was audible after answering. Expect three separate rising tones at 440, 550 and 660 Hz. Neither ready, transport connection nor AUDIO_SOURCE_ENDED proves audibility.
* With separate approvals, have the recipient decline one attempt and let another ring unanswered. Expect DECLINED and UNANSWERED if the server supplies those outcomes. Use up to 120 seconds for the latter.
* With separate approval set CALL_TIMEOUT_SECONDS to 10 and leave the call pending. Verify TIMEOUT, discard acknowledgement and disappearance of the call on the device. The default is 45 seconds and the range is 10–120. Test graceful interruption separately only with approval.
* If the network, process or native library fails, check both devices and end any remaining call manually. Discard requires a known call ID and working authorized connection. The timer includes createCall, but blocking native operations, Telegram responses and cleanup can extend elapsed time. SIGKILL cannot run cleanup.

## Docker

The standalone [operator profile](../compose.call.yaml) leaves existing Compose files unchanged. It mounts the packaged jar and shared objects read-only, uses a writable private bind for the persistent session and a temporary executable /tmp for JNA. Use the same private shell variables as above. Allow outbound Telegram data center connectivity and the negotiated UDP or relay paths. No inbound application port is published.

```bash
docker build -t telegram-bot-bot:latest .
export CALL_UID=$(id -u) CALL_GID=$(id -g)
operator=(docker compose --env-file /dev/null -p call-poc -f compose.call.yaml --profile operator)
"${operator[@]}" config -q
"${operator[@]}" run --rm --no-deps call smoke
"${operator[@]}" run --rm --no-deps call authorize
"${operator[@]}" run --rm --no-deps call check
```

Only for a newly approved attended call, use `"${operator[@]}" run --rm --no-deps -e CALL_ENABLED=true call call`. The same terminal and inbound consent checks apply. Never start host and container operators against the same session concurrently.

## Verification results

| Check | Status | Evidence or remaining blocker |
|---|---|---|
| Java 21 build, Spotless and regression suite | PASS | Maven verify and the final test rerun passed all 138 tests with zero skips, including bot and Group Search regressions. Spotless checked 89 Java files |
| Simulated call handling | PASS | Consent, identity and privacy rejection, answer, relay-only negotiation, signaling, decline, server timeout, local timeout, hangup and cleanup tested with mocks |
| Linux Java 21 native loading | PASS | TDLib 1.8.72 and NTgCalls 3.0.7 loaded on host and in the existing Temurin 21.0.13.1 image |
| Offline playback and peer cleanup | PASS | 11 consecutive host runs and 4 Docker runs each received more than 20 non-silent synthetic frames, reached EOF and exited with status 0 |
| Compose and storage | PASS | Existing Compose, Group Search override and operator configuration validated. A scratch file survived replacement of the operator container |
| Network | PASS | Container HTTPS to core.telegram.org returned 200. This covers HTTPS only |
| Initial private invocation | FAIL | Operator reported NoSuchFileException. Added setup and explicit path checks |
| Private setup retry | FAIL | Operator reached the login code prompt, then reported a logging class loading failure and a caller ID mismatch. The current jar contains FilterReply and passed a packaged offline warning check. Added private identity lookup |
| Live account authorization and restored session | BLOCKED | Awaiting private operator results across two processes |
| Live recipient resolution and privacy | BLOCKED | Awaiting confirmation of the pinned identity and permissions |
| Real incoming call, ringing and answer | NOT_RUN | No confirmed attended attempt |
| Audible playback over Telegram | NOT_RUN | Requires recipient confirmation independent of local playback |
| Live decline, missed call, timeout, shutdown and cleanup | NOT_RUN | Separate attended approvals and observations required |
| Production MTProto and media connectivity | BLOCKED | HTTPS and local media cannot establish access to the actual signaling and relay paths |

An earlier offline run crashed after receiving audio. The fault address matched the media library’s BoringSSL thread-local destructor after unload. The Linux binding now uses RTLD_NODELETE so the launcher thread can finish cleanup safely. The operator still stops streams and destroys both handles. Require a zero exit code in addition to the playback message.

The live proof of concept remains incomplete until those checks are performed. No scheduling or later phase is included.
