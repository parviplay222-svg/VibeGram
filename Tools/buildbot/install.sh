#!/usr/bin/env bash
# Installs the VibeGram build bot on this server (Ubuntu/Debian, root).
#   VGBOT_TOKEN=<bot token> VGBOT_OWNER=<your Telegram id> bash install.sh
# optional: VGBOT_GITHUB_TOKEN=<GitHub token> (or send /github <token> to the bot later), VGBOT_GITHUB_REPO=VibeGram
# Never commit a real token to the repository.
set -euo pipefail

TOKEN="${VGBOT_TOKEN:?нужен VGBOT_TOKEN}"
OWNER="${VGBOT_OWNER:?нужен VGBOT_OWNER}"
REPO="${VGBOT_REPO:-/root/VibeGram}"
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BOT_SRC="${VGBOT_BOT_PY:-$HERE/bot.py}"

say() { printf '\n==> %s\n' "$*"; }
die() { printf '\nОшибка: %s\n' "$*" >&2; exit 1; }
[[ $EUID -eq 0 ]] || die "запусти от root"
[[ -f "$BOT_SRC" ]] || die "нет $BOT_SRC"

mkdir -p /root/.vibegram /etc/vgbot /opt/vgbot /var/lib/vgbot/work

# ---------------------------------------------------------------- API keys (the same as for the build)
API_FILE=/root/.vibegram/api.env
VIBE_API_ID=""; VIBE_API_HASH=""
if [[ -f "$API_FILE" ]]; then source "$API_FILE"; fi
if [[ ! "$VIBE_API_ID" =~ ^[1-9][0-9]*$ || ! "$VIBE_API_HASH" =~ ^[0-9a-fA-F]{32}$ ]]; then
  say "Ключи Telegram API (те же, что для сборки: my.telegram.org → API development tools)"
  while [[ ! "$VIBE_API_ID" =~ ^[1-9][0-9]*$ ]]; do read -rp 'api_id: ' VIBE_API_ID </dev/tty; done
  while [[ ! "$VIBE_API_HASH" =~ ^[0-9a-fA-F]{32}$ ]]; do read -rsp 'api_hash (ввод скрыт): ' VIBE_API_HASH </dev/tty; echo; done
  (umask 077; printf 'VIBE_API_ID=%s\nVIBE_API_HASH=%s\n' "$VIBE_API_ID" "$VIBE_API_HASH" > "$API_FILE")
fi

# ---------------------------------------------------------------- packages
say "Пакеты"
export DEBIAN_FRONTEND=noninteractive
need=()
for c in curl python3 unzip git; do command -v "$c" >/dev/null || need+=("$c"); done
command -v docker >/dev/null || need+=(docker.io)
if ((${#need[@]})); then
  apt-get update -qq
  apt-get install -y -qq "${need[@]}" ca-certificates >/dev/null
fi
systemctl enable --now docker >/dev/null 2>&1 || true

# ---------------------------------------------------------------- local Bot API server
# The cloud Bot API lets a bot download only 20 MB; the local server allows 2 GB both ways.
say "Локальный сервер Bot API (docker)"
IMG=""
for i in aiogram/telegram-bot-api:latest mirror.gcr.io/aiogram/telegram-bot-api:latest dockerhub.timeweb.cloud/aiogram/telegram-bot-api:latest; do
  echo "  пробую $i"
  if docker pull -q "$i" >/dev/null 2>&1; then IMG="$i"; break; fi
done
[[ -n "$IMG" ]] || die "не удалось скачать образ aiogram/telegram-bot-api (Docker Hub и зеркала недоступны)"

if [[ ! -f /etc/vgbot/.logged_out ]]; then
  # a bot has to log out of the cloud Bot API once before it works through a local server
  curl -s -m 20 "https://api.telegram.org/bot${TOKEN}/logOut" >/dev/null || true
  touch /etc/vgbot/.logged_out
fi
docker rm -f vgbot-api >/dev/null 2>&1 || true
docker volume create vgbot-api-data >/dev/null
docker run -d --name vgbot-api --restart unless-stopped \
  -p 127.0.0.1:8081:8081 -v vgbot-api-data:/var/lib/telegram-bot-api \
  -e TELEGRAM_API_ID="$VIBE_API_ID" -e TELEGRAM_API_HASH="$VIBE_API_HASH" -e TELEGRAM_LOCAL=1 \
  "$IMG" >/dev/null
DATA_HOST="$(docker volume inspect -f '{{.Mountpoint}}' vgbot-api-data)"

# ---------------------------------------------------------------- bot
say "Бот"
install -m 755 "$BOT_SRC" /opt/vgbot/bot.py
TOKEN="$TOKEN" OWNER="$OWNER" REPO="$REPO" DATA_HOST="$DATA_HOST" GH="${VGBOT_GITHUB_TOKEN:-}" \
GH_REPO="${VGBOT_GITHUB_REPO:-}" python3 - <<'PY'
import json, os
prev = {}
try:  # a reinstall keeps the GitHub settings made with /github
    prev = json.load(open("/etc/vgbot/config.json"))
except Exception:
    pass
cfg = {"token": os.environ["TOKEN"], "owner": int(os.environ["OWNER"]), "api": "http://127.0.0.1:8081",
       "repo": os.environ["REPO"], "data_host": os.environ["DATA_HOST"]}
gh = os.environ.get("GH") or prev.get("github_token")
if gh:
    cfg["github_token"] = gh
cfg["github_repo"] = os.environ.get("GH_REPO") or prev.get("github_repo") or "VibeGram"
old = os.umask(0o077)
with open("/etc/vgbot/config.json", "w") as f:
    json.dump(cfg, f, indent=1)
os.umask(old)
PY

cat > /etc/systemd/system/vgbot.service <<'UNIT'
[Unit]
Description=VibeGram build bot
After=network-online.target docker.service
Wants=network-online.target docker.service

[Service]
ExecStart=/usr/bin/python3 -u /opt/vgbot/bot.py
Restart=always
RestartSec=5
Environment=HOME=/root
WorkingDirectory=/root
KillMode=process
OOMScoreAdjust=-900
TimeoutStopSec=30

[Install]
WantedBy=multi-user.target
UNIT
systemctl daemon-reload
systemctl enable vgbot >/dev/null 2>&1
systemctl restart vgbot

sleep 8
if systemctl is-active --quiet vgbot; then
  say "Готово. Бот работает: открой его в Telegram и пришли .zip с исходниками."
  echo "  Журнал бота:   journalctl -u vgbot -f"
  echo "  Перезапуск:    systemctl restart vgbot"
else
  journalctl -u vgbot -n 40 --no-pager || true
  die "бот не запустился, журнал выше"
fi
