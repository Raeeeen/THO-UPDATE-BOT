# Yiren Zhixia News Translator

A Java 17 Discord bot that checks the official [Yiren Zhixia news page](https://yirenzhixia.qq.com/web202611/news.html), translates the newest article into English with Gemini, and posts it to a selected text channel in each configured Discord server.

## Features

- Local mode polls on a schedule every 5 minutes by default.
- GitHub Actions can run the bot as a one-shot check every 5 minutes.
- `/selectchannel` stores a separate announcement channel for each Discord server the bot is in.
- Only the newest card is checked; the bot does not backfill older cards.
- Article images are sent to Gemini for OCR and translation. Discord posts use embeds with spaced paragraphs, images, detected video links, and a translated headline.
- Exact announcement date-times are converted to Discord timestamps. The source time is assumed to be Asia/Shanghai; Discord displays it in each reader's local timezone.
- Gemini is only called when the latest item's ID or cover-image URL changes. The deduplication state is saved only after translation and Discord posting succeed, so failed runs retry later.

## Requirements

- Java 17 or newer
- Apache Maven
- A Discord bot and a Gemini API key

## Configure

Copy `.env.example` to `.env`, then fill in the credentials:

| Variable | Required | Description |
| --- | --- | --- |
| `DISCORD_BOT_TOKEN` | Yes | Bot token from Discord Developer Portal -> Bot. |
| `DISCORD_CHANNEL_ID` | No | Optional legacy single-server fallback. Usually leave blank and use `/selectchannel` locally or `DISCORD_CHANNEL_MAP` in Actions. |
| `DISCORD_CHANNEL_MAP` | For multi-server GitHub Actions | Semicolon-separated server/channel pairs: `guildId=channelId;guildId=channelId`. |
| `GEMINI_API_KEY` | Yes | Gemini API key. |
| `GEMINI_MODELS` | No | Ordered fallback list; defaults to `gemini-helium,gemini-4-hydrogen,gemini-3.5-flash-lite`. |
| `NEWS_TARGET_LANGUAGE` | No | Translation language; defaults to `English`. |
| `NEWS_POLL_MINUTES` | No | Local scheduled polling interval; defaults to `5`. |
| `NEWS_POST_LATEST_ON_START` | No | Posts the current latest item when no prior local state exists; defaults to `true`. |
| `NEWS_TAG_IDS` | No | News categories to poll; defaults to the site's four latest-feed categories. |
| `NEWS_STATE_FILE` | No | `state.properties` path for per-server `/selectchannel` selections; defaults to `state.properties`. |
| `STATE_FILE` | No | Deduplication file; defaults to `.state/last_seen.txt`. |

The bot needs **View Channel** and **Send Messages** permissions in each destination. After starting locally, use `/selectchannel channel:#your-channel` in every server where you want announcements; each server's selection is saved separately. The command is restricted to members with **Manage Server** permission. No message-content intent is needed.

## Run locally

From the project folder, build and start the scheduled bot:

```powershell
mvn -DskipTests package
java -jar .\target\news-translator-bot-1.0.0.jar
```

For a one-time check that exits afterward, run:

```powershell
java -jar .\target\news-translator-bot-1.0.0.jar --once
```

The default mode keeps polling until you stop it with **Ctrl+C**. If Maven is not on `PATH`, invoke `mvn.cmd` from your Maven `bin` directory. Make sure `JAVA_HOME` points to the root of a JDK 17 installation (not its `bin` directory).

## Deploy to Render Free

The bot runs as a **Web Service**. It starts a lightweight HTTP server on Render's `PORT`; `GET` and `HEAD` requests to `/` and `/health` return `200 ok`. The Blueprint uses `/health` as its health check. See [`render.yaml`](render.yaml) and [`Dockerfile`](Dockerfile).

1. Push the project to a GitHub repository.
2. In Render, create a **Blueprint** and connect that repository.
3. Provide `DISCORD_BOT_TOKEN`, `GEMINI_API_KEY`, and `DISCORD_CHANNEL_MAP` when Render prompts for their values.
4. In `DISCORD_CHANNEL_MAP`, enter one `guildId=channelId` pair per server, separated by semicolons, for example `guildId1=channelId1;guildId2=channelId2`.
5. Wait for the service to start, then use `/selectchannel channel:#your-channel` in each server. Runtime selections override the environment map while the service is running.

Render Free has no persistent disk. At startup, if `/data` is missing or not writable, the bot falls back to `.state/` (then `/tmp/yrzx-newsbot/`). Those fallback files are ephemeral. `DISCORD_CHANNEL_MAP` is reloaded from Render's environment after restarts, so configured server routes do not disappear; runtime-only `/selectchannel` changes can be lost on a restart unless they are also present in the map. The last-seen state can also reset, which may cause the current latest item to be posted again after a restart.

Render Free services spin down after 15 minutes without inbound traffic. To reduce spin-down, create an UptimeRobot **HTTP(s)** monitor for `https://<your-render-service>.onrender.com/health` with a **5-minute** interval. This uses roughly 720 hours in a 30-day month, nearly all of Render's 750 included Free instance hours, and does not make the filesystem persistent. The service can still restart or be suspended if the workspace reaches its usage limit.

If you deploy the Render service, disable the scheduled GitHub Actions workflow below to avoid duplicate announcements.

## GitHub Actions

[`.github/workflows/newsbot.yml`](.github/workflows/newsbot.yml) runs `--once` on a five-minute cron and supports manual runs from **Actions -> News bot poll -> Run workflow**. Push the workflow to the repository's default branch to enable the schedule.

Add these repository secrets at **Settings -> Secrets and variables -> Actions -> New repository secret**:

- `DISCORD_BOT_TOKEN`
- `GEMINI_API_KEY`

For announcements in multiple servers, add a repository variable at **Settings -> Secrets and variables -> Actions -> Variables -> New repository variable**:

- Name: `DISCORD_CHANNEL_MAP`
- Value: `guildId=channelId;guildId=channelId` (replace each placeholder with the IDs for every server/channel pair)

Enable Discord Developer Mode to copy a server ID by right-clicking the server icon and a channel ID by right-clicking the channel. Channel IDs are not secret, so the map can be a repository variable. The optional legacy `DISCORD_CHANNEL_ID` secret still works for a single server.

The workflow maps the bot token and Gemini key from `secrets.*`; no credential values are hardcoded in the workflow. One-shot Actions runs cannot receive `/selectchannel` interactions, so configure `DISCORD_CHANNEL_MAP` there instead of relying on a local selection. The workflow sets `STATE_FILE=.state/last_seen.txt` and `NEWS_STATE_FILE=.state/bot_state.properties`, then restores/saves `.state` with the Actions cache. If the cache is evicted, the first run without deduplication state may post the current latest item again.

## Keep credentials private

Do not share or commit `.env`. It is ignored by `.gitignore`; `.env.example` contains blank placeholders only. If credential values were ever committed, remove them from tracking and rotate those credentials.
