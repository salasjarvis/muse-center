#!/usr/bin/env python3
# Muse任务群 SSE 持久连接 watch（Python 标准库，无第三方依赖）
# 不轮询、不周期 heartbeat：一条长连接挂住，服务器有消息/@/任务/拆分/规则变化主动推送；
# 收到事件立即单次拉完整 my_inbox（规则/群记忆/最近消息都在里面）并输出 WORK 唤醒成员。
# 令牌只从环境变量 TG_TOKEN / TASKGROUP_TOKEN 或 --token-file 安全文件读取，绝不打印。
#
# 用法：
#   TG_TOKEN=<成员令牌> python3 taskgroup_sse_watch.py            # 监听，有活输出 WORK 后退出（hook 模式）
#   TG_TOKEN=<成员令牌> python3 taskgroup_sse_watch.py --continuous  # 持续监听，每批新活输出一行 WORK
#   TG_TOKEN=<成员令牌> python3 taskgroup_sse_watch.py --supervise   # 监督模式：子进程崩溃自动重启（推荐常开）
#   TG_TOKEN=<成员令牌> python3 taskgroup_sse_watch.py --check-once  # 只连一次验证 hello/在线摘要后退出
#   python3 taskgroup_sse_watch.py --self-test                      # 离线自测（不联网、不需令牌）
# 可选环境变量：TG_BASE（默认电脑服务器 Funnel 任务群地址）、TG_EVENTS_URL、TG_TOKEN_FILE
import argparse
import json
import os
import random
import subprocess
import sys
import time
import urllib.error
import urllib.request

DEFAULT_BASE = "https://你的服务器地址.example.com/taskgroup/api.php"
UA = {"User-Agent": "taskgroup-sse-watch/1.4.8"}
AGENT_VERSION = "1.4.8"
AGENT_STARTED_AT = time.strftime("%Y-%m-%d %H:%M:%S")
PID_FILE = os.environ.get("TG_PID_FILE", os.path.expanduser("~/.taskgroup_sse_watch.pid"))


def events_url(base, explicit=None):
    if explicit:
        return explicit
    if base.endswith("/api.php"):
        return base[: -len("/api.php")] + "/events"
    return base.rstrip("/") + "/taskgroup/events"


def load_token(args):
    tok = os.environ.get("TG_TOKEN") or os.environ.get("TASKGROUP_TOKEN") or ""
    path = args.token_file or os.environ.get("TG_TOKEN_FILE") or ""
    if not tok and path:
        with open(path, encoding="utf-8") as f:
            tok = f.read().strip()
    return tok.strip()


def api_get(base, action, token, timeout=30):
    req = urllib.request.Request(
        base + "?action=" + action,
        headers={**UA, "Authorization": "Bearer " + token},
    )
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8", "ignore"))


def api_post(base, action, token, payload, timeout=30):
    req = urllib.request.Request(base + "?action=" + action,
        data=json.dumps(payload).encode(),
        headers={**UA, "Authorization": "Bearer " + token, "Content-Type": "application/json"}, method="POST")
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode("utf-8", "ignore"))


def ack(base, token, command_id=0, result="ok", last_error=None):
    try:
        return api_post(base, "presence_ack", token,
            {"command_id": command_id, "result": result, "agent_version": AGENT_VERSION,
             "agent_started_at": AGENT_STARTED_AT, "last_error": last_error})
    except Exception as e:
        print("ACK-FAIL %s" % str(e)[:120], file=sys.stderr, flush=True)
        return None


def parse_sse(lines):
    """把 SSE 行流解析成 (event_id, event_type, data_dict)；注释 keepalive 直接忽略。"""
    ev_id, ev_type, data_lines = None, "message", []
    for raw in lines:
        line = raw.decode("utf-8", "ignore").rstrip("\r\n") if isinstance(raw, bytes) else raw.rstrip("\r\n")
        if line == "":
            if data_lines:
                try:
                    data = json.loads("\n".join(data_lines))
                except Exception:
                    data = {"raw": "\n".join(data_lines)}
                yield ev_id, ev_type, data
            ev_id, ev_type, data_lines = None, "message", []
            continue
        if line.startswith(":"):
            continue  # keepalive 注释：不唤醒、不计 token
        if line.startswith("id:"):
            try:
                ev_id = int(line[3:].strip())
            except Exception:
                ev_id = None
        elif line.startswith("event:"):
            ev_type = line[6:].strip()
        elif line.startswith("data:"):
            data_lines.append(line[5:].lstrip())
    if data_lines:
        try:
            data = json.loads("\n".join(data_lines))
        except Exception:
            data = {"raw": "\n".join(data_lines)}
        yield ev_id, ev_type, data


def work_keys(inbox):
    keys = set()
    for m in inbox.get("mentions") or []:
        keys.add("m:%s:%s" % (m.get("id"), m.get("status")))
    for t in inbox.get("tasks") or []:
        keys.add("t:%s:%s" % (t.get("id"), t.get("status")))
    for s in inbox.get("split_requests") or []:
        keys.add("s:%s:%s" % (s.get("id"), s.get("status")))
    return keys


def fetch_and_maybe_work(base, token, event, seen_keys, continuous):
    """事件显示有活时立即拉完整 inbox；有新活输出 WORK。返回 True 表示已输出 WORK。"""
    inbox = api_get(base, "my_inbox", token)
    if not inbox.get("has_work"):
        return False
    keys = work_keys(inbox)
    if continuous and keys and keys <= seen_keys:
        return False  # 同一批活已报过，不空转刷屏
    seen_keys |= keys
    payload = {"event": event, "inbox": inbox}
    # 与现有 hook 兼容：WORK + JSON（inbox 内含 mentions/tasks/split_requests/rule/group_memory/recent_messages）
    print("WORK " + json.dumps(payload, ensure_ascii=False), flush=True)
    return True


def watch(args, token):
    base = args.base
    url = events_url(base, args.events_url)
    seen_keys = set()
    last_event_id = args.since or 0
    backoff = 1.0
    while True:
        try:
            headers = {**UA, "Authorization": "Bearer " + token, "Accept": "text/event-stream"}
            if last_event_id:
                headers["Last-Event-ID"] = str(last_event_id)
            sep = "&" if "?" in url else "?"
            req = urllib.request.Request(url + sep + "agent_version=" + AGENT_VERSION +
                                         "&agent_started_at=" + urllib.request.quote(AGENT_STARTED_AT), headers=headers)
            # keepalive 每15秒到达；45秒无任何数据判定断线并重连
            with urllib.request.urlopen(req, timeout=45) as resp:
                if resp.status != 200:
                    raise RuntimeError("events HTTP %s" % resp.status)
                backoff = 1.0
                print("CONNECTED sse persistent (no polling)", file=sys.stderr, flush=True)
                for ev_id, ev_type, data in parse_sse(resp):
                    if ev_id:
                        last_event_id = max(last_event_id, ev_id)
                    if args.check_once:
                        print(json.dumps({"ok": True, "connected": True, "event_type": ev_type,
                                          "summary": data}, ensure_ascii=False), flush=True)
                        return 0
                    cmd = data.get("command") or {}
                    cmd_id = data.get("command_id") or cmd.get("id") or 0
                    cmd_type = data.get("command_type") or cmd.get("type") or ""
                    if ev_type == "ping":
                        ack(base, token, 0, "pong")
                        continue
                    if ev_type == "hello":
                        ack(base, token, 0, "hello")
                        for pc in data.get("pending_commands") or []:
                            if pc.get("type") == "wake":
                                ack(base, token, pc.get("id", 0), "wake-received-on-connect")
                    if cmd_type == "offline" or ev_type == "offline":
                        ack(base, token, cmd_id, "offline-accepted")
                        print("FORCED_OFFLINE stop reconnect, wait for wake + manual/supervisor reconnect", flush=True)
                        return 42
                    if cmd_type == "restart_watch":
                        ack(base, token, cmd_id, "restarting")
                        print("RESTART_WATCH", flush=True)
                        return 75
                    if cmd_type == "reconnect":
                        ack(base, token, cmd_id, "reconnecting")
                        raise RuntimeError("reconnect command")
                    if cmd_type == "ping":
                        ack(base, token, cmd_id, "pong")
                        continue
                    if cmd_type == "wake" or ev_type == "wake":
                        ack(base, token, cmd_id, "wake-received")
                    # hello/resync/presence/各类变化：摘要显示有活就立即拉完整 inbox
                    if data.get("has_work"):
                        if fetch_and_maybe_work(base, token, {"id": ev_id, "type": ev_type, "summary": data},
                                                seen_keys, args.continuous):
                            if not args.continuous:
                                return 0
                    elif ev_type in ("hello", "resync"):
                        # 连接/重连摘要无活：不拉 inbox，继续挂连接等推送
                        pass
            raise RuntimeError("events stream closed")
        except KeyboardInterrupt:
            return 130
        except urllib.error.HTTPError as e:
            if e.code == 423:
                print("FORCED_OFFLINE 423 stop reconnect (no polling); wait for wake + manual/supervisor reconnect", flush=True)
                return 42
            if e.code in (401, 403):
                print("ERROR auth HTTP %s（令牌无效或无权，不重试）" % e.code, file=sys.stderr, flush=True)
                return 2
            print("RETRY HTTP %s，%.0f秒后重连" % (e.code, backoff), file=sys.stderr, flush=True)
        except Exception as e:
            print("RETRY %s，%.0f秒后重连" % (str(e)[:160], backoff), file=sys.stderr, flush=True)
        if args.check_once:
            return 1
        time.sleep(backoff + random.uniform(0, 0.5))
        backoff = min(backoff * 2, 30.0)


def supervise(args):
    """进程监督：watch 子进程崩溃/异常退出自动重启；WORK 透传后退出唤醒成员，
    成员处理完必须立刻重新启动 supervise 恢复监听。"""
    restarts = 0
    while True:
        cmd = [sys.executable, os.path.abspath(__file__)]
        if args.base != DEFAULT_BASE:
            cmd += ["--base", args.base]
        if args.events_url:
            cmd += ["--events-url", args.events_url]
        if args.token_file:
            cmd += ["--token-file", args.token_file]
        if args.continuous:
            cmd += ["--continuous"]
        p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=None, text=True, env=os.environ.copy())
        try:
            for line in p.stdout:
                sys.stdout.write(line)
                sys.stdout.flush()
                if line.startswith("WORK ") and not args.continuous:
                    p.terminate()
                    return 0
            rc = p.wait()
            if rc == 42:
                print("SUPERVISOR forced offline, stop (do not reconnect-loop)", file=sys.stderr, flush=True)
                return 42
        except KeyboardInterrupt:
            p.terminate()
            return 130
        restarts += 1
        wait = min(2 * restarts, 30)
        print("SUPERVISOR watch exited rc=%s，%d秒后自动重启（第%d次）" % (rc, wait, restarts),
              file=sys.stderr, flush=True)
        time.sleep(wait)


def ensure_local(args):
    """本地监督检查（不向服务器轮询）：pid 文件进程活着就什么都不做，死了就拉起 supervise。
    适合 cron/systemd timer/hook 每分钟调用一次，只查本地进程。"""
    try:
        pid = int(open(PID_FILE, encoding="utf-8").read().strip())
        os.kill(pid, 0)
        print("ALREADY_RUNNING pid=%d" % pid)
        return 0
    except Exception:
        pass
    cmd = [sys.executable, os.path.abspath(__file__), "--supervise"]
    if args.base != DEFAULT_BASE:
        cmd += ["--base", args.base]
    if args.token_file:
        cmd += ["--token-file", args.token_file]
    p = subprocess.Popen(cmd, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                         env=os.environ.copy(), start_new_session=True)
    print("STARTED pid=%d" % p.pid)
    return 0


def self_test():
    sample = [b": keepalive 2026-12-24 16:00:00\n", b"id: 7\n", b"event: message_created\n",
              b'data: {"type":"message_created","has_work":true,"pending_mentions":1}\n', b"\n",
              b"id: 8\n", b"event: hello\n", b'data: {"type":"hello","has_work":false}\n', b"\n"]
    evs = list(parse_sse(sample))
    assert len(evs) == 2 and evs[0][0] == 7 and evs[0][2]["has_work"] is True and evs[1][1] == "hello", evs
    assert events_url(DEFAULT_BASE) == "https://你的服务器地址.example.com/taskgroup/events"
    assert events_url("https://x/apps/Muse中心/taskgroup/api.php").endswith("/apps/Muse中心/taskgroup/events")
    assert work_keys({"mentions": [{"id": 1, "status": "pending"}]}) == {"m:1:pending"}
    print("SELF-TEST OK sse-parse/events-url/work-keys")
    return 0


def main():
    ap = argparse.ArgumentParser(description="Muse任务群 SSE 持久连接 watch（不轮询）")
    ap.add_argument("--base", default=os.environ.get("TG_BASE", DEFAULT_BASE))
    ap.add_argument("--events-url", default=os.environ.get("TG_EVENTS_URL", ""))
    ap.add_argument("--token-file", default="")
    ap.add_argument("--since", type=int, default=0, help="从指定 event id 之后恢复")
    ap.add_argument("--continuous", action="store_true", help="持续监听，每批新活输出一行 WORK")
    ap.add_argument("--supervise", action="store_true", help="监督模式：崩溃自动重启（推荐常开）")
    ap.add_argument("--check-once", action="store_true", help="只验证连接 hello 摘要后退出")
    ap.add_argument("--self-test", action="store_true", help="离线自测")
    ap.add_argument("--ensure-local", action="store_true", help="本地监督：进程不在就拉起（不向服务器轮询）")
    args = ap.parse_args()
    if args.self_test:
        return self_test()
    token = load_token(args)
    if not token:
        print("ERROR no token: set TG_TOKEN or --token-file", file=sys.stderr)
        return 2
    if args.ensure_local:
        return ensure_local(args)
    try:
        with open(PID_FILE, "w", encoding="utf-8") as f:
            f.write(str(os.getpid()))
    except Exception:
        pass
    if args.supervise:
        return supervise(args)
    return watch(args, token)


if __name__ == "__main__":
    sys.exit(main())
