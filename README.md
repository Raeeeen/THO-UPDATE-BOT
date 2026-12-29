# Yiren Zhixia News Translator

A Java 17 Discord bot that checks the official [Yiren Zhixia news page](https://yirenzhixia.qq.com/web202611/news.html), translates the newest article into English with Gemini, and posts it to a selected Discord text channel.

## Features

- Local mode polls on a schedule every 5 minutes by default.
- GitHub Actions can run the bot as a one-shot check every 5 minutes.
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
| `DISCORD_CHANNEL_ID` | For GitHub Actions | Target text channel ID. Locally, leave blank and choose a channel with `/selectchannel`. |
| `GEMINI_API_KEY` | Yes | Gemini API key. |
| `GEMINI_MODELS` | No | Ordered fallback list; defaults to `gemini-helium,gemini-4-hydrogen,gemini-3.5-flash-lite`. |
| `NEWS_TARGET_LANGUAGE` | No | Translation language; defaults to `English`. |
| `NEWS_POLL_MINUTES` | No | Local scheduled polling interval; defaults to `5`. |
| `NEWS_POST_LATEST_ON_START` | No | Posts the current latest item when no prior local state exists; defaults to `true`. |
| `NEWS_TAG_IDS` | No | News categories to poll; defaults to the site's four latest-feed categories. |
| `NEWS_STATE_FILE` | No | `state.properties` path for the locally selected channel; defaults to `state.properties`. |
| `STATE_FILE` | No | Deduplication file; defaults to `.state/last_seen.txt`. |

The bot needs **View Channel** and **Send Messages** permissions. After starting locally, use `/selectchannel channel:#your-channel`; the command is restricted to members with **Manage Server** permission. No message-content intent is needed.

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

## GitHub Actions

[`.github/workflows/newsbot.yml`](.github/workflows/newsbot.yml) runs `--once` on a five-minute cron and supports manual runs from **Actions -> News bot poll -> Run workflow**. Push the workflow to the repository's default branch to enable the schedule.

Add these repository secrets at **Settings -> Secrets and variables -> Actions -> New repository secret**:

- `DISCORD_BOT_TOKEN`
- `DISCORD_CHANNEL_ID`
- `GEMINI_API_KEY`

The workflow maps these values from `secrets.*`; no credential values are hardcoded in the workflow. `DISCORD_CHANNEL_ID` is required in Actions because the workflow cannot use a channel selection saved on your local machine. The workflow sets `STATE_FILE=.state/last_seen.txt` and restores/saves `.state` with the GitHub Actions cache. If the cache is ever evicted, the first run without state may post the current latest item again.

## Keep credentials private

Do not share or commit `.env`. It is ignored by `.gitignore`; `.env.example` contains blank placeholders only. If credential values were ever committed, remove them from tracking and rotate those credentials.