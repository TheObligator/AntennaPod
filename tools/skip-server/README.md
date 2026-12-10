# AntennaPod Skip Server (macOS / Apple Silicon)

Lightweight single-worker FIFO server that transcribes downloaded podcast episodes locally with `mlx-whisper` (`whisper-large-v3-turbo`) and detects ad/sponsor skip segments via OpenAI (`gpt-6-luna`) or Gemini (`gemini-2.5-flash-lite`).

## 1. Prerequisites
- macOS on Apple Silicon (M1/M2/M3/M4)
- `ffmpeg` (`brew install ffmpeg`)
- Python 3.10+ (`brew install python@3.12`)

## 2. Install
```bash
python3 -m venv tools/skip-server/.venv
tools/skip-server/.venv/bin/pip install -r tools/skip-server/requirements.txt
cp tools/skip-server/.env.example tools/skip-server/.env
```

Choose your LLM provider in `tools/skip-server/.env`:
- `LLM_PROVIDER=openai` (`OPENAI_MODEL=gpt-6-luna`, `OPENAI_REASONING_EFFORT=low`)
- or `LLM_PROVIDER=gemini` (`GEMINI_MODEL=gemini-2.5-flash-lite`)

## 3. Store Secrets in macOS Keychain (No Plaintext Keys on Disk)
Generate a random Bearer token (e.g. `openssl rand -hex 32`) and store your token + LLM API key directly in macOS Keychain:

```bash
chmod +x tools/skip-server/store_secrets.sh
./tools/skip-server/store_secrets.sh
```

Keys stored:
- `antennapod-skip-server-bearer-token`
- `antennapod-skip-server-openai-api-key`
- `antennapod-skip-server-gemini-api-key`

(If you prefer, you can also put `SKIP_SERVER_TOKEN`, `OPENAI_API_KEY`, or `GEMINI_API_KEY` in `tools/skip-server/.env`.)

## 4. Run
```bash
tools/skip-server/.venv/bin/python tools/skip-server/app.py
```

For always-on startup on your Mac Studio, copy `com.antennapod.skipserver.plist.example` to `~/Library/LaunchAgents/com.antennapod.skipserver.plist`, update paths, and run:
```bash
launchctl load ~/Library/LaunchAgents/com.antennapod.skipserver.plist
```

## 5. Expose via Cloudflare Tunnel (`skips.commandquest.app`)
```bash
brew install cloudflared
cloudflared tunnel login
cloudflared tunnel create antennapod-skips
cloudflared tunnel route dns antennapod-skips skips.commandquest.app
cloudflared tunnel run --url http://127.0.0.1:8788 antennapod-skips
```

Then in AntennaPod: **Settings → Playback → AI ad skipping → Configure skip server**, enter `https://skips.commandquest.app` and your Bearer token, and tap **Test**.
