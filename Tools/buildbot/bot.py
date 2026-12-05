#!/usr/bin/env python3
"""VibeGram build bot.

Send it a source .zip in a private chat: it puts the sources over the build
folder on this server, runs ./build.sh and sends the APK back. If the build
fails it sends the error and the full log. It answers only its owner.

It talks to a local Telegram Bot API server (docker, --local mode): the cloud
Bot API only lets a bot download files up to 20 MB, the source zip is bigger.

Config: /etc/vgbot/config.json
  {"token": "...", "owner": 123, "api": "http://127.0.0.1:8081",
   "repo": "/root/VibeGram", "data_host": "<docker volume path>"}
Only the Python standard library and curl are used.
"""
import html
import json
import os
import re
import shutil
import signal
import subprocess
import threading
import time
import traceback
import urllib.error
import urllib.parse
import urllib.request
import zipfile

CONFIG_PATH = os.environ.get("VGBOT_CONFIG", "/etc/vgbot/config.json")
DATA_IN_CONTAINER = "/var/lib/telegram-bot-api"
WORK = os.environ.get("VGBOT_WORK", "/var/lib/vgbot/work")
BUILD_TIMEOUT = 5 * 3600
ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")

cfg = {}
state_lock = threading.Lock()
state = {"proc": None, "running": False, "started": 0.0, "stage": "", "log": None, "queued": None, "cancelled": False}


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, flush=True)


# ------------------------------------------------------------------ Bot API

def call(method, http_timeout=70, **params):
    data = urllib.parse.urlencode(
        {k: (json.dumps(v) if isinstance(v, (dict, list)) else v) for k, v in params.items() if v is not None}
    ).encode()
    req = urllib.request.Request(f"{cfg['api']}/bot{cfg['token']}/{method}", data=data)
    try:
        with urllib.request.urlopen(req, timeout=http_timeout) as r:
            res = json.load(r)
    except urllib.error.HTTPError as e:
        try:
            res = json.load(e)
        except Exception:
            raise RuntimeError(f"{method}: HTTP {e.code}") from None
    if not res.get("ok"):
        raise RuntimeError(f"{method}: {res.get('description')}")
    return res["result"]


def send(text, pre=False, reply_to=None):
    """Plain text, or monospace (pre) for logs. Long text goes in several messages."""
    chunks = []
    limit = 3500
    while text:
        chunks.append(text[:limit])
        text = text[limit:]
    msg = None
    for c in chunks or [""]:
        body = f"<pre>{html.escape(c)}</pre>" if pre else html.escape(c)
        try:
            msg = call("sendMessage", chat_id=cfg["owner"], text=body or "…", parse_mode="HTML",
                       reply_to_message_id=reply_to, disable_web_page_preview="true")
        except Exception as e:
            log("send failed:", e)
    return msg


def edit(message, text):
    if not message:
        return
    try:
        call("editMessageText", chat_id=cfg["owner"], message_id=message["message_id"], text=html.escape(text), parse_mode="HTML")
    except Exception as e:
        if "not modified" not in str(e):
            log("edit failed:", e)


def send_file(path, caption=""):
    r = subprocess.run(
        ["curl", "-sS", "--max-time", "3600",
         "-F", f"chat_id={cfg['owner']}", "-F", f"caption={caption}", "-F", f"document=@{path}",
         f"{cfg['api']}/bot{cfg['token']}/sendDocument"],
        capture_output=True, text=True)
    try:
        ok = json.loads(r.stdout).get("ok")
    except Exception:
        ok = False
    if not ok:
        log("sendDocument failed:", r.stdout[-500:], r.stderr[-500:])
        send(f"Не удалось отправить файл {os.path.basename(path)}: {(r.stdout or r.stderr)[-800:]}")
    return ok


# ------------------------------------------------------------------ build

def api_keys():
    env = {}
    path = os.path.expanduser("~/.vibegram/api.env")
    if os.path.exists(path):
        for line in open(path):
            if "=" in line:
                k, v = line.strip().split("=", 1)
                env[k] = v.strip().strip("'\"")
    return env


def unpack(zip_path):
    dest = os.path.join(WORK, "src")
    shutil.rmtree(dest, ignore_errors=True)
    os.makedirs(dest)
    with zipfile.ZipFile(zip_path) as z:
        for info in z.infolist():
            name = info.filename
            if name.startswith("/") or ".." in name.split("/"):
                raise RuntimeError(f"подозрительный путь в архиве: {name}")
        z.extractall(dest)
        # keep the executable bit (build.sh, gradlew…)
        for info in z.infolist():
            mode = (info.external_attr >> 16) & 0o777
            if mode & 0o111:
                p = os.path.join(dest, info.filename)
                if os.path.isfile(p):
                    os.chmod(p, mode)
    for root in (dest, *(os.path.join(dest, d) for d in sorted(os.listdir(dest)))):
        if os.path.isfile(os.path.join(root, "build.sh")) and os.path.isfile(os.path.join(root, "gradle.properties")):
            return root
    raise RuntimeError("в архиве нет build.sh и gradle.properties — это не исходники VibeGram")


def submodule_paths(src):
    paths = []
    gm = os.path.join(src, ".gitmodules")
    if os.path.exists(gm):
        for line in open(gm):
            m = re.match(r"\s*path\s*=\s*(.+)", line)
            if m:
                paths.append(m.group(1).strip())
    return paths


SKIP_DIRS = {"build", ".cxx", ".gradle"}


def sync(src, repo):
    """Put src over repo like `rsync -a --delete`, but leave build outputs, out/ and downloaded dependencies
    (the .gitmodules paths) alone, and do not touch files whose content did not change: their old timestamps
    let Gradle/CMake skip them, so a rebuild only compiles what really changed."""
    import filecmp
    keep = [p.strip("/") for p in submodule_paths(src)] + ["out"]

    def excluded(rel):
        parts = rel.split("/")
        return any(x in SKIP_DIRS for x in parts) or any(rel == k or rel.startswith(k + "/") for k in keep)

    wanted = set()
    for root, dirs, files in os.walk(src):
        rel_root = os.path.relpath(root, src)
        rel_root = "" if rel_root == "." else rel_root
        dirs[:] = [d for d in dirs if not excluded(os.path.join(rel_root, d).lstrip("/"))]
        for d in dirs:
            wanted.add(os.path.join(rel_root, d).lstrip("/"))
            os.makedirs(os.path.join(repo, rel_root, d), exist_ok=True)
        for f in files:
            rel = os.path.join(rel_root, f).lstrip("/")
            if excluded(rel):
                continue
            wanted.add(rel)
            a, b = os.path.join(src, rel), os.path.join(repo, rel)
            if os.path.islink(a):
                if os.path.lexists(b):
                    os.remove(b) if not os.path.isdir(b) or os.path.islink(b) else shutil.rmtree(b)
                os.symlink(os.readlink(a), b)
                continue
            if os.path.isdir(b) and not os.path.islink(b):
                shutil.rmtree(b)
            if os.path.isfile(b) and os.path.getsize(a) == os.path.getsize(b) and filecmp.cmp(a, b, shallow=False):
                shutil.copymode(a, b)
                continue
            if os.path.lexists(b):
                os.remove(b)
            shutil.copyfile(a, b)
            shutil.copymode(a, b)
    os.makedirs(repo, exist_ok=True)
    for root, dirs, files in os.walk(repo, topdown=True):
        rel_root = os.path.relpath(root, repo)
        rel_root = "" if rel_root == "." else rel_root
        for d in list(dirs):
            rel = os.path.join(rel_root, d).lstrip("/")
            if excluded(rel):
                dirs.remove(d)
            elif rel not in wanted:
                p = os.path.join(root, d)
                os.remove(p) if os.path.islink(p) else shutil.rmtree(p)
                dirs.remove(d)
        for f in files:
            rel = os.path.join(rel_root, f).lstrip("/")
            if not excluded(rel) and rel not in wanted:
                os.remove(os.path.join(root, f))


def error_report(log_text):
    """The part of the log that says what broke: Gradle's 'What went wrong', compiler errors, the end."""
    lines = ANSI.sub("", log_text).splitlines()
    parts = []
    wrong = []
    for i, line in enumerate(lines):
        if line.startswith("* What went wrong"):
            block = []
            for l2 in lines[i:i + 60]:
                if l2.startswith("* Try:") or l2.startswith("* Get more help"):
                    break
                block.append(l2)
            wrong.append("\n".join(block).strip())
    if wrong:
        parts.append("\n\n".join(dict.fromkeys(wrong)))
    errs = [l for l in lines if re.search(r"(^e: |error:|: error |FAILED|Ошибка|ERROR:|Exception|undefined symbol|не найден|No space left)", l)]
    if errs:
        parts.append("Строки с ошибками:\n" + "\n".join(list(dict.fromkeys(errs))[-40:]))
    parts.append("Конец лога:\n" + "\n".join(lines[-40:]))
    return "\n\n".join(parts)


def stage_of(log_path):
    try:
        with open(log_path, "rb") as f:
            f.seek(0, 2)
            f.seek(max(0, f.tell() - 200_000))
            tail = ANSI.sub("", f.read().decode("utf-8", "replace"))
    except Exception:
        return ""
    stage = ""
    for line in tail.splitlines():
        if line.startswith("==> "):
            stage = line[4:].strip()
    m = re.findall(r"> Task (:\S+)", tail)
    if m and stage.startswith("Сборка APK"):
        stage += f"\n{m[-1]}"
    return stage


def fmt_time(sec):
    sec = int(sec)
    return f"{sec // 3600} ч {sec % 3600 // 60} мин" if sec >= 3600 else f"{sec // 60} мин {sec % 60} с"


def run_build(zip_path, name):
    repo = cfg["repo"]
    status = send(f"📦 {name}\nРаспаковываю…")
    t0 = time.time()
    log_path = os.path.join(WORK, f"build-{time.strftime('%Y%m%d-%H%M%S')}.log")
    with state_lock:
        state.update(running=True, started=t0, stage="Распаковка", log=log_path, cancelled=False)
    try:
        src = unpack(zip_path)
        edit(status, f"📦 {name}\nОбновляю исходники в {repo}…")
        sync(src, repo)
        shutil.rmtree(os.path.join(WORK, "src"), ignore_errors=True)

        env = dict(os.environ)
        env.update(api_keys())
        env.update(HOME=os.path.expanduser("~"), DEBIAN_FRONTEND="noninteractive", TERM="dumb")
        if not env.get("VIBE_API_ID") or not env.get("VIBE_API_HASH"):
            raise RuntimeError("нет ключей API: файл ~/.vibegram/api.env пуст (переустанови бота командой)")
        os.chmod(os.path.join(repo, "build.sh"), 0o755)
        logf = open(log_path, "w")
        proc = subprocess.Popen(["bash", "./build.sh"], cwd=repo, env=env, stdin=subprocess.DEVNULL,
                                stdout=logf, stderr=subprocess.STDOUT, start_new_session=True)
        with state_lock:
            state["proc"] = proc
            state["stage"] = "build.sh запущен"
        last = ""
        while True:
            try:
                rc = proc.wait(timeout=20)
                break
            except subprocess.TimeoutExpired:
                pass
            if time.time() - t0 > BUILD_TIMEOUT:
                os.killpg(proc.pid, signal.SIGTERM)
                rc = proc.wait()
                break
            stage = stage_of(log_path)
            with state_lock:
                state["stage"] = stage
            text = f"⏳ Сборка идёт {fmt_time(time.time() - t0)}\n{stage}"
            if text != last:
                edit(status, text)
                last = text
        logf.close()
        took = fmt_time(time.time() - t0)
        log_text = open(log_path, encoding="utf-8", errors="replace").read()

        if state["cancelled"]:
            edit(status, f"⛔ Сборка остановлена ({took})")
            return
        if rc == 0:
            apks = sorted(
                (os.path.join(repo, "out", f) for f in os.listdir(os.path.join(repo, "out")) if f.endswith(".apk")),
                key=os.path.getmtime)
            apks = [a for a in apks if os.path.getmtime(a) >= t0 - 5]
            if not apks:
                edit(status, f"⚠️ Сборка прошла ({took}), но APK в out/ не найден")
                send_file(log_path, "Полный лог сборки")
                return
            edit(status, f"✅ Собрано за {took}. Отправляю APK…")
            for a in apks:
                mb = os.path.getsize(a) / 1048576
                send_file(a, f"✅ {os.path.basename(a)} ({mb:.0f} МБ), сборка {took}")
        else:
            edit(status, f"❌ Сборка упала (код {rc}, {took}). Ошибка ниже, полный лог — файлом.")
            send(error_report(log_text), pre=True)
            send_file(log_path, "Полный лог сборки")
    except Exception as e:
        log(traceback.format_exc())
        edit(status, f"❌ Не получилось: {e}")
        if os.path.exists(log_path) and os.path.getsize(log_path):
            send_file(log_path, "Лог")
    finally:
        with state_lock:
            state.update(running=False, proc=None)
            nxt, state["queued"] = state["queued"], None
        try:
            os.remove(zip_path)
        except OSError:
            pass
        # keep the last 10 logs
        logs = sorted(f for f in os.listdir(WORK) if f.startswith("build-") and f.endswith(".log"))
        for f in logs[:-10]:
            try:
                os.remove(os.path.join(WORK, f))
            except OSError:
                pass
        if nxt:
            start_build(*nxt)


def start_build(zip_path, name):
    threading.Thread(target=run_build, args=(zip_path, name), daemon=True).start()


# ------------------------------------------------------------------ messages

HELP = ("Пришли мне .zip с исходниками VibeGram — я обновлю их на сервере, соберу APK и пришлю сюда.\n"
        "Если сборка упадёт — пришлю ошибку и полный лог.\n\n"
        "/status — что сейчас происходит\n/log — текущий лог файлом\n/cancel — остановить сборку")


def fetch_document(doc):
    f = call("getFile", http_timeout=1800, file_id=doc["file_id"])
    path = f["file_path"]
    if path.startswith(DATA_IN_CONTAINER):
        path = cfg["data_host"].rstrip("/") + path[len(DATA_IN_CONTAINER):]
    if not os.path.isfile(path):
        raise RuntimeError(f"файл не найден на сервере: {path}")
    os.makedirs(WORK, exist_ok=True)
    dest = os.path.join(WORK, f"incoming-{int(time.time())}.zip")
    shutil.copyfile(path, dest)
    try:
        os.remove(path)
    except OSError:
        pass
    return dest


def on_message(msg):
    chat = msg.get("chat", {})
    user = msg.get("from", {})
    if user.get("id") != cfg["owner"] or chat.get("id") != cfg["owner"]:
        return  # strangers get no answer at all
    text = (msg.get("text") or "").strip()
    doc = msg.get("document")
    if doc:
        name = doc.get("file_name") or "архив"
        if not name.lower().endswith(".zip"):
            send("Это не .zip. Пришли архив с исходниками.")
            return
        note = send(f"Скачиваю {name} ({doc.get('file_size', 0) / 1048576:.0f} МБ)…")
        try:
            path = fetch_document(doc)
        except Exception as e:
            edit(note, f"❌ Не удалось скачать: {e}")
            return
        with state_lock:
            busy = state["running"]
            if busy:
                old = state["queued"]
                state["queued"] = (path, name)
        if busy:
            if old:
                try:
                    os.remove(old[0])
                except OSError:
                    pass
            edit(note, "Сборка уже идёт. Этот архив соберу сразу после неё (более ранний в очереди заменён).")
        else:
            edit(note, f"Скачал {name}.")
            start_build(path, name)
        return
    if text.startswith("/status"):
        with state_lock:
            if state["running"]:
                q = "\nВ очереди ещё архив." if state["queued"] else ""
                send(f"⏳ Сборка идёт {fmt_time(time.time() - state['started'])}\n{state['stage']}{q}")
            else:
                send("Сейчас ничего не собирается. Пришли .zip.")
    elif text.startswith("/log"):
        lp = state.get("log")
        if lp and os.path.exists(lp):
            send_file(lp, "Лог сборки")
        else:
            send("Логов пока нет.")
    elif text.startswith("/cancel"):
        with state_lock:
            proc = state["proc"]
            state["queued"] = None
            if proc:
                state["cancelled"] = True
        if proc:
            try:
                os.killpg(proc.pid, signal.SIGTERM)
            except ProcessLookupError:
                pass
            send("Останавливаю сборку…")
        else:
            send("Сборка не идёт.")
    else:
        send(HELP)


def main():
    cfg.update(json.load(open(CONFIG_PATH)))
    cfg["owner"] = int(cfg["owner"])
    cfg.setdefault("api", "http://127.0.0.1:8081")
    cfg.setdefault("repo", "/root/VibeGram")
    os.makedirs(WORK, exist_ok=True)
    while True:  # the local Bot API server may still be starting
        try:
            me = call("getMe", http_timeout=10)
            break
        except Exception as e:
            log("waiting for Bot API:", e)
            time.sleep(5)
    log("started as @" + me.get("username", "?"))
    try:
        call("deleteWebhook", http_timeout=10)
    except Exception:
        pass
    send("🤖 Бот сборки на связи. Пришли .zip с исходниками.")
    offset = None
    while True:
        try:
            updates = call("getUpdates", http_timeout=70, offset=offset, timeout=50, allowed_updates=["message"])
        except Exception as e:
            log("getUpdates:", e)
            time.sleep(3)
            continue
        for u in updates:
            offset = u["update_id"] + 1
            if "message" in u:
                try:
                    on_message(u["message"])
                except Exception:
                    log(traceback.format_exc())


if __name__ == "__main__":
    main()
