#!/usr/bin/env python3
"""发布在线更新清单（手机+电脑通用）：只升不降 + 双清单同步 + 发布后回读校验。

流程（任一步失败都报错退出非 0，绝不假报成功）：
  1. 发布前回读两清单（电脑服务器 + 直链兜底，带防缓存参数），取现有最高
     version_code；新版 <= 现有最高直接拒绝（只升不降，相等也拒，防覆盖/降级）。
     清单读不到（非 404/空）也拒绝发布——无法证明不降级时不发。
  2. 上传安装包直链、写兜底清单、发布电脑清单（有 PC_CTRL_TOKEN 直连，
     无则经 SSH 在电脑本机用本机令牌发布，令牌不回传、不打印）。
  3. 发布后回读两清单（防缓存、有限重试等 CDN 生效）：两边 version_code
     都等于新版（且回读 sha256 若有须一致）才算成功；不一致报错退出，
     修复办法是升 version_code 重新发布（同版重发会被第 1 步拒绝）。

用法: python3 publish_update.py <app_id> <app_name> <version_name> <version_code> <apk路径> <更新内容>
环境: PC_CTRL_TOKEN 可选（电脑服务器控制令牌，不打印）。
"""
import hashlib, json, os, re, subprocess, sys, tempfile, time
import urllib.error, urllib.parse, urllib.request

PC_BASE = os.environ.get("SHARED_UPDATE_PC_BASE",
                         "https://你的服务器地址.example.com")
FALLBACK_BASE = os.environ.get("SHARED_UPDATE_FALLBACK_BASE",
                               "https://你的下载直链.example.com/download")
UPLOAD_SCRIPT = os.path.expanduser(
    "~/workspace/apps/cf2-download-relay/upload_kv.py")
SSH_SCRIPT = os.path.expanduser("~/workspace/apps/pc-server/.deploy/pc_ssh.sh")
NO_CACHE = {"Cache-Control": "no-cache, no-store", "Pragma": "no-cache",
            "User-Agent": "Mozilla/5.0"}


class PublishError(Exception):
    pass


# ---------- 纯逻辑（可单测，与 UpdateLogic.java 同口径） ----------
def can_publish(new_code, existing_highest):
    """只升不降：新版必须严格大于两清单现有最高。"""
    return new_code > 0 and new_code > existing_highest


def manifests_agree(pc_code, fallback_code, expected_code):
    """双同步校验：回读两清单都等于新版才成功，任一读不到(-1)/不一致都失败。"""
    return expected_code > 0 and pc_code == expected_code \
        and fallback_code == expected_code


def parse_manifest_entry(obj):
    """清单 JSON -> update 条目 dict；空清单/update 为 null 返回 None。"""
    if not isinstance(obj, dict):
        raise PublishError("清单不是 JSON 对象")
    entry = obj.get("update", obj if "version_code" in obj else None)
    if entry is None:
        return None
    if not isinstance(entry, dict) or not isinstance(
            entry.get("version_code"), int):
        raise PublishError("清单条目缺合法 version_code")
    return entry


def entry_code(entry):
    return entry["version_code"] if entry else 0


# ---------- 清单读取（防缓存） ----------
def _bust(url):
    sep = "&" if "?" in url else "?"
    return f"{url}{sep}t={int(time.time() * 1000)}"


def fetch_entry_http(url, token=""):
    """GET 清单条目；404/空清单返回 None（视为尚无版本），其他失败抛错。"""
    headers = dict(NO_CACHE)
    if token:
        headers["Authorization"] = "Bearer " + token
    req = urllib.request.Request(_bust(url), headers=headers)
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            text = r.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as e:
        if e.code == 404:
            return None
        raise PublishError(f"读清单 HTTP {e.code}: {url}")
    except Exception as e:
        raise PublishError(f"读清单失败 {url}: {e}")
    if not text.strip():
        return None
    try:
        return parse_manifest_entry(json.loads(text))
    except (ValueError, PublishError) as e:
        raise PublishError(f"清单解析失败 {url}: {e}")


def _ssh_powershell(script, timeout=60):
    # 电脑端 PowerShell 输出可能是 GBK：容错解码，别让回读校验崩在编码上
    out = subprocess.run([SSH_SCRIPT, script], capture_output=True,
                         text=True, encoding="utf-8", errors="replace",
                         timeout=timeout)
    if out.returncode != 0:
        raise PublishError("SSH 执行失败: " + (out.stderr or out.stdout)[:300])
    return out.stdout.strip()


def _pc_token_ps():
    return ("$tok=(Get-Content -Raw "
            "'F:\\MUSE\\服务器\\数据\\Jarvis控制令牌.txt').Trim(); ")


def fetch_pc_entry(app_id, token):
    """电脑清单条目：有令牌直连读，无令牌经 SSH 在电脑本机读（只回 version_code）。"""
    if token:
        return fetch_entry_http(f"{PC_BASE}/api/updates?app={app_id}", token)
    ps = ("powershell -NoProfile -Command \"" + _pc_token_ps() +
          "$r=Invoke-RestMethod -Uri "
          f"('http://127.0.0.1:18767/api/updates?app={app_id}&t='"
          "+[DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()) "
          "-Headers @{Authorization=('Bearer '+$tok)}; "
          "if($r.update){$r.update.version_code}else{0}\"")
    out = _ssh_powershell(ps)
    m = re.search(r"-?\d+", out)
    if not m:
        raise PublishError("电脑清单回读无 version_code: " + out[:200])
    code = int(m.group())
    return {"version_code": code} if code > 0 else None


def fetch_fallback_entry(app_id):
    return fetch_entry_http(f"{FALLBACK_BASE}/updates-{app_id}.json")


def read_both_codes(app_id, token):
    """回读两清单 version_code（空清单=0）。读失败抛 PublishError。"""
    pc = entry_code(fetch_pc_entry(app_id, token))
    fb = entry_code(fetch_fallback_entry(app_id))
    return pc, fb


def verify_both(app_id, token, entry, tries=6, delay=2.0, sleep=time.sleep):
    """发布后回读校验：重试等 CDN 生效；两边都等于新版才返回，否则抛错。"""
    expected = entry["version_code"]
    last = (-1, -1)
    for i in range(tries):
        try:
            pc_entry = fetch_pc_entry(app_id, token)
            fb_entry = fetch_fallback_entry(app_id)
            last = (entry_code(pc_entry), entry_code(fb_entry))
            for name, e in (("电脑清单", pc_entry), ("兜底清单", fb_entry)):
                sha = (e or {}).get("sha256")
                if sha and sha != entry["sha256"]:
                    raise PublishError(
                        f"{name}回读 sha256 与发布不一致（版本 {last}）")
            if manifests_agree(last[0], last[1], expected):
                return last
        except PublishError:
            if i == tries - 1:
                raise
        if i < tries - 1:
            sleep(delay)
    raise PublishError(
        f"双清单回读不一致：电脑={last[0]} 兜底={last[1]} 期望={expected}；"
        "发布未确认成功，升 version_code 后重新发布修复")


# ---------- 发布 ----------
def publish_pc(entry, token):
    if token:
        req = urllib.request.Request(
            PC_BASE + "/api/updates/publish",
            data=json.dumps(entry, ensure_ascii=False).encode(),
            headers={"Authorization": "Bearer " + token,
                     "Content-Type": "application/json",
                     "User-Agent": "Mozilla/5.0"})
        try:
            resp = json.loads(urllib.request.urlopen(req, timeout=20)
                              .read().decode())
        except Exception as e:
            raise PublishError(f"电脑服务器发布失败: {e}")
        got = entry_code(parse_manifest_entry(resp)) \
            if isinstance(resp, dict) else 0
        # 回执无条目时不误判，最终以发布后回读双清单为准
        if got > 0 and got != entry["version_code"]:
            raise PublishError(
                f"电脑服务器发布回执 version_code={got}，期望 "
                f"{entry['version_code']}")
        return
    import base64
    b64 = base64.b64encode(
        json.dumps(entry, ensure_ascii=False).encode()).decode()
    ps = ("powershell -NoProfile -Command \"" + _pc_token_ps() +
          f"$bytes=[Convert]::FromBase64String('{b64}'); "
          "$r=Invoke-RestMethod -Method Post -Uri "
          "'http://127.0.0.1:18767/api/updates/publish' "
          "-Headers @{Authorization=('Bearer '+$tok)} "
          "-ContentType 'application/json; charset=utf-8' -Body $bytes; "
          "$r.update.version_code\"")
    out = _ssh_powershell(ps)
    if str(entry["version_code"]) not in out.split():
        raise PublishError("电脑清单未确认同步，回执: " + out[:200])


def main(argv=None):
    argv = sys.argv if argv is None else argv
    if len(argv) != 7:
        print(__doc__)
        return 2
    app_id, app_name, ver_name, ver_code_s, apk, notes = argv[1:7]
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", app_id):
        print("错误：app_id 不合法（只允许字母数字 . _ -）")
        return 2
    try:
        ver_code = int(ver_code_s)
    except ValueError:
        print("错误：version_code 必须是整数")
        return 2
    if ver_code <= 0 or not os.path.isfile(apk):
        print("错误：version_code 必须 >0 且安装包文件须存在")
        return 2
    token = os.environ.get("PC_CTRL_TOKEN", "")
    try:
        # 1) 只升不降：先回读两清单现有最高，拒绝 <=（上传前，零副作用）
        pc_code, fb_code = read_both_codes(app_id, token)
        existing = max(pc_code, fb_code)
        print(f"现有清单：电脑={pc_code} 兜底={fb_code} 最高={existing}；"
              f"待发布={ver_code}")
        if not can_publish(ver_code, existing):
            print(f"拒绝发布：version_code {ver_code} <= 现有最高 {existing}"
                  "（只升不降，相等也拒）。升版本号后重试。")
            return 1
        # 2) 上传安装包 + 兜底清单 + 电脑清单
        data = open(apk, "rb").read()
        entry = {
            "app_id": app_id, "app_name": app_name,
            "version_name": ver_name, "version_code": ver_code,
            "url": FALLBACK_BASE + "/" +
                   urllib.parse.quote(os.path.basename(apk)),
            "size": len(data), "sha256": hashlib.sha256(data).hexdigest(),
            "notes": notes, "force": False, "min_code": 0,
        }
        subprocess.run([sys.executable, UPLOAD_SCRIPT, apk], check=True)
        with tempfile.NamedTemporaryFile(
                "w", suffix=".json", delete=False, encoding="utf-8") as f:
            json.dump({"ok": True, "app_id": app_id, "update": entry}, f,
                      ensure_ascii=False)
            manifest = f.name
        try:
            subprocess.run([sys.executable, UPLOAD_SCRIPT, manifest,
                            f"updates-{app_id}.json"], check=True)
        finally:
            os.unlink(manifest)
        publish_pc(entry, token)
        # 3) 发布后回读双清单校验，一致才成功
        pc2, fb2 = verify_both(app_id, token, entry)
        print(f"双清单回读校验通过：电脑={pc2} 兜底={fb2} 一致")
    except PublishError as e:
        print("发布失败：" + str(e))
        return 1
    except subprocess.CalledProcessError as e:
        print(f"发布失败：上传脚本退出码 {e.returncode}，双清单可能不一致，"
              "升 version_code 后重新发布")
        return 1
    print(json.dumps(entry, ensure_ascii=False, indent=1))
    return 0


if __name__ == "__main__":
    sys.exit(main())
