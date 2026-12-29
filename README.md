# Yiren Zhixia latest-news translation bot

This Java bot checks the official [Yiren Zhixia news page](https://yirenzhixia.qq.com/web202611/news.html) and posts the newest card to one Discord channel. It translates the article into English by default and sends article images to Gemini so image-only announcement text is transcribed and translated too. Posts use Discord embeds with a linked translated headline, spaced paragraph/list/bold formatting, article images, and detected video/media links. For video-only articles, the card thumbnail is shown with the video link above it. Very long translations are split across continuation embeds. Exact announcement date-times are rendered as Discord timestamps, interpreted as Asia/Shanghai source time and displayed to each reader in their local time.

It only processes the **top/latest item**; it does not backfill the older cards. The last processed news ID is saved in `state.properties` so the same item is not posted again after a restart.

## Configure

Edit `.env` and fill in:

- `DISCORD_BOT_TOKEN`: the bot token from Discord Developer Portal → **Bot**.
- `DISCORD_CHANNEL_ID`: optional. Leave this blank if you want to choose the channel with `/selectchannel` in Discord.
- `GEMINI_API_KEY`: a Gemini API key from Google AI Studio.

`GEMINI_MODELS` is the ordered fallback list. The bot tries `gemini-helium`, then `gemini-4-hydrogen`, then `gemini-3.5-flash-lite` when a model is unavailable or overloaded. Set `NEWS_TARGET_LANGUAGE` to another language if needed. `NEWS_POST_LATEST_ON_START=true` posts the current newest item once when there is no saved state yet; set it to `false` to use the current item as a baseline and wait for the next new card. `NEWS_POLL_MINUTES` controls how often the page is checked.

Invite the Discord bot to your server with **View Channel** and **Send Messages** permissions. Once the bot is running, use `/selectchannel` and choose the target text channel; only members with **Manage Server** permission can change the destination. The command acknowledges privately, and your selection is saved in `state.properties` so it survives restarts. No message-content intent is needed.

## Run

Requirements: Java 17+ and Maven.

```powershell
mvn package
java -jar target/news-translator-bot-1.0.0.jar
```

Keep the process running (for example, in a terminal or on a small server) for scheduled polling. Do not share or commit `.env`.

## GitHub Actions (one-shot poll every five minutes)

The workflow at `.github/workflows/newsbot.yml` runs `java -jar ... --once` on a five-minute schedule and can also be started manually with **Actions → News bot poll → Run workflow**. It restores and saves `.state/last_seen.txt` through the Actions cache, so a failed translation or Discord post does not advance the stored item and will be retried by a later run.

Add these repository secrets under **Settings → Secrets and variables → Actions → New repository secret**:

- `DISCORD_BOT_TOKEN`
- `DISCORD_CHANNEL_ID`
- `GEMINI_API_KEY`

The channel ID is needed in Actions because the workflow cannot use a channel selection stored only on your local machine. The workflow maps credentials from GitHub's `secrets.*` context and does not hardcode secret values. `.env` remains ignored by Git; if it was committed in the past, remove it from tracking and rotate those credentials.
