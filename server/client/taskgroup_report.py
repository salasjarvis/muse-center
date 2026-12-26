#!/usr/bin/env python3
# Muse任务群结构化上报本地封装（电脑服务器 v1.5.12+）
# 令牌只从环境变量 TG_TOKEN / TASKGROUP_TOKEN 或 --token-file 安全文件读，绝不打印、不写日志。
# 用法见同目录《结构化上报接入说明.md》；`mapping` 不需令牌。
import argparse, json, os, sys, urllib.request, urllib.error

BASE = os.environ.get("TG_BASE", "https://你的服务器地址.example.com/taskgroup/api.php")

# 全成员上级映射（服务器按此链定待处理上级，客户端传 approver 不一致以服务器为准）
SUPERVISOR_MAP = {
    "颜良": "卧龙", "文丑": "卧龙",          # 技术组员 -> 技术部长
    "卧龙": "凤雏",                          # 技术部长 -> 项目经理
    "凤雏": "助理", "潘凤": "助理",          # 项目经理/测试验证 -> 助理（潘凤抄送凤雏，决定权助理）
    "助理": "老板",                          # 仅助理提交重大/偏离/漏洞带【助理判断】才进老板
    "老板": None,
}
CHAIN = "颜良/文丑→卧龙→凤雏→助理→老板；潘凤→助理（抄送凤雏）"

def load_token(args):
    if getattr(args, "token_file", None):
        with open(args.token_file, encoding="utf-8") as f:
            return f.read().strip()
    return (os.environ.get("TG_TOKEN") or os.environ.get("TASKGROUP_TOKEN") or "").strip()

def api(action, token, payload=None, timeout=30):
    url = BASE + "?action=" + action
    data = json.dumps(payload).encode() if payload is not None else None
    req = urllib.request.Request(url, data=data, method="POST" if data else "GET",
        headers={"Authorization": "Bearer " + token,
                 "Content-Type": "application/json",
                 "User-Agent": "taskgroup-report/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return json.loads(r.read().decode("utf-8", "ignore"))
    except urllib.error.HTTPError as e:
        body = e.read().decode("utf-8", "ignore")
        try:
            out = json.loads(body); out["_http"] = e.code; return out
        except Exception:
            return {"ok": False, "_http": e.code, "error": body[:300]}

def build_submit_payload(a):
    p = {"title": a.title, "body": a.body, "type": a.type}
    if a.key: p["key"] = a.key
    if a.session_id is not None: p["session_id"] = a.session_id
    if a.due_minutes: p["due_minutes"] = a.due_minutes
    if a.assistant_judgment: p["assistant_judgment"] = a.assistant_judgment
    return p

def build_decide_payload(a):
    p = {"key": a.key, "decision": a.decision, "reason": a.reason or ""}
    if a.assistant_judgment: p["assistant_judgment"] = a.assistant_judgment
    return p

def main(argv=None):
    ap = argparse.ArgumentParser(description="Muse任务群结构化上报封装")
    ap.add_argument("--token-file", help="安全令牌文件路径（或用环境变量 TG_TOKEN）")
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("mapping", help="打印全成员上级映射（不需令牌）")
    s = sub.add_parser("submit", help="report_submit 结构化上报，服务器自动定上级")
    s.add_argument("--title", required=True); s.add_argument("--body", required=True)
    s.add_argument("--key", help="稳定汇报key，省略服务器生成；同key同上报人幂等")
    s.add_argument("--type", default="report",
                   choices=["report", "major", "rule_deviation", "vulnerability"],
                   help="普通汇报 report；重大/偏离/漏洞仅助理提交才进老板")
    s.add_argument("--session-id", type=int, help="项目会话id，总聊天省略或0")
    s.add_argument("--due-minutes", type=int, help="期望时限分钟，默认120（与10分钟升级无关）")
    s.add_argument("--assistant-judgment", help="仅助理提交老板时填【助理判断】")
    sub.add_parser("queue", help="my_approval_queue 只看自己待处理（含待补理由/超时）")
    d = sub.add_parser("decide", help="approval_decide 批准/驳回（除老板外必须带理由）")
    d.add_argument("--key", required=True)
    d.add_argument("--decision", required=True, choices=["approve", "reject"])
    d.add_argument("--reason", default="", help="理由；非老板为空则存待补理由不推进、不丢")
    d.add_argument("--assistant-judgment", help="助理批准并提交老板时填")
    r = sub.add_parser("supplement", help="approval_supplement_reason 补理由后正式决定")
    r.add_argument("--key", required=True); r.add_argument("--reason", required=True)
    r.add_argument("--assistant-judgment")
    b = sub.add_parser("boss-decide", help="boss_decision_record 记录老板主聊天/网页批准驳回，同步手机已处理")
    b.add_argument("--key", required=True)
    b.add_argument("--decision", required=True, choices=["approve", "reject"])
    b.add_argument("--reason", default=""); b.add_argument("--source", default="main_chat")
    g = sub.add_parser("approvals", help="approvals 读结构化批准状态")
    g.add_argument("--key"); g.add_argument("--status")
    args = ap.parse_args(argv)
    if args.cmd == "mapping":
        print(json.dumps({"chain": CHAIN, "supervisor_map": SUPERVISOR_MAP}, ensure_ascii=False, indent=2))
        return 0
    token = load_token(args)
    if not token:
        print(json.dumps({"ok": False, "error": "无令牌：设 TG_TOKEN 或 --token-file"}, ensure_ascii=False))
        return 2
    if args.cmd == "submit":
        out = api("report_submit", token, build_submit_payload(args))
    elif args.cmd == "queue":
        out = api("my_approval_queue", token, {})
    elif args.cmd == "decide":
        out = api("approval_decide", token, build_decide_payload(args))
    elif args.cmd == "supplement":
        p = {"key": args.key, "reason": args.reason}
        if args.assistant_judgment: p["assistant_judgment"] = args.assistant_judgment
        out = api("approval_supplement_reason", token, p)
    elif args.cmd == "boss-decide":
        out = api("boss_decision_record", token,
                  {"key": args.key, "decision": args.decision,
                   "reason": args.reason, "source": args.source})
    else:
        p = {}
        if args.key: p["key"] = args.key
        if args.status: p["status"] = args.status
        out = api("approvals", token, p)
    print(json.dumps(out, ensure_ascii=False, indent=2))
    return 0 if out.get("ok") else 1

if __name__ == "__main__":
    sys.exit(main())
