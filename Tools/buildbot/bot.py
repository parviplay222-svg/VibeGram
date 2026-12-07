#!/usr/bin/env python3
"""VibeGram build bot.

Send it a source .zip in a private chat: it puts the sources over the build
folder on this server, runs ./build.sh and sends the APK back. If the build
fails it sends the error and the full log. It answers only its owner.

It talks to a local Telegram Bot API server (docker, --local mode): the cloud
Bot API only lets a bot download files up to 20 MB, the source zip is bigger.

Config: /etc/vgbot/config.json
  {"token": "...", "owner": 123, "api": "http://127.0.0.1:8081",
   "repo": "/root/VibeGram", "data_host": "<docker volume path>",
   "github_token": "<set with /github in the chat>", "github_repo": "VibeGram",
   "channel": "@vibegram_app"}
Only the Python standard library, git and curl are used.

Updates channel: after every successful build the APK is also posted to the channel (default @vibegram_app,
change with /channel). The app checks that channel each time it is opened and offers the new file. The bot must
be an admin of the channel with the right to post. Keep the file name as build.sh makes it
(VibeGram-<version>-...-<yyyyMMdd-HHmm>.apk): the app reads the version and the build time from it.

GitHub: after every successful build the bot publishes the same sources to a public GitHub repository
(creating it the first time) and makes a release with the APK. The API keys, the signing key and any other
secret never go there: known secret files are left out, and the exact values of the api_hash, the bot token
and the GitHub token are searched for in every file — if one is found, nothing is published.
"""
import base64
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
POLL = 20  # seconds between progress updates
ANSI = re.compile(r"\x1b\[[0-9;?]*[ -/]*[@-~]")

cfg = {}
state_lock = threading.Lock()
state = {"proc": None, "pid": None, "running": False, "started": 0.0, "stage": "", "log": None, "queued": None, "cancelled": False,
         "await_token": False}
PENDING_DIR = os.path.join(WORK, "pending")  # a build waiting for the GitHub token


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


def send_file(path, caption="", chat_id=None):
    r = subprocess.run(
        ["curl", "-sS", "--max-time", "3600",
         "--form-string", f"chat_id={chat_id or cfg['owner']}", "--form-string", f"caption={caption}",
         "-F", f"document=@{path}",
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


JOB_PATH = os.path.join(WORK, "job.json")  # the build in progress: survives a restart of the bot
MAX_ATTEMPTS = 2


def save_job(job):
    tmp = JOB_PATH + ".tmp"
    with open(tmp, "w") as f:
        json.dump(job, f)
    os.replace(tmp, JOB_PATH)


def load_job():
    try:
        return json.load(open(JOB_PATH))
    except Exception:
        return None


def drop_job():
    try:
        os.remove(JOB_PATH)
    except OSError:
        pass


def pid_alive(pid):
    """The build's bash is still running (a pid can be reused, so check that it is our build.sh)."""
    try:
        os.kill(pid, 0)
        cmd = open(f"/proc/{pid}/cmdline", "rb").read().replace(b"\0", b" ").decode(errors="replace")
        return "build.sh" in cmd
    except Exception:
        return False


def oom_hint(since):
    """'серверу не хватило памяти' when the kernel killed something for memory after `since`."""
    try:
        r = subprocess.run(["journalctl", "-k", "--no-pager", "-q", "--since", f"@{int(since)}"],
                           capture_output=True, text=True, timeout=20)
        if re.search(r"Out of memory|oom-kill|Killed process", r.stdout):
            return ("\nПричина: серверу не хватило оперативной памяти, система остановила процесс. "
                    "Помогут файл подкачки (swap) или сервер с большей памятью.")
    except Exception:
        pass
    return ""


def run_build(zip_path, name, attempt=1, status=None):
    repo = cfg["repo"]
    status = status or send(f"📦 {name}\nРаспаковываю…")
    t0 = time.time()
    log_path = os.path.join(WORK, f"build-{time.strftime('%Y%m%d-%H%M%S')}.log")
    rc_path = os.path.join(WORK, "build.rc")
    with state_lock:
        state.update(running=True, started=t0, stage="Распаковка", log=log_path, cancelled=False, proc=None, pid=None)
    try:
        src = unpack(zip_path)
        edit(status, f"📦 {name}\nОбновляю исходники в {repo}…")
        sync(src, repo)

        env = dict(os.environ)
        env.update(api_keys())
        env.update(HOME=os.path.expanduser("~"), DEBIAN_FRONTEND="noninteractive", TERM="dumb")
        if not env.get("VIBE_API_ID") or not env.get("VIBE_API_HASH"):
            raise RuntimeError("нет ключей API: файл ~/.vibegram/api.env пуст (переустанови бота командой)")
        os.chmod(os.path.join(repo, "build.sh"), 0o755)
        try:
            os.remove(rc_path)
        except OSError:
            pass
        logf = open(log_path, "w")
        # the exit code goes to a file, so a restarted bot can still learn how the build ended
        # own process group (so /cancel stops gradle too); if the server runs out of memory the kernel should kill
        # the build, not the bot (oom_score_adj is inherited by gradle)
        script = 'echo 500 > /proc/self/oom_score_adj 2>/dev/null; bash ./build.sh; echo $? > "$0"'
        proc = subprocess.Popen(["bash", "-c", script, rc_path], cwd=repo, env=env,
                                stdin=subprocess.DEVNULL, stdout=logf, stderr=subprocess.STDOUT,
                                start_new_session=True)
        logf.close()
        job = {"zip": zip_path, "name": name, "log": log_path, "rc": rc_path, "started": t0, "pid": proc.pid,
               "src": src, "status": status, "attempt": attempt}
        save_job(job)
        with state_lock:
            state["proc"] = proc
            state["pid"] = proc.pid
            state["stage"] = "build.sh запущен"
    except Exception as e:
        log(traceback.format_exc())
        edit(status, f"❌ Не получилось: {e}")
        if os.path.exists(log_path) and os.path.getsize(log_path):
            send_file(log_path, "Лог")
        finish_job(zip_path)
        return
    watch_build(job)


def watch_build(job):
    """Waits for the build (started by this bot or by the bot before a restart) and reports the result."""
    status, t0, log_path, pid = job.get("status"), job["started"], job["log"], job["pid"]
    with state_lock:
        state.update(running=True, started=t0, log=log_path, pid=pid)
    proc = state.get("proc") if state.get("pid") == pid and state.get("proc") is not None else None
    last = ""
    try:
        while True:
            if proc is not None:
                try:
                    proc.wait(timeout=POLL)
                    break
                except subprocess.TimeoutExpired:
                    pass
            else:
                if not pid_alive(pid):
                    break
                time.sleep(POLL)
            if time.time() - t0 > BUILD_TIMEOUT:
                try:
                    os.killpg(pid, signal.SIGTERM)
                except ProcessLookupError:
                    pass
            stage = stage_of(log_path)
            with state_lock:
                state["stage"] = stage
            text = f"⏳ Сборка идёт {fmt_time(time.time() - t0)}\n{stage}"
            if text != last:
                edit(status, text)
                last = text
        report_build(job)
    except Exception as e:
        log(traceback.format_exc())
        edit(status, f"❌ Не получилось: {e}")
        finish_job(job.get("zip"))


def read_rc(job):
    try:
        return int(open(job["rc"]).read().strip())
    except Exception:
        return None


def report_build(job):
    repo = cfg["repo"]
    status, t0, log_path, src = job.get("status"), job["started"], job["log"], job.get("src")
    took = fmt_time(time.time() - t0)
    rc = read_rc(job)
    try:
        log_text = open(log_path, encoding="utf-8", errors="replace").read()
    except OSError:
        log_text = ""

    if state["cancelled"]:
        edit(status, f"⛔ Сборка остановлена ({took})")
        finish_job(job.get("zip"))
        return
    if rc is None or rc in (137, 143):
        # killed from outside: the bot restarted with the old service settings, or the server ran out of memory
        hint = oom_hint(t0)
        attempt = job.get("attempt", 1)
        if attempt < MAX_ATTEMPTS and os.path.exists(job.get("zip") or ""):
            edit(status, f"⚠️ Сборка прервалась через {took}.{hint}\nЗапускаю её заново сам.")
            drop_job()
            with state_lock:
                state.update(running=False, proc=None, pid=None)
            run_build(job["zip"], job["name"], attempt + 1)
            return
        edit(status, f"❌ Сборка прервалась через {took} и повтор тоже не дошёл до конца.{hint}\nПолный лог — файлом.")
        if os.path.exists(log_path):
            send_file(log_path, "Полный лог сборки")
        finish_job(job.get("zip"))
        return
    try:
        if rc == 0:
            apks = sorted(
                (os.path.join(repo, "out", f) for f in os.listdir(os.path.join(repo, "out")) if f.endswith(".apk")),
                key=os.path.getmtime)
            apks = [a for a in apks if os.path.getmtime(a) >= t0 - 5]
            if not apks:
                edit(status, f"⚠️ Сборка прошла ({took}), но APK в out/ не найден")
                send_file(log_path, "Полный лог сборки")
                return
            version = app_version(src) if src and os.path.isdir(src) else "?"
            edit(status, f"✅ VibeGram {version} собран за {took}. Отправляю APK…")
            for a in apks:
                mb = os.path.getsize(a) / 1048576
                send_file(a, f"✅ VibeGram {version} — {os.path.basename(a)} ({mb:.0f} МБ), сборка {took}")
            post_to_channel(apks)
            if src and os.path.isdir(src):
                publish_or_wait(src, apks)
        else:
            edit(status, f"❌ Сборка упала (код {rc}, {took}). Ошибка ниже, полный лог — файлом.")
            send(error_report(log_text) + oom_hint(t0), pre=True)
            send_file(log_path, "Полный лог сборки")
    except Exception as e:
        log(traceback.format_exc())
        edit(status, f"❌ Не получилось: {e}")
    finally:
        finish_job(job.get("zip"))


def finish_job(zip_path):
    drop_job()
    shutil.rmtree(os.path.join(WORK, "src"), ignore_errors=True)
    self_update()
    with state_lock:
        state.update(running=False, proc=None, pid=None)
        nxt, state["queued"] = state["queued"], None
    try:
        if zip_path:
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


def resume_after_restart():
    """The bot was restarted while a build was running: keep watching it, or report how it ended."""
    job = load_job()
    if not job:
        return
    if pid_alive(job.get("pid", -1)):
        send(f"🔁 Бот перезапустился, сборка {job.get('name', '')} продолжается. /status — где она сейчас.")
    else:
        send(f"🔁 Бот перезапустился во время сборки {job.get('name', '')}. Проверяю, чем она закончилась…")
    threading.Thread(target=watch_build, args=(job,), daemon=True).start()


def protect_from_restart_and_oom():
    """The bot and the build must not die together: a restart of the bot (self-update, crash) leaves the build
    running (KillMode=process), and when memory runs out the kernel picks the build, not the bot."""
    try:
        with open("/proc/self/oom_score_adj", "w") as f:
            f.write("-900")
    except OSError:
        pass
    dropin_dir = "/etc/systemd/system/vgbot.service.d"
    dropin = os.path.join(dropin_dir, "keep-build.conf")
    body = "[Service]\nKillMode=process\nOOMScoreAdjust=-900\n"
    try:
        if not os.path.exists(dropin) or open(dropin).read() != body:
            os.makedirs(dropin_dir, exist_ok=True)
            with open(dropin, "w") as f:
                f.write(body)
            subprocess.run(["systemctl", "daemon-reload"], timeout=60)
    except Exception as e:
        log("drop-in skipped:", e)


# ------------------------------------------------------------------ GitHub

GITHUB_API = "https://api.github.com"
PUBLIC_DIR = os.path.join(WORK, "public")
# never published, whatever the archive contains
SECRET_NAMES = re.compile(r"(^|/)(API_KEYS[^/]*|api\.env|local\.properties|google-services\.json|[^/]*\.jks|[^/]*\.keystore|"
                          r"keystore\.pass|\.env|config\.json|CLAUDE\.md)$")


def gh(method, path, body=None, raw=None, content_type="application/json", url=None):
    req = urllib.request.Request(url or GITHUB_API + path, method=method,
                                 data=raw if raw is not None else (json.dumps(body).encode() if body is not None else None))
    req.add_header("Authorization", "Bearer " + cfg["github_token"])
    req.add_header("Accept", "application/vnd.github+json")
    req.add_header("X-GitHub-Api-Version", "2022-11-28")
    if req.data is not None:
        req.add_header("Content-Type", content_type)
    try:
        with urllib.request.urlopen(req, timeout=1800) as r:
            data = r.read()
            return r.status, (json.loads(data) if data else {})
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.load(e)
        except Exception:
            return e.code, {}


def git(*args, cwd=PUBLIC_DIR, check=True):
    # the token goes in a header for this one command only: it is never saved in .git/config or the URL
    auth = base64.b64encode(("x-access-token:" + cfg["github_token"]).encode()).decode()
    r = subprocess.run(["git", "-c", "http.extraHeader=Authorization: Basic " + auth, *args], cwd=cwd,
                       capture_output=True, text=True, env={**os.environ, "GIT_TERMINAL_PROMPT": "0"})
    if check and r.returncode != 0:
        msg = (r.stderr or r.stdout).replace(cfg["github_token"], "***")[-1500:]
        raise RuntimeError(f"git {args[0]}: {msg}")
    return r.stdout.strip()


def known_secrets():
    """The exact secret values of this server: none of them may appear in a published file."""
    values = [cfg.get("token"), cfg.get("github_token")]
    keys = api_keys()
    values.append(keys.get("VIBE_API_HASH"))
    for path in ("~/.vibegram/keystore.pass",):
        p = os.path.expanduser(path)
        if os.path.exists(p):
            values.append(open(p).read().strip())
    return [v.encode() for v in values if v and len(v) >= 8]


def copy_public(src, dest):
    """dest becomes a copy of src (its .git kept), minus secret files. Returns the secret files left out."""
    left_out = []
    for name in os.listdir(dest):
        if name != ".git":
            p = os.path.join(dest, name)
            shutil.rmtree(p) if os.path.isdir(p) and not os.path.islink(p) else os.remove(p)
    for root, dirs, files in os.walk(src):
        rel_root = os.path.relpath(root, src)
        rel_root = "" if rel_root == "." else rel_root
        dirs[:] = [d for d in dirs if d not in (".git", "out", "build", ".gradle", ".cxx", "__pycache__")]
        os.makedirs(os.path.join(dest, rel_root), exist_ok=True)
        for f in files:
            rel = os.path.join(rel_root, f).lstrip("/")
            if SECRET_NAMES.search(rel) or f.endswith((".apk", ".aab", ".pyc")):
                left_out.append(rel)
                continue
            a, b = os.path.join(src, rel), os.path.join(dest, rel)
            if os.path.islink(a):
                os.symlink(os.readlink(a), b)
            else:
                shutil.copy2(a, b)
    return left_out


def scan_public(dest):
    """Raises if a file holds one of this server's secrets or is too big for GitHub."""
    secrets = known_secrets()
    for root, dirs, files in os.walk(dest):
        if ".git" in dirs:
            dirs.remove(".git")
        for f in files:
            p = os.path.join(root, f)
            if os.path.islink(p):
                continue
            size = os.path.getsize(p)
            rel = os.path.relpath(p, dest)
            if size > 95 * 1048576:
                raise RuntimeError(f"файл больше 95 МБ, GitHub его не примет: {rel}")
            if size > 20 * 1048576:
                continue  # big binaries (prebuilt libraries) can't be text secrets worth scanning slowly
            data = open(p, "rb").read()
            for s in secrets:
                if s in data:
                    raise RuntimeError(f"в файле {rel} найден секрет (ключ API или токен) — публикация отменена")


def app_version(src):
    try:
        for line in open(os.path.join(src, "gradle.properties")):
            if line.startswith("APP_VERSION_NAME="):
                return line.split("=", 1)[1].strip()
    except OSError:
        pass
    return "dev"


def release_notes(src):
    try:
        text = open(os.path.join(src, "CHANGES.md"), encoding="utf-8").read()
        parts = re.split(r"\n(?=## )", text)
        notes = parts[1] if len(parts) > 1 else ""
    except OSError:
        notes = ""
    return (notes.strip() + "\n\n" if notes else "") + \
        "Скачивайте VibeGram только из Releases этого репозитория или из канала https://t.me/vibe_grammm."


class TokenProblem(RuntimeError):
    pass


def ask_token(reason=""):
    with state_lock:
        state["await_token"] = True
    send((reason + "\n\n" if reason else "") +
         "🔑 Пришли токен GitHub одним сообщением — я сразу удалю его из чата и сохраню только на сервере.\n"
         "Нужен classic-токен с галочкой repo (или public_repo).\n"
         "/github off — не выкладывать на GitHub.")


def publish_or_wait(src, apks):
    """Publishes now, or keeps this build and asks for the token: it is published as soon as the token comes."""
    if cfg.get("github_disabled"):
        return
    if cfg.get("github_token"):
        try:
            publish_github(src, apks)
            return
        except TokenProblem as e:
            reason = f"⚠️ {e}"
        except Exception as e:
            log(traceback.format_exc())
            send(f"⚠️ GitHub не обновлён: {e}")
            return
    else:
        reason = "ℹ️ Токен GitHub ещё не задан, поэтому эту сборку пока не выложил."
    keep_pending(src, apks)
    ask_token(reason)


def keep_pending(src, apks):
    shutil.rmtree(PENDING_DIR, ignore_errors=True)
    os.makedirs(os.path.join(PENDING_DIR, "apk"))
    shutil.copytree(src, os.path.join(PENDING_DIR, "src"), symlinks=True)
    for a in apks:
        shutil.copy2(a, os.path.join(PENDING_DIR, "apk", os.path.basename(a)))


def publish_pending():
    src = os.path.join(PENDING_DIR, "src")
    if not os.path.isdir(src):
        return
    apks = sorted(os.path.join(PENDING_DIR, "apk", f) for f in os.listdir(os.path.join(PENDING_DIR, "apk")))
    try:
        publish_github(src, apks)
        shutil.rmtree(PENDING_DIR, ignore_errors=True)
    except TokenProblem as e:
        ask_token(f"⚠️ {e}")
    except Exception as e:
        log(traceback.format_exc())
        send(f"⚠️ GitHub не обновлён: {e}\nСборка сохранена, пришли архив ещё раз или /github, чтобы повторить.")


def publish_github(src, apks):
    if not shutil.which("git"):
        raise RuntimeError("на сервере нет git: apt install git")
    note = send("📤 Обновляю GitHub…")
    code, me = gh("GET", "/user")
    if code != 200:
        edit(note, "📤 GitHub: токен не подошёл.")
        raise TokenProblem(f"Токен GitHub не подходит (HTTP {code}) — возможно, он отозван или истёк.")
    login = me["login"]
    name = cfg.get("github_repo") or "VibeGram"
    full = f"{login}/{name}"

    code, info = gh("GET", f"/repos/{full}")
    if code == 404:
        code, info = gh("POST", "/user/repos", {
            "name": name, "private": False, "has_wiki": False,
            "description": "VibeGram — неофициальный клиент Telegram для Android на основе exteraGram",
            "homepage": "https://t.me/vibe_grammm"})
        if code not in (200, 201):
            raise RuntimeError(f"не удалось создать репозиторий: {info.get('message', code)}")
        gh("PUT", f"/repos/{full}/topics", {"names": ["telegram", "android", "telegram-client", "exteragram"]})
        edit(note, f"📤 Создал репозиторий {full}, выкладываю…")
    elif code != 200:
        raise RuntimeError(f"репозиторий {full}: HTTP {code}")
    branch = info.get("default_branch") or "main"
    url = f"https://github.com/{full}.git"

    # a local clone kept between builds; started fresh if it belongs to another repo
    if os.path.isdir(os.path.join(PUBLIC_DIR, ".git")):
        if git("remote", "get-url", "origin", check=False) != url:
            shutil.rmtree(PUBLIC_DIR)
    if not os.path.isdir(os.path.join(PUBLIC_DIR, ".git")):
        os.makedirs(PUBLIC_DIR, exist_ok=True)
        git("init", "-q", "-b", branch)
        git("remote", "add", "origin", url)
        if git("ls-remote", "--heads", "origin", branch):
            git("fetch", "-q", "--depth", "1", "origin", branch)
            git("reset", "-q", "--soft", "FETCH_HEAD")
    else:
        git("fetch", "-q", "--depth", "1", "origin", branch, check=False)
        if git("rev-parse", "-q", "--verify", "FETCH_HEAD", check=False):
            git("reset", "-q", "--soft", "FETCH_HEAD")

    left_out = copy_public(src, PUBLIC_DIR)
    scan_public(PUBLIC_DIR)
    git("config", "user.name", me.get("name") or login)
    git("config", "user.email", f"{me['id']}+{login}@users.noreply.github.com")
    git("add", "-A")
    version = app_version(src)
    changed = bool(git("status", "--porcelain"))
    if changed:
        git("commit", "-q", "-m", f"VibeGram {version} — {time.strftime('%Y-%m-%d %H:%M')}")
        git("push", "-q", "origin", f"HEAD:{branch}")
    commit = git("rev-parse", "--short", "HEAD", check=False)

    # release with the APK: v1.1.3, then v1.1.3-2, -3… for later builds of the same version
    tag = "v" + version
    n = 1
    while gh("GET", f"/repos/{full}/releases/tags/{tag}")[0] == 200:
        n += 1
        tag = f"v{version}-{n}"
    code, rel = gh("POST", f"/repos/{full}/releases", {
        "tag_name": tag, "target_commitish": branch, "name": f"VibeGram {tag[1:]}",
        "body": release_notes(src), "prerelease": False})
    if code not in (200, 201):
        raise RuntimeError(f"релиз не создан: {rel.get('message', code)}")
    upload = rel["upload_url"].split("{")[0]
    for a in apks:
        with open(a, "rb") as f:
            data = f.read()
        code, _ = gh("POST", "", raw=data, content_type="application/vnd.android.package-archive",
                     url=upload + "?name=" + urllib.parse.quote(os.path.basename(a)))
        if code not in (200, 201):
            raise RuntimeError(f"APK не загрузился в релиз (HTTP {code})")
    extra = f"\nНе выложены (секретные): {', '.join(left_out[:5])}" if left_out else ""
    edit(note, f"📤 GitHub обновлён: https://github.com/{full}\n"
               f"{'Коммит ' + commit if changed else 'Исходники без изменений'}, релиз {tag} с APK.{extra}")
    send(f"🆕 Вышла версия VibeGram {version}\n"
         f"Релиз: https://github.com/{full}/releases/tag/{urllib.parse.quote(tag)}\n"
         f"Скачать последнюю: https://github.com/{full}/releases/latest")


def self_update():
    """A newer bot.py arrived with the sources: install it and let systemd restart the bot (after the build)."""
    try:
        new = os.path.join(cfg["repo"], "Tools", "buildbot", "bot.py")
        cur = os.path.abspath(__file__)
        if os.path.isfile(new) and open(new, "rb").read() != open(cur, "rb").read():
            compile(open(new, encoding="utf-8").read(), new, "exec")  # never install a broken bot
            shutil.copyfile(new, cur)
            send("🔄 Бот обновился и перезапускается.")
            threading.Timer(2.0, lambda: os._exit(0)).start()
    except Exception as e:
        log("self-update skipped:", e)


def save_config():
    old = os.umask(0o077)
    try:
        with open(CONFIG_PATH, "w") as f:
            json.dump(cfg, f, indent=1)
    finally:
        os.umask(old)


def post_to_channel(apks):
    channel = cfg.get("channel")
    if not channel or channel == "off":
        return
    posted = 0
    for a in apks:
        m = re.search(r"VibeGram-(\d+(?:\.\d+)+)", os.path.basename(a))
        version = m.group(1) if m else ""
        caption = f"🆕 VibeGram {version}\nОбновление придёт в приложении само — или установи этот файл."
        if send_file(a, caption, chat_id=channel):
            posted += 1
    if posted:
        send(f"📣 Выложил в {channel}: {posted} APK. Приложение предложит обновиться.")
    else:
        send(f"⚠️ Не смог выложить APK в {channel}. Сделай бота админом канала с правом публиковать "
             "или поменяй канал: /channel @имя (или /channel off).")


def start_build(zip_path, name):
    threading.Thread(target=run_build, args=(zip_path, name), daemon=True).start()


# ------------------------------------------------------------------ messages

HELP = ("Пришли мне .zip с исходниками VibeGram — я обновлю их на сервере, соберу APK и пришлю сюда.\n"
        "Если сборка упадёт — пришлю ошибку и полный лог.\n\n"
        "/status — что сейчас происходит\n/log — текущий лог файлом\n/cancel — остановить сборку\n"
        "/github <токен> — выкладывать исходники и APK на GitHub после сборки\n"
        "/channel @канал — куда выкладывать APK для автообновления (/channel off — не выкладывать)")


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
    with state_lock:
        awaiting = state["await_token"]
    if awaiting and text and not text.startswith("/"):
        text = "/github " + text  # the token sent on its own, as asked
    if text.startswith("/github"):
        token = text[len("/github"):].strip()
        try:  # the token must not stay in the chat
            call("deleteMessage", chat_id=cfg["owner"], message_id=msg["message_id"])
        except Exception:
            pass
        if not token:
            if os.path.isdir(os.path.join(PENDING_DIR, "src")) and cfg.get("github_token"):
                send("Повторяю выкладку последней сборки…")
                threading.Thread(target=publish_pending, daemon=True).start()
                return
            ask_token()
            return
        if token == "off":
            cfg.pop("github_token", None)
            cfg["github_disabled"] = True
            save_config()
            shutil.rmtree(PENDING_DIR, ignore_errors=True)
            with state_lock:
                state["await_token"] = False
            send("GitHub отключён: исходники больше не выкладываю. Включить — /github <токен>.")
            return
        old = cfg.get("github_token")
        cfg["github_token"] = token
        code, me = gh("GET", "/user")
        if code != 200:
            if old:
                cfg["github_token"] = old
            else:
                cfg.pop("github_token", None)
            send(f"❌ Токен не подошёл (HTTP {code}). Нужен classic-токен с галочкой repo. Пришли другой.")
            return
        cfg.pop("github_disabled", None)
        save_config()
        with state_lock:
            state["await_token"] = False
        send(f"✅ GitHub подключён: {me['login']}. После каждой удачной сборки выложу исходники в "
             f"github.com/{me['login']}/{cfg.get('github_repo') or 'VibeGram'} и сделаю релиз с APK. "
             "Ключи API, ключ подписи и токены туда не попадают.")
        if os.path.isdir(os.path.join(PENDING_DIR, "src")):
            send("Выкладываю сборку, которая ждала токен…")
            threading.Thread(target=publish_pending, daemon=True).start()
        return
    if text.startswith("/channel"):
        arg = text[len("/channel"):].strip()
        if not arg:
            send(f"Канал обновлений: {cfg.get('channel') or 'не задан'}.\n/channel @имя — поменять, /channel off — не выкладывать.")
            return
        if arg != "off" and not re.fullmatch(r"@[A-Za-z0-9_]{4,32}|-100\d+", arg):
            send("Пришли так: /channel @vibegram_app")
            return
        cfg["channel"] = arg
        save_config()
        send("Не выкладываю APK в канал." if arg == "off" else f"✅ После сборки APK уйдёт в {arg}. Бот должен быть там админом.")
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
            pid = state.get("pid")
            state["queued"] = None
            if pid:
                state["cancelled"] = True
        if pid:
            try:
                os.killpg(pid, signal.SIGTERM)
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
    cfg.setdefault("channel", "@vibegram_app")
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
    protect_from_restart_and_oom()
    if load_job():
        resume_after_restart()
    else:
        send("🤖 Бот сборки на связи. Пришли .zip с исходниками.")
    if not cfg.get("github_token") and not cfg.get("github_disabled"):
        ask_token("После каждой сборки я выкладываю исходники и APK на GitHub и пишу сюда версию.")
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
