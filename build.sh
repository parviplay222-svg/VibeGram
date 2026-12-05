#!/usr/bin/env bash
# VibeGram: сборка одной командой.
#
#   ./build.sh
#
# Спрашивает только Telegram API ID и API hash. Всё остальное скрипт делает сам:
# ставит недостающие пакеты (Debian/Ubuntu), Android SDK и NDK, Rust для блокировщика рекламы,
# создаёт ключ подписи, скачивает зависимости и собирает APK в ./out/.
#
# Переменные окружения (необязательно):
#   VIBE_API_ID, VIBE_API_HASH      — не спрашивать ключи
#   VIBE_FIREBASE_JSON=/path.json   — свой google-services.json (иначе заглушка: без push-уведомлений)
#   VIBE_SKIP_ADBLOCK=1             — не собирать блокировщик рекламы (Rust не нужен)
#   VIBE_TASK=assembleFullArm64Release — другая задача Gradle
#   ANDROID_HOME                    — уже установленный Android SDK
#   BUILD_PYTHON=/path/python3.11   — свой Python 3.11 (иначе ставится через uv)
set -Eeuo pipefail
cd "$(dirname "$0")"
ROOT="$(pwd)"
umask 077

say()  { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }
warn() { printf '\033[1;33m!   %s\033[0m\n' "$*"; }
die()  { printf '\033[1;31mОшибка: %s\033[0m\n' "$*" >&2; exit 1; }
trap 'die "сборка остановилась на строке $LINENO. Лог выше."' ERR

if command -v flock >/dev/null; then
  exec 9>.vibegram-build.lock
  flock -n 9 || die "в этом каталоге уже идёт сборка"
fi

VIBE_HOME="$HOME/.vibegram"
mkdir -p "$VIBE_HOME"; chmod 700 "$VIBE_HOME"
TASK="${VIBE_TASK:-assembleFullArm64Release}"
SDK_PACKAGES=('platform-tools' 'platforms;android-37' 'build-tools;36.0.0' 'ndk;29.0.14206865' 'cmake;4.0.2')
NDK_VERSION=29.0.14206865
CMDLINE_TOOLS_URL=https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip

# ---------------------------------------------------------------- 1. Ключи
say "Telegram API (получить: https://my.telegram.org → API development tools)"
API_FILE="$HOME/.vibegram/api.env"
if [[ -z "${VIBE_API_ID:-}" && -f "$API_FILE" ]]; then source "$API_FILE"; fi
app_id="${VIBE_API_ID:-}"; app_hash="${VIBE_API_HASH:-}"
[[ -n "$app_id" && -n "$app_hash" ]] && echo "  ключи взяты из $API_FILE (удали файл, чтобы ввести другие)"
while [[ ! "$app_id" =~ ^[1-9][0-9]*$ ]]; do read -rp 'api_id: ' app_id; done
while [[ ! "$app_hash" =~ ^[0-9a-fA-F]{32}$ ]]; do read -rsp 'api_hash (32 символа, ввод скрыт): ' app_hash; echo; done
mkdir -p "$HOME/.vibegram" && (umask 077; printf 'VIBE_API_ID=%s\nVIBE_API_HASH=%s\n' "$app_id" "$app_hash" > "$API_FILE")

# ---------------------------------------------------------------- 2. Системные пакеты
java_major() { java -version 2>&1 | sed -nE 's/.*version "([0-9]+).*/\1/p' | head -1; }
need=()
for c in git curl unzip python3 ccache rsync; do command -v "$c" >/dev/null || need+=("$c"); done
if ! command -v javac >/dev/null || [[ "$(java_major)" -lt 17 ]]; then need+=(java); fi
if ((${#need[@]})); then
  command -v apt-get >/dev/null || die "не хватает: ${need[*]}. Установите их (JDK 17 или 21) и запустите снова."
  say "Устанавливаю: ${need[*]}"
  SUDO=""; [[ $EUID -ne 0 ]] && SUDO="sudo"
  $SUDO apt-get update -qq
  $SUDO apt-get install -y -qq git curl unzip python3 util-linux openjdk-17-jdk-headless build-essential ccache rsync
fi
[[ "$(java_major)" -ge 17 ]] || die "нужен JDK 17 или новее"

# ---------------------------------------------------------------- 3. Android SDK
export ANDROID_HOME="${ANDROID_HOME:-$VIBE_HOME/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
if [[ ! -x "$SDKMANAGER" ]]; then
  say "Скачиваю Android command-line tools в $ANDROID_HOME"
  tmp="$(mktemp -d)"
  curl -fL --retry 3 -o "$tmp/tools.zip" "$CMDLINE_TOOLS_URL"
  unzip -q "$tmp/tools.zip" -d "$tmp"
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  rm -rf "$ANDROID_HOME/cmdline-tools/latest"
  mv "$tmp/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
  rm -rf "$tmp"
fi
say "Android SDK: лицензии и пакеты (первый раз — долго)"
yes | "$SDKMANAGER" --sdk_root="$ANDROID_HOME" --licenses >/dev/null 2>&1 || true
# Google переименовывает пакеты (например, android-37 → android-37.0): берём то имя, что есть в каталоге.
available="$("$SDKMANAGER" --sdk_root="$ANDROID_HOME" --list 2>/dev/null | awk -F'|' '{gsub(/ /,"",$1); print $1}' | sort -uV)"
install=()
for want in "${SDK_PACKAGES[@]}"; do
  if grep -qxF "$want" <<<"$available"; then
    install+=("$want")
  else
    alt="$(grep -E "^$(printf '%s' "$want" | sed 's/[.]/\\./g')([.-][0-9A-Za-z.-]+)?$" <<<"$available" | tail -1 || true)"
    if [[ -n "$alt" ]]; then
      warn "пакета $want нет, ставлю $alt"
      install+=("$alt")
    else
      warn "пакета $want нет в каталоге SDK: Gradle попробует скачать нужное сам"
    fi
  fi
done
((${#install[@]})) && "$SDKMANAGER" --sdk_root="$ANDROID_HOME" "${install[@]}" >/dev/null
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/$NDK_VERSION"
printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties.sdk
if [[ -f local.properties ]]; then
  grep -v '^sdk.dir=' local.properties >> local.properties.sdk || true
fi
mv local.properties.sdk local.properties

# ---------------------------------------------------------------- 4. Ключ подписи
keystore="$VIBE_HOME/vibegram.jks"
passfile="$VIBE_HOME/keystore.pass"
if [[ ! -f "$keystore" ]]; then
  say "Создаю ключ подписи $keystore"
  head -c 32 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' | head -c 24 > "$passfile"
  chmod 600 "$passfile"
  VIBE_KEYPASS="$(cat "$passfile")" keytool -genkeypair -keystore "$keystore" -storetype JKS -alias vibegram \
    -keyalg RSA -keysize 4096 -validity 10000 -dname 'CN=VibeGram' \
    -storepass:env VIBE_KEYPASS -keypass:env VIBE_KEYPASS >/dev/null 2>&1
  warn "Сохраните $keystore и $passfile: без них нельзя выпускать обновления с той же подписью."
fi
[[ -f "$passfile" ]] || die "нет $passfile для существующего ключа $keystore"
keypass="$(cat "$passfile")"

# ---------------------------------------------------------------- 5. Firebase
firebase="TMessagesProj/google-services.json"
if [[ -n "${VIBE_FIREBASE_JSON:-}" ]]; then
  cp -- "$VIBE_FIREBASE_JSON" "$firebase"
elif [[ ! -f "$firebase" ]]; then
  warn "google-services.json не найден: ставлю заглушку. Приложение работает, но push-уведомлений не будет."
  python3 - "$firebase" <<'PY'
import json, sys
client = lambda pkg: {
    "client_info": {"mobilesdk_app_id": "1:000000000000:android:0000000000000000",
                    "android_client_info": {"package_name": pkg}},
    "oauth_client": [], "api_key": [{"current_key": "AIzaSy" + "0" * 33}],
    "services": {"appinvite_service": {"other_platform_oauth_client": []}}}
data = {"project_info": {"project_number": "000000000000", "project_id": "vibegram-local",
                         "storage_bucket": "vibegram-local.appspot.com"},
        "client": [client("com.vibegram.messenger"), client("com.vibegram.messenger.beta")],
        "configuration_version": "1"}
json.dump(data, open(sys.argv[1], "w"), indent=2)
PY
fi

# ---------------------------------------------------------------- 6. API_KEYS (удаляется после сборки)
ln -sfn "$keystore" TMessagesProj/config/vibegram.jks
cleanup() { rm -f API_KEYS TMessagesProj/config/vibegram.jks; }
trap cleanup EXIT
printf 'APP_ID=%s\nAPP_HASH="%s"\nMAPS_V2_API=""\nSIGNING_KEY_STORE_PASSWORD=%s\nSIGNING_KEY_ALIAS=vibegram\nSIGNING_KEY_PASSWORD=%s\n' \
  "$app_id" "$app_hash" "$keypass" "$keypass" > API_KEYS
unset app_hash keypass

# ---------------------------------------------------------------- 7. Исходники зависимостей
say "Скачиваю зависимости (submodules) по зафиксированным версиям"
python3 - <<'PY'
from pathlib import Path
import configparser, subprocess
c = configparser.ConfigParser(); c.read('.gitmodules')
for line in Path('SUBMODULE_VERSIONS.txt').read_text().splitlines():
    sha, path = line[1:].split(' ', 1)
    url = next((c[s]['url'] for s in c.sections() if c[s]['path'] == path), None)
    if not url: raise SystemExit('Не найден URL ' + path)
    d = Path(path)
    if (d / '.git').exists():
        cur = subprocess.run(['git', '-C', str(d), 'rev-parse', 'HEAD'], text=True, capture_output=True)
        if cur.returncode == 0 and cur.stdout.strip() == sha:
            subprocess.run(['git', '-C', str(d), 'submodule', 'update', '--init', '--recursive', '--depth=1'], check=True)
            continue
    if d.exists() and not (d / '.git').exists():
        # остатки после обновления поверх (без .git): зависимость целиком скачивается заново
        import shutil; shutil.rmtree(d)
    print('  ' + path)
    d.mkdir(parents=True, exist_ok=True)
    subprocess.run(['git', 'init', '-q', str(d)], check=True)
    subprocess.run(['git', '-C', str(d), 'config', 'remote.origin.url', url], check=True)
    subprocess.run(['git', '-C', str(d), 'fetch', '-q', '--depth=1', 'origin', sha], check=True)
    subprocess.run(['git', '-C', str(d), 'checkout', '-q', '--detach', 'FETCH_HEAD'], check=True)
    subprocess.run(['git', '-C', str(d), 'submodule', 'update', '--init', '--recursive', '--depth=1'], check=True)
PY

# ---------------------------------------------------------------- 8. Блокировщик рекламы (Rust)
if [[ "${VIBE_SKIP_ADBLOCK:-0}" != 1 ]]; then
  if ! command -v cargo >/dev/null && [[ ! -x "$HOME/.cargo/bin/cargo" ]]; then
    say "Ставлю Rust (rustup, в $HOME/.cargo)"
    curl -fsSL https://sh.rustup.rs | sh -s -- -y --profile minimal >/dev/null
  fi
  export PATH="$HOME/.cargo/bin:$PATH"
  say "Собираю блокировщик рекламы"
  if (
    trap - ERR
    set -e
    rustup target add aarch64-linux-android >/dev/null
    tc="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$tc/aarch64-linux-android24-clang"
    export CC_aarch64_linux_android="$tc/aarch64-linux-android24-clang"
    export AR_aarch64_linux_android="$tc/llvm-ar"
    export CARGO_TARGET_DIR="$VIBE_HOME/cargo-target"  # вне исходников: при обновлении не пересобирается с нуля
    cd Tools/adblock-jni
    cargo build --release --target aarch64-linux-android
    mkdir -p "$ROOT/TMessagesProj/jniLibs/arm64-v8a"
    cp "$CARGO_TARGET_DIR/aarch64-linux-android/release/libetgadblock.so" "$ROOT/TMessagesProj/jniLibs/arm64-v8a/"
  ); then :; else
    warn "блокировщик рекламы не собрался — продолжаю без него (в приложении он будет выключен)"
  fi
fi

# ---------------------------------------------------------------- 8b. Python 3.11 (движок плагинов, Chaquopy требует ровно 3.11)
if [[ -z "${BUILD_PYTHON:-}" ]]; then
  if command -v python3.11 >/dev/null; then
    BUILD_PYTHON="$(command -v python3.11)"
  else
    say "Ставлю Python 3.11 для движка плагинов (через uv, в $HOME/.local)"
    export PATH="$HOME/.local/bin:$PATH"
    command -v uv >/dev/null || curl -LsSf https://astral.sh/uv/install.sh | sh >/dev/null
    # своё окружение с pip внутри: системный Python не трогаем
    [[ -x "$VIBE_HOME/py311/bin/python" ]] || uv venv --seed --python 3.11 "$VIBE_HOME/py311" >/dev/null
    BUILD_PYTHON="$VIBE_HOME/py311/bin/python"
  fi
  "$BUILD_PYTHON" -m pip --version >/dev/null 2>&1 || "$BUILD_PYTHON" -m ensurepip --upgrade >/dev/null 2>&1 || true
  export BUILD_PYTHON
fi
say "Python для сборки: $BUILD_PYTHON ($("$BUILD_PYTHON" --version 2>&1))"

# ---------------------------------------------------------------- 9. APK
# Память: проект рассчитан на 16 ГБ. На сервере поменьше — меньше потоков и куча, плюс swap, чтобы сборку не убил OOM.
mem_gb=$(( $(awk '/MemTotal/{print $2}' /proc/meminfo) / 1024 / 1024 ))
gradle_args=(--no-daemon)
if (( mem_gb < 14 )); then
  # Мало памяти: один поток, Kotlin внутри того же процесса, куча больше RAM за счёт swap (медленно, но без OOM).
  if (( mem_gb < 8 )); then heap=6; workers=1; need_swap=10; else heap=$(( mem_gb - 2 )); workers=2; need_swap=8; fi
  warn "памяти ${mem_gb} ГБ: собираю в ${workers} поток(а), куча ${heap} ГБ, swap ${need_swap} ГБ. Будет медленно."
  gradle_args+=(--max-workers="$workers" -Pkotlin.compiler.execution.strategy=in-process -Pkotlin.incremental=false
    "-Dorg.gradle.jvmargs=-Xmx${heap}g -XX:MaxMetaspaceSize=1536m -XX:-UseGCOverheadLimit -XX:+UseParallelGC -Dfile.encoding=UTF-8")
  swap_gb=$(( $(awk '/SwapTotal/{print $2}' /proc/meminfo) / 1024 / 1024 ))
  if [[ $EUID -eq 0 ]] && (( swap_gb < need_swap )); then
    add=$(( need_swap - swap_gb )); f=/swapfile-vibegram
    say "Добавляю swap ${add} ГБ ($f)"
    swapoff "$f" 2>/dev/null || true; rm -f "$f"
    (fallocate -l "${add}G" "$f" || dd if=/dev/zero of="$f" bs=1M count=$(( add * 1024 ))) && chmod 600 "$f" && mkswap "$f" >/dev/null && swapon "$f" \
      || warn "swap не создан — сборка может упасть по памяти"
  fi
fi
# Кэш компиляции C/C++ (ffmpeg, tgnet, webrtc…): повторная сборка нативной части занимает минуты, а не час.
if command -v ccache >/dev/null; then
  export CCACHE_DIR="$VIBE_HOME/ccache" CCACHE_BASEDIR="$ROOT" CCACHE_NOHASHDIR=1 CCACHE_COMPILERCHECK=content
  export CMAKE_C_COMPILER_LAUNCHER=ccache CMAKE_CXX_COMPILER_LAUNCHER=ccache
  ccache -M 15G >/dev/null 2>&1 || true
fi
say "Сборка APK: gradlew $TASK (первый раз — 30–90 минут, повторно — заметно быстрее)"
chmod +x gradlew
./gradlew "${gradle_args[@]}" ":TMessagesProj:$TASK"

mkdir -p out
version="$(sed -n 's/^APP_VERSION_NAME=//p' gradle.properties)"
n=0
while IFS= read -r apk; do
  cp -f "$apk" "out/VibeGram-$version-$(basename "$apk")"
  n=$((n+1))
done < <(find TMessagesProj/build/outputs/apk -name '*.apk' -type f -newer API_KEYS)
((n)) || die "APK не найден"
say "Готово:"
ls -1 "$ROOT"/out/*.apk
