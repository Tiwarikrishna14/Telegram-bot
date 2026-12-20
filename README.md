# Multi-bot Telegram application

One Java 21 and Spring Boot process runs a Master Bot and independently configured
managed bots. PostgreSQL stores bot settings, encrypted credentials, feature
assignments and private conversations. Run one application instance per bot set.
Polling workers and rate limits are process-local.

## Quick start

Install Docker with Compose. Create the master with the official @BotFather and
obtain the owner's numeric Telegram user ID. For a new installation, run

```sh
umask 077
cp -n .env.example .env
```

Edit `.env` before validating the configuration. Keep it private. Use separate,
random values for the database password, encryption key, webhook secret and owner
key. Never replace the encryption key of an existing database during setup.

| Variable | Purpose |
| --- | --- |
| `POSTGRES_PASSWORD` | Required by Compose. Use a strong random password. |
| `BOT_ENCRYPTION_KEY` | Required for the database profile. Generate once with `openssl rand -base64 32` and back it up separately. |
| `TELEGRAM_BOT_TOKEN` | Master BotFather token for bootstrap. Existing registered bots can start from encrypted rows. |
| `TELEGRAM_BOT_OWNER_ID` | Active owner's numeric ID. Set with the master token to persist the master and owner on first startup. |
| `TELEGRAM_BOT_MODE` | Use `POLLING` or `WEBHOOK` for the configured bot. Compose defaults to polling. Existing rows retain their saved mode. |
| `TELEGRAM_WEBHOOK_URL` | Public HTTPS URL ending in `/api/telegram/webhook` for webhook delivery. Managed bots append their internal ID. |
| `TELEGRAM_WEBHOOK_SECRET_TOKEN` | Master webhook secret, 8–256 letters, digits, underscores or hyphens. Use `openssl rand -hex 32`. Managed secrets are generated individually. |
| `BOT_REGISTRATION_KEYS` | Comma-separated `telegramUserId:sha256HexDigest` pairs for active owners. Blank disables registration and the HTTPS editor. |
| `BOT_REGISTRATION_URL` | Public HTTPS URL ending in `/api/bots/registrations/new`. Defaults to the webhook origin when configured. |
| `SERVER_FORWARD_HEADERS_STRATEGY` | Defaults to `none`. Set to `framework` only behind a trusted TLS proxy as described below. |
| `BOT_BIND_ADDRESS` | Compose HTTP bind address, default `127.0.0.1`. |

Generate a separate owner key with `openssl rand -hex 32`. Keep the original
in a password manager. Hash that exact string without an extra newline, for
example with `printf '%s' "$OWNER_KEY" | sha256sum`. Put only the lowercase
digest after the owner's ID in `BOT_REGISTRATION_KEYS`. The owner enters the
original key in the form. Rotate any exposed key and recreate the bot container.

```sh
docker compose config --quiet
docker compose up -d --build
docker compose logs --tail 60 bot
```

Compose enables the `database` profile and starts PostgreSQL 16. Local database
clients use host `127.0.0.1`, port `5432`, database and username `telegram`, and
`POSTGRES_PASSWORD`. Use `docker compose down` to stop while retaining the volume.

## HTTPS and registration

Polling needs no public inbound port. Registration and editing require HTTPS
even for polling bots. Use direct TLS or route `/api/bots/registrations/**` and
`/api/telegram/webhook/**` through a trusted TLS proxy to port 8080. Include
the bare webhook path. The proxy must strip incoming forwarding headers, set
the actual forwarded scheme and prevent direct untrusted access to the backend.
Only then enable `SERVER_FORWARD_HEADERS_STRATEGY=framework`. Keep request
bodies, authorization headers and Telegram request URLs out of logs.

1. Send `/start` to the Master Bot in a private chat. Select **Add New Bot**.
2. Create the managed bot with @BotFather. Select defaults or copy enabled
   features from an active managed bot you own.
3. Open **Register securely**. Enter the original owner key and new token.
   Telegram bot chats are not end-to-end encrypted. Never paste credentials there.
4. Choose `WEBHOOK` or `LONG_POLLING`. Confirm replacement of an existing
   webhook only after checking its owner. A changed webhook needs fresh approval.
5. Open the result link and send `/start`. Use **My Bots → Modify Bot** for
   Telegram profile fields, commands, preferences, transport and token rotation.
   A replacement token must identify the same bot. Usernames stay unchanged.

Registration verifies the token with `getMe`, commits a pending record, then
configures Telegram and activates the runtime. Retry failed requests with the
same bot. Interrupted pending registrations expire after ten minutes. Telegram
changes cannot be rolled back by PostgreSQL. If an edit reports a sync failure,
reload the saved settings and retry. Restart the managed bot to republish commands.

## Behavior and retention

- Managed keyboards follow enabled features in deterministic order. Use
  `/start`, `/menu`, `/back` or `/cancel` to navigate. Old buttons still pass
  through authorization. Clients receive updated keyboards on subsequent replies.
- Conversations save incoming private text, captions and Telegram photo/document
  metadata. Use `/newchat`, `/history`, `/clear`, `/delete` and `/language es`.
  Clearing and deleting require confirmation. Disabling a feature keeps history.
- **Stop** allows **Start**. **Disable** requires **Enable**. **Restart** reconnects
  with saved credentials. Confirmed removal deletes local registration, credentials,
  settings, assignments and update receipts only for stopped, disabled or failed
  bots without users. Disable bots with user records to retain their data.
  Use BotFather to revoke a Telegram token.
- Telegram calls are spaced per bot. Short flood delays are honored inline.
  Long cooldowns are reported. Polling stops on permanent errors or three
  consecutive failed fetches. Correct the cause and use **Start** to recover.
- Update receipts are claimed before dispatch. A failed handler may need manual
  recovery. Receipts have no automatic expiry. Pending one-step replies and
  management confirmations are in memory and expire at restart.

## Database and verification

Back up PostgreSQL and the encryption key before upgrading. Flyway applies only
pending versioned migrations at startup. Hibernate validates the schema. V1–V3
create tenant tables, timestamps and keyboard preferences. V4–V5 add registration
state, optimistic locking and profile settings. V6 adds conversations, messages
and update receipts. V7 distinguishes stopped and disabled bots.
V8 requires a stored secret for new or updated active webhook bots. It preserves
legacy rows with missing secrets and warns if validation needs to be completed.
For a managed bot, save webhook mode again in the editor. For the configured
master, supply its verified token, matching owner, webhook mode and secret.
After repairing affected rows run
`ALTER TABLE bots VALIDATE CONSTRAINT active_webhook_requires_secret`.
Never edit applied migrations or baseline an unrelated legacy database.

For local development use Java 21 and Maven. Export the environment variables
in the application process or configure them in the IDE. Set
`SPRING_PROFILES_ACTIVE=database` for PostgreSQL. Override `SPRING_DATASOURCE_URL`,
`SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD` for an external
database. Without this profile the legacy bot runs without persisted management.
Avoid starting a second poller against the same Telegram account.

```sh
mvn -B spotless:apply
mvn -B verify
mvn spring-boot:run
```

Tests use temporary PostgreSQL instances and mocked Telegram responses.
Run Maven as a non-root user with permission to start local PostgreSQL.
