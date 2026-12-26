package main

// 卡密系统 + 手机语音助手（小智）中转 + discussions 附加表正式接入（v1.4.6）
// 对照 Cloudflare Worker handleCardkey / handleXiaozhi 同语义移植：
// 路径 /cardkey/api.php?action=...、/xiaozhi/api.php?action=...，
// 隔离空间 /apps/<软件名>/cardkey/api.php、/apps/<软件名>/xiaozhi/api.php 只读写该空间数据。
// 卡密：pepper 存 ck_settings（同步迁入后与 Cloudflare 同值，旧卡/旧令牌可验）；
// 管理需老板令牌（members role=admin），verify/token_verify/login 在接口内自鉴权。
// 语音：手机 Bearer 令牌即队列钥匙，只存 sha256；电脑端无 Workers AI，
// asr 与 Worker 未开通 AI 时同语义入队等主控识别（asr_pending/asr_audio/asr_done/asr_result）。
// discussions 表纳入主结构（导入/导出/备份/隔离）；讨论语义与 Worker 一致走
// 【发起讨论】/discuss 提及 + 【批准通过】/【停止全部对话】（taskgroup.go），
// 本表作讨论记录保存，action=discussions 可查。

import (
	"crypto/aes"
	"crypto/cipher"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/binary"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"
)

// ---------- 附加表迁移：同步附加表.json -> 主数据结构（只迁一次，保留备份） ----------
func migrateSidecar() {
	p := filepath.Join(cfg.DataDir, "同步附加表.json")
	b, err := os.ReadFile(p)
	if err != nil {
		return
	}
	var side struct {
		Tables map[string][]map[string]any `json:"tables"`
	}
	if json.Unmarshal(b, &side) != nil || side.Tables == nil {
		logf("同步附加表解析失败，未迁移，原文件保留")
		return
	}
	merge := func(dst *[]map[string]any, rows []map[string]any, key string) int {
		seen := map[string]bool{}
		for _, r := range *dst {
			seen[fmt.Sprint(r[key])] = true
		}
		n := 0
		for _, r := range rows {
			if !seen[fmt.Sprint(r[key])] {
				*dst = append(*dst, r)
				seen[fmt.Sprint(r[key])] = true
				n++
			}
		}
		return n
	}
	tgMu.Lock()
	added := map[string]int{}
	added["ck_settings"] = merge(&db.CkSettings, side.Tables["ck_settings"], "k")
	added["ck_tokens"] = merge(&db.CkTokens, side.Tables["ck_tokens"], "id")
	added["ck_audit"] = merge(&db.CkAudit, side.Tables["ck_audit"], "id")
	added["xz_devices"] = merge(&db.XzDevices, side.Tables["xz_devices"], "token_hash")
	added["xz_cmds"] = merge(&db.XzCmds, side.Tables["xz_cmds"], "id")
	added["xz_asr"] = merge(&db.XzAsr, side.Tables["xz_asr"], "id")
	added["discussions"] = merge(&db.Discussions, side.Tables["discussions"], "id")
	normalizeDB(&db)
	saveDB()
	tgMu.Unlock()
	bak := filepath.Join(cfg.DataDir, "同步附加表.已迁移备份.json")
	if _, err := os.Stat(bak); err == nil {
		bak = filepath.Join(cfg.DataDir, "同步附加表.已迁移备份_"+time.Now().Format("20060102_150405")+".json")
	}
	os.Rename(p, bak)
	logf("同步附加表已迁入主数据 %v，原文件保留备份", added)
}

// ---------- 通用输入 ----------
func parseInput(r *http.Request, body []byte) map[string]any {
	in := map[string]any{}
	for k, vs := range r.URL.Query() {
		if len(vs) > 0 {
			in[k] = vs[0]
		}
	}
	if len(body) > 0 && strings.Contains(r.Header.Get("Content-Type"), "json") {
		var m map[string]any
		if json.Unmarshal(body, &m) == nil {
			for k, v := range m {
				in[k] = v
			}
		}
	}
	return in
}
func clampInt(v float64, lo, hi, def int) int {
	n := int(v)
	if n == 0 {
		n = def
	}
	if n < lo {
		n = lo
	}
	if n > hi {
		n = hi
	}
	return n
}
func bjAfter(days int) string {
	return time.Now().AddDate(0, 0, days).Format("2006-01-02 15:04:05")
}
func bjFromUnix(exp int64) string {
	return time.Unix(exp, 0).Format("2006-01-02 15:04:05")
}

// ---------- 卡密 ----------
const ckAlpha = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"

func hmacHex(key, msg string) string {
	h := hmac.New(sha256.New, []byte(key))
	h.Write([]byte(msg))
	return hex.EncodeToString(h.Sum(nil))
}

// ckPepper 读 ck_settings 的 pepper；没有则生成并落盘（与 Worker 同语义）。调用方须持 tgMu。
func ckPepper(d *DB, save func()) string {
	for _, r := range d.CkSettings {
		if strOf(r, "k") == "pepper" && strOf(r, "v") != "" {
			return strOf(r, "v")
		}
	}
	v := randHexTG(32)
	d.CkSettings = append(d.CkSettings, map[string]any{"k": "pepper", "v": v})
	save()
	return v
}
func ckChecksum(pepper, body string) string {
	h := hmacHex(pepper, body)
	a, _ := strconv.ParseInt(h[:2], 16, 32)
	b, _ := strconv.ParseInt(h[2:4], 16, 32)
	return string(ckAlpha[a%int64(len(ckAlpha))]) + string(ckAlpha[b%int64(len(ckAlpha))])
}
func ckGen(pepper string) string {
	raw := make([]byte, 16)
	rand.Read(raw)
	body := ""
	for _, x := range raw {
		body += string(ckAlpha[int(x)%len(ckAlpha)])
	}
	return "MUSE-" + body[0:4] + "-" + body[4:8] + "-" + body[8:12] + "-" + body[12:16] + "-" + ckChecksum(pepper, body)
}
func ckNormalize(pepper, key string) string {
	k := ""
	for _, c := range strings.ToUpper(key) {
		if (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') {
			k += string(c)
		}
	}
	if len(k) != 22 || !strings.HasPrefix(k, "MUSE") {
		return ""
	}
	body, cc := k[5:21], k[21:]
	if ckChecksum(pepper, body) != cc {
		return ""
	}
	return "MUSE-" + body[0:4] + "-" + body[4:8] + "-" + body[8:12] + "-" + body[12:16] + "-" + cc
}
func ckGCM(pepper string) cipher.AEAD {
	h := sha256.Sum256([]byte("cardkey-enc|" + pepper))
	block, _ := aes.NewCipher(h[:])
	g, _ := cipher.NewGCM(block)
	return g
}
func ckEncrypt(pepper, plain string) string {
	iv := make([]byte, 12)
	rand.Read(iv)
	ct := ckGCM(pepper).Seal(nil, iv, []byte(plain), nil)
	return base64.StdEncoding.EncodeToString(iv) + "." + base64.StdEncoding.EncodeToString(ct)
}
func ckDecrypt(pepper, enc string) string {
	parts := strings.SplitN(enc, ".", 2)
	if len(parts) != 2 {
		return ""
	}
	iv, e1 := base64.StdEncoding.DecodeString(parts[0])
	ct, e2 := base64.StdEncoding.DecodeString(parts[1])
	if e1 != nil {
		iv, e1 = base64.RawStdEncoding.DecodeString(parts[0])
	}
	if e2 != nil {
		ct, e2 = base64.RawStdEncoding.DecodeString(parts[1])
	}
	if e1 != nil || e2 != nil {
		return ""
	}
	pt, err := ckGCM(pepper).Open(nil, iv, ct, nil)
	if err != nil {
		return ""
	}
	return string(pt)
}

type ckCtx struct {
	d      *DB
	save   func()
	pepper string
	ip     string
	device string
	actor  string
}

// audit 写 ck_audit 并落盘，返回北京时间戳。调用方须持 tgMu。
func (c *ckCtx) audit(action, detail string) string {
	ts := nowBj()
	c.d.CkAudit = append(c.d.CkAudit, map[string]any{
		"id": nextID(c.d.CkAudit), "actor": c.actor, "action": action,
		"detail": truncRunes(detail, 255), "created_at": ts, "ip": c.ip, "device": c.device})
	c.save()
	return ts
}
func (c *ckCtx) cardByID(id int64) map[string]any {
	for _, r := range c.d.Cards {
		if idOf(r) == id {
			return r
		}
	}
	return nil
}
func (c *ckCtx) revokeTokens(cardID int64) int {
	n := 0
	for _, t := range c.d.CkTokens {
		if int64(num(t["card_id"])) == cardID && num(t["revoked"]) == 0 {
			t["revoked"] = int64(1)
			n++
		}
	}
	return n
}

// ckIsTest 专用测试卡（2026-12-25 老板定）：给潘凤/马超验证用，不绑设备、
// 换设备可重复验，服务器识别 kind=test；正式卡规则不变（首次绑定/换设备拒绝）。
func ckIsTest(card map[string]any) bool {
	if card == nil {
		return false
	}
	return strOf(card, "kind") == "test" || card["test"] == true || num(card["test"]) == 1
}
func ckJSON(w http.ResponseWriter, code int, v map[string]any) {
	if code != 200 {
		w.WriteHeader(code)
	}
	writeJSON(w, v)
}

func handleCardkey(w http.ResponseWriter, r *http.Request, action string, body []byte, d *DB, save func()) {
	tgMu.Lock()
	normalizeDB(d)
	tgMu.Unlock()
	in := parseInput(r, body)
	if action == "" {
		w.Header().Set("Content-Type", "text/html;charset=utf-8")
		w.Write([]byte(`<!doctype html><meta charset=utf-8><title>卡密验证</title><body style="font-family:sans-serif;max-width:420px;margin:60px auto;padding:20px"><h2>卡密验证</h2><input id=k placeholder="<卡密示例-请填自己的>" style="width:100%;padding:12px"><button onclick="v()" style="width:100%;padding:12px;margin-top:10px">验证</button><p id=r></p><script>async function v(){let d=localStorage.device||(localStorage.device=crypto.randomUUID());let x=await fetch("api.php?action=verify",{method:"POST",headers:{"content-type":"application/json"},body:JSON.stringify({key:k.value,device:d,ts:Math.floor(Date.now()/1000),nonce:crypto.randomUUID()})});let j=await x.json();r.textContent=j.msg||JSON.stringify(j)}</script>`))
		return
	}
	tgMu.Lock()
	defer tgMu.Unlock()
	c := &ckCtx{d: d, save: save, actor: "admin", ip: clientIP(r)}
	c.pepper = ckPepper(d, save)
	c.device = truncRunes(firstNonEmpty(inStr(in, "device", ""), r.UserAgent()), 128)
	id := int64(num(in["id"]))

	if action == "verify" || action == "token_verify" {
		c.actor = "设备"
		fail := func(msg, detail string) {
			c.audit("device_connect_failed", strings.TrimSpace(detail+" "+msg))
			ckJSON(w, 200, map[string]any{"ok": false, "msg": msg})
		}
		if action == "verify" {
			key, device, nonce := inStr(in, "key", ""), inStr(in, "device", ""), inStr(in, "nonce", "")
			ts := int64(num(in["ts"]))
			if key == "" || device == "" || nonce == "" {
				fail("参数不全", "")
				return
			}
			if dsec := time.Now().Unix() - ts; dsec > 300 || dsec < -300 {
				fail("请求已过期，请重试", "")
				return
			}
			nh := sha256Hex(nonce)
			for _, n := range d.CkNonces {
				if strOf(n, "nonce_hash") == nh {
					fail("重复请求", "")
					return
				}
			}
			d.CkNonces = append(d.CkNonces, map[string]any{"nonce_hash": nh, "created_at": nowBj()})
			// 清理一天前的 nonce（与 Worker 概率清理同效，本地全量清）
			keep := d.CkNonces[:0]
			for _, n := range d.CkNonces {
				if time.Since(parseBj(strOf(n, "created_at"))) < 24*time.Hour {
					keep = append(keep, n)
				}
			}
			d.CkNonces = keep
			norm := ckNormalize(c.pepper, key)
			var card map[string]any
			uni := false
			signPepper := c.pepper
			tokDB := d
			if norm != "" {
				for _, row := range d.Cards {
					if strOf(row, "prefix") == norm[:11] && strOf(row, "key_hash") == hmacHex(c.pepper, strOf(row, "salt")+"|"+norm) {
						card = row
						break
					}
				}
			}
			if card == nil && d != &db {
				// 通用测试令牌：主库一张，所有软件隔离空间都能验（不绑设备）
				if uc, up := ckFindUniversal(key); uc != nil {
					card, uni, signPepper, tokDB = uc, true, up, &db
				}
			}
			if card == nil {
				fail("卡密不存在", "")
				return
			}
			cid := idOf(card)
			if strOf(card, "status") == "disabled" {
				fail("卡密已禁用", fmt.Sprintf("card_id=%d", cid))
				return
			}
			if exp := strOf(card, "expires_at"); exp != "" && parseBj(exp).Before(time.Now()) {
				fail("卡密已过期", fmt.Sprintf("card_id=%d", cid))
				return
			}
			dh := sha256Hex(device)
			isTest := ckIsTest(card)
			if isTest {
				// 测试卡不绑设备：不写 device_hash，任何设备可验
				card["device_hash"] = nil
				if strOf(card, "status") != "used" {
					card["status"] = "used"
				}
				if card["used_at"] == nil {
					card["used_at"] = nowBj()
				}
			} else if bound := strOf(card, "device_hash"); bound != "" && bound != dh {
				fail("已绑定其他设备", fmt.Sprintf("card_id=%d", cid))
				return
			} else if bound == "" {
				card["device_hash"] = dh
				card["status"] = "used"
				card["used_at"] = nowBj()
			}
			card["last_seen_at"] = nowBj()
			card["verify_count"] = int64(num(card["verify_count"])) + 1
			jti := randHexTG(16)
			exp := time.Now().Unix() + 3600
			payloadObj := map[string]any{"cid": cid, "dev": dh, "jti": jti, "exp": exp, "card_exp": card["expires_at"], "uni": uni}
			pb, _ := json.Marshal(payloadObj)
			payload := base64.RawURLEncoding.EncodeToString(pb)
			sig := hmacHex(signPepper+"|token", payload)
			tokDB.CkTokens = append(tokDB.CkTokens, map[string]any{"id": nextID(tokDB.CkTokens), "card_id": cid,
				"jti_hash": sha256Hex(jti), "device_hash": dh, "expires_at": bjFromUnix(exp), "revoked": int64(0)})
			c.audit("device_connect", fmt.Sprintf("card_id=%d prefix=%s note=%s universal=%v", cid, strOf(card, "prefix"), truncRunes(strOf(card, "note"), 64), uni))
			if uni {
				saveDB()
			}
			ckJSON(w, 200, map[string]any{"ok": true, "msg": "校验通过", "token": payload + "." + sig, "universal": uni,
				"expires_at": card["expires_at"], "timezone": "Asia/Shanghai",
				"test": isTest, "kind": strOf(card, "kind"), "tester": strOf(card, "tester")})
			return
		}
		// token_verify
		t := inStr(in, "token", "")
		device := inStr(in, "device", "")
		parts := strings.Split(t, ".")
		if len(parts) != 2 {
			fail("令牌格式错误", "")
			return
		}
		tokDB := d
		if hmacHex(c.pepper+"|token", parts[0]) != parts[1] {
			// 通用测试令牌在隔离空间签发时用主库 pepper，这里回主库验
			mp := ckMainPepper()
			if d == &db || mp == "" || hmacHex(mp+"|token", parts[0]) != parts[1] {
				fail("令牌签名无效", "")
				return
			}
			tokDB = &db
		}
		pb, err := base64.RawURLEncoding.DecodeString(parts[0])
		var pl map[string]any
		if err != nil || json.Unmarshal(pb, &pl) != nil {
			fail("令牌格式错误", "")
			return
		}
		cid := int64(num(pl["cid"]))
		if int64(num(pl["exp"])) < time.Now().Unix() {
			fail("令牌已过期", fmt.Sprintf("card_id=%d", cid))
			return
		}
		// 设备匹配在下面拿到卡后判：测试卡不绑设备跳过，正式卡照旧
		var tok map[string]any
		for _, row := range tokDB.CkTokens {
			if strOf(row, "jti_hash") == sha256Hex(strOf(pl, "jti")) {
				tok = row
			}
		}
		if tok == nil || num(tok["revoked"]) != 0 {
			fail("令牌已撤销", fmt.Sprintf("card_id=%d", cid))
			return
		}
		var card map[string]any
		for _, row := range tokDB.Cards {
			if idOf(row) == cid {
				card = row
			}
		}
		if card == nil || strOf(card, "status") == "disabled" {
			fail("卡密已禁用", fmt.Sprintf("card_id=%d", cid))
			return
		}
		if !ckIsTest(card) && strOf(pl, "dev") != sha256Hex(device) {
			fail("设备不匹配", fmt.Sprintf("card_id=%d", cid))
			return
		}
		if exp := strOf(card, "expires_at"); exp != "" && parseBj(exp).Before(time.Now()) {
			fail("卡密已过期", fmt.Sprintf("card_id=%d", cid))
			return
		}
		c.audit("device_connect", fmt.Sprintf("card_id=%d prefix=%s note=%s token_verify", cid, strOf(card, "prefix"), truncRunes(strOf(card, "note"), 64)))
		ckJSON(w, 200, map[string]any{"ok": true, "msg": "令牌有效", "test": ckIsTest(card), "universal": ckIsUniversal(card),
			"kind": strOf(card, "kind"), "tester": strOf(card, "tester")})
		return
	}

	if action == "login" {
		pass := inStr(in, "password", "")
		var m map[string]any
		if pass != "" {
			hs := sha256Hex(pass)
			for _, row := range d.Members {
				if strOf(row, "token_hash") == hs && strOf(row, "role") == "admin" {
					m = row
				}
			}
			if m == nil && d != &db {
				// 隔离空间没有自己的成员表：老板令牌回主库认，卡密管理可进各软件空间发卡
				for _, row := range db.Members {
					if strOf(row, "token_hash") == hs && strOf(row, "role") == "admin" {
						m = row
					}
				}
			}
		}
		if m == nil {
			c.audit("login_failed", "username="+truncRunes(inStr(in, "username", ""), 64))
			ckJSON(w, 401, map[string]any{"ok": false, "msg": "账号或密码错误"})
			return
		}
		c.actor = firstNonEmpty(strOf(m, "name"), "admin")
		var prev any
		for i := len(d.CkAudit) - 1; i >= 0; i-- {
			if strOf(d.CkAudit[i], "action") == "login" {
				prev = d.CkAudit[i]["created_at"]
				break
			}
		}
		loginTime := c.audit("login", "username=owner")
		ckJSON(w, 200, map[string]any{"ok": true, "token": pass, "username": "owner", "expires_in_days": 3650,
			"login_time": loginTime, "last_login_at": prev, "ip": c.ip, "device": c.device})
		return
	}

	// 管理：老板令牌（authMember 含 Jarvis 控制令牌映射群主，仅本机控制）
	me := authMember(r, d)
	if (me == nil || strOf(me, "role") != "admin") && d != &db {
		// 隔离空间无成员表时回主库认老板/控制令牌，否则新软件空间发不了卡
		if mm := authMember(r, &db); mm != nil && (strOf(mm, "role") == "admin" || me == nil) {
			me = mm
		}
	}
	// 通用测试令牌管理：老板或助理Jarvis（总负责）可生成/禁用/换新；
	// 其余卡密后台仍只老板。普通成员一律401。
	isTokenMgmt := action == "token_list" || action == "token_create" || action == "token_reveal" ||
		action == "token_disable" || action == "token_enable" || action == "token_delete" ||
		action == "token_extend" || action == "token_revoke_issued"
	if me == nil || (strOf(me, "role") != "admin" &&
		!(isTokenMgmt && isAssistantMember(&tgCtx{d: d}, me))) {
		ckJSON(w, 401, map[string]any{"ok": false, "msg": "未登录"})
		return
	}
	c.actor = firstNonEmpty(strOf(me, "name"), "admin")
	switch action {
	case "me":
		var loginTime any
		if in["record_login"] != nil && in["record_login"] != false && inStr(in, "record_login", "") != "0" && inStr(in, "record_login", "") != "false" {
			loginTime = c.audit("login", "username=owner")
		}
		var last map[string]any
		for i := len(d.CkAudit) - 1; i >= 0; i-- {
			if strOf(d.CkAudit[i], "action") == "login" {
				last = d.CkAudit[i]
				break
			}
		}
		out := map[string]any{"ok": true, "username": "owner", "login_time": loginTime,
			"last_login_at": nil, "last_login_ip": "", "last_login_device": ""}
		if last != nil {
			out["last_login_at"] = last["created_at"]
			out["last_login_ip"] = strOf(last, "ip")
			out["last_login_device"] = strOf(last, "device")
		}
		ckJSON(w, 200, out)
	case "logout":
		ckJSON(w, 200, map[string]any{"ok": true})
	case "stats":
		st := map[string]int{"total": len(d.Cards), "unused": 0, "used": 0, "disabled": 0, "expired": 0, "test": 0}
		for _, row := range d.Cards {
			if ckIsTest(row) {
				st["test"]++
			}
			switch strOf(row, "status") {
			case "unused", "used", "disabled":
				st[strOf(row, "status")]++
			}
			if exp := strOf(row, "expires_at"); exp != "" && exp < nowBj() {
				st["expired"]++
			}
		}
		ckJSON(w, 200, map[string]any{"ok": true, "stats": st})
	case "list":
		q := strings.ToLower(inStr(in, "q", ""))
		status := inStr(in, "status", "")
		page := clampInt(num(in["page"]), 1, 100000, 1)
		size := clampInt(num(in["size"]), 1, 100, 50)
		rows := []map[string]any{}
		for _, row := range d.Cards {
			if status != "" && strOf(row, "status") != status {
				continue
			}
			if q != "" && !strings.Contains(strings.ToLower(strOf(row, "prefix")), q) &&
				!strings.Contains(strings.ToLower(strOf(row, "note")), q) &&
				!strings.Contains(strconv.FormatInt(idOf(row), 10), q) {
				continue
			}
			rows = append(rows, row)
		}
		sort.SliceStable(rows, func(i, j int) bool { return idOf(rows[i]) > idOf(rows[j]) })
		start := (page - 1) * size
		if start > len(rows) {
			start = len(rows)
		}
		end := start + size
		if end > len(rows) {
			end = len(rows)
		}
		cards := []map[string]any{}
		for _, row := range rows[start:end] {
			cards = append(cards, map[string]any{"id": idOf(row), "prefix": row["prefix"], "status": row["status"],
				"note": row["note"], "days": row["days"], "expires_at": row["expires_at"], "created_at": row["created_at"],
				"used_at": row["used_at"], "last_seen_at": row["last_seen_at"], "verify_count": row["verify_count"],
				"kind": strOf(row, "kind"), "test": ckIsTest(row), "tester": strOf(row, "tester"),
				"bound": !ckIsTest(row) && strOf(row, "device_hash") != ""})
		}
		ckJSON(w, 200, map[string]any{"ok": true, "cards": cards, "page": page})
	case "generate", "generate_test":
		n := clampInt(num(in["count"]), 1, 100, 1)
		days := clampInt(num(in["days"]), 1, 3650, 30)
		note := truncRunes(inStr(in, "note", ""), 128)
		isTest := action == "generate_test" || in["test"] == true || num(in["test"]) == 1 ||
			strings.EqualFold(inStr(in, "kind", ""), "test")
		tester := truncRunes(inStr(in, "tester", ""), 32)
		kind := ""
		if isTest {
			kind = "test"
			if note == "" {
				note = "专用测试卡"
				if tester != "" {
					note += "-" + tester
				}
			}
		}
		exp := bjAfter(days)
		keys := []string{}
		for i := 0; i < n; i++ {
			key := ckGen(c.pepper)
			salt := randHexTG(16)
			d.Cards = append(d.Cards, map[string]any{"id": nextID(d.Cards), "prefix": key[:11], "salt": salt,
				"key_hash": hmacHex(c.pepper, salt+"|"+key), "key_enc": ckEncrypt(c.pepper, key),
				"status": "unused", "device_hash": nil, "note": note, "days": int64(days),
				"kind": kind, "test": isTest, "tester": tester, "universal": isTest, "scope": map[bool]string{true: "all", false: ""}[isTest],
				"expires_at": exp, "created_at": nowBj(), "used_at": nil, "last_seen_at": nil, "verify_count": int64(0)})
			keys = append(keys, key)
		}
		c.audit("generate", fmt.Sprintf("count=%d days=%d test=%v tester=%s", n, days, isTest, tester))
		ckJSON(w, 200, map[string]any{"ok": true, "keys": keys, "days": days, "note": note,
			"test": isTest, "kind": kind, "tester": tester})
	case "set_note", "update_note":
		if _, ok := in["note"]; !ok {
			ckJSON(w, 400, map[string]any{"ok": false, "msg": "缺少备注"})
			return
		}
		note := truncRunes(inStr(in, "note", ""), 128)
		row := c.cardByID(id)
		if row == nil {
			ckJSON(w, 404, map[string]any{"ok": false, "msg": "卡密不存在"})
			return
		}
		row["note"] = note
		c.audit(action, fmt.Sprintf("id=%d", id))
		ckJSON(w, 200, map[string]any{"ok": true, "id": id, "note": note})
	case "reveal":
		row := c.cardByID(id)
		if row == nil {
			ckJSON(w, 200, map[string]any{"ok": false, "msg": "卡密不存在"})
			return
		}
		key := ""
		if enc := strOf(row, "key_enc"); enc != "" {
			key = ckDecrypt(c.pepper, enc)
		}
		if key == "" {
			ckJSON(w, 200, map[string]any{"ok": false, "msg": "无法复制，请重新生成"})
			return
		}
		c.audit("reveal", fmt.Sprintf("id=%d", id))
		ckJSON(w, 200, map[string]any{"ok": true, "key": key})
	case "delete":
		c.revokeTokens(id)
		found := false
		keep := d.Cards[:0]
		for _, row := range d.Cards {
			if idOf(row) == id {
				found = true
				continue
			}
			keep = append(keep, row)
		}
		d.Cards = keep
		c.audit("delete", fmt.Sprintf("id=%d", id))
		msg := "已删除"
		if !found {
			msg = "卡密不存在"
		}
		ckJSON(w, 200, map[string]any{"ok": found, "msg": msg})
	case "disable", "enable":
		st := "unused"
		if action == "disable" {
			st = "disabled"
		}
		row := c.cardByID(id)
		if action == "enable" && row != nil && strOf(row, "device_hash") != "" {
			st = "used"
		}
		if row != nil {
			row["status"] = st
		}
		if action == "disable" {
			c.revokeTokens(id)
		}
		c.audit(action, fmt.Sprintf("id=%d", id))
		ckJSON(w, 200, map[string]any{"ok": true, "status": st})
	case "extend":
		days := clampInt(num(in["days"]), 1, 3650, 30)
		row := c.cardByID(id)
		base := time.Now()
		if row != nil {
			if exp := strOf(row, "expires_at"); exp != "" && parseBj(exp).After(base) {
				base = parseBj(exp)
			}
			row["expires_at"] = base.AddDate(0, 0, days).Format("2006-01-02 15:04:05")
			row["days"] = int64(num(row["days"])) + int64(days)
		}
		c.audit("extend", fmt.Sprintf("id=%d", id))
		exp := ""
		if row != nil {
			exp = strOf(row, "expires_at")
		}
		ckJSON(w, 200, map[string]any{"ok": true, "expires_at": exp, "timezone": "Asia/Shanghai"})
	case "set_expiry":
		date := inStr(in, "date", "")
		if _, err := time.Parse("2006-01-02", date); err != nil {
			ckJSON(w, 200, map[string]any{"ok": false, "msg": "日期格式应为 YYYY-MM-DD"})
			return
		}
		if row := c.cardByID(id); row != nil {
			row["expires_at"] = date + " 23:59:59"
		}
		save()
		ckJSON(w, 200, map[string]any{"ok": true, "expires_at": date + " 23:59:59", "timezone": "Asia/Shanghai"})
	case "unbind":
		if row := c.cardByID(id); row != nil {
			row["device_hash"] = nil
			if strOf(row, "status") == "used" {
				row["status"] = "unused"
			}
		}
		c.revokeTokens(id)
		c.audit("unbind", fmt.Sprintf("id=%d", id))
		ckJSON(w, 200, map[string]any{"ok": true})
	case "reactivate":
		var rawIds []int64
		switch v := in["ids"].(type) {
		case []any:
			for _, x := range v {
				rawIds = append(rawIds, int64(num(x)))
			}
		case string:
			for _, s := range strings.Split(v, ",") {
				if n, err := strconv.ParseInt(strings.TrimSpace(s), 10, 64); err == nil {
					rawIds = append(rawIds, n)
				}
			}
		}
		if len(rawIds) == 0 && id > 0 {
			rawIds = []int64{id}
		}
		seen := map[int64]bool{}
		ids := []int64{}
		for _, x := range rawIds {
			if x > 0 && !seen[x] {
				seen[x] = true
				ids = append(ids, x)
			}
		}
		if len(ids) > 100 {
			ids = ids[:100]
		}
		if len(ids) == 0 {
			ckJSON(w, 400, map[string]any{"ok": false, "msg": "缺少 id 或 ids"})
			return
		}
		extDays := clampInt(num(in["days"]), 1, 3650, 30)
		results := []map[string]any{}
		okCount := 0
		for _, cid := range ids {
			card := c.cardByID(cid)
			if card == nil {
				results = append(results, map[string]any{"id": cid, "ok": false, "msg": "卡密不存在"})
				continue
			}
			prevStatus := strOf(card, "status")
			wasBound := strOf(card, "device_hash") != ""
			oldExp := card["expires_at"]
			expired := strOf(card, "expires_at") != "" && parseBj(strOf(card, "expires_at")).Before(time.Now())
			newExp := oldExp
			revoked := c.revokeTokens(cid)
			card["status"] = "unused"
			card["device_hash"] = nil
			card["used_at"] = nil
			if expired {
				newExp = bjAfter(extDays)
				card["expires_at"] = newExp
				card["days"] = int64(num(card["days"])) + int64(extDays)
			}
			c.audit("reactivate", fmt.Sprintf("id=%d prev_status=%s was_bound=%v revoked_tokens=%d old_expires_at=%v new_expires_at=%v",
				cid, prevStatus, map[bool]int{true: 1, false: 0}[wasBound], revoked, oldExp, newExp))
			okCount++
			results = append(results, map[string]any{"id": cid, "ok": true, "msg": "已重新启用，下次校验时重新绑定设备",
				"status": "unused", "bound": false, "prev_status": prevStatus, "was_bound": wasBound,
				"revoked_tokens": revoked, "expired": expired, "old_expires_at": oldExp,
				"expires_at": newExp, "timezone": "Asia/Shanghai"})
		}
		out := map[string]any{"ok": okCount == len(results),
			"msg":     fmt.Sprintf("重新启用成功 %d 张，失败 %d 张", okCount, len(results)-okCount),
			"results": results, "success_count": okCount, "fail_count": len(results) - okCount}
		code := 200
		if len(ids) == 1 {
			if results[0]["ok"] == true {
				out["id"] = results[0]["id"]
				out["status"] = "unused"
				out["expires_at"] = results[0]["expires_at"]
				out["timezone"] = "Asia/Shanghai"
			} else {
				code = 404
			}
		}
		ckJSON(w, code, out)
	case "audit":
		lim := clampInt(num(in["limit"]), 1, 200, 50)
		logs := []map[string]any{}
		for i := len(d.CkAudit) - 1; i >= 0 && len(logs) < lim; i-- {
			row := d.CkAudit[i]
			logs = append(logs, map[string]any{"id": idOf(row), "actor": row["actor"], "action": row["action"],
				"detail": row["detail"], "ip": strOf(row, "ip"), "device": strOf(row, "device"),
				"created_at": row["created_at"]})
		}
		ckJSON(w, 200, map[string]any{"ok": true, "logs": logs})
	case "token_list", "token_create", "token_reveal", "token_disable", "token_enable",
		"token_delete", "token_extend", "token_revoke_issued":
		handleTokenMgmt(w, action, in, c)
	default:
		ckJSON(w, 404, map[string]any{"ok": false, "msg": "未知操作"})
	}
}

// ---------- 手机语音助手（小智）中转 ----------
func xzFail(w http.ResponseWriter, msg string, code int) {
	w.WriteHeader(code)
	writeJSON(w, map[string]any{"ok": false, "error": msg, "server_time": nowBj()})
}
func safeParseJSON(s string) any {
	if s == "" {
		return nil
	}
	var v any
	if json.Unmarshal([]byte(s), &v) != nil {
		return s
	}
	return v
}

// mulawToWav μ-law 8bit -> PCM16 WAV（与 Worker 同算法）
func mulawToWav(mu []byte, sampleRate int) []byte {
	n := len(mu)
	out := make([]byte, 44+n*2)
	copy(out[0:], "RIFF")
	binary.LittleEndian.PutUint32(out[4:], uint32(36+n*2))
	copy(out[8:], "WAVEfmt ")
	binary.LittleEndian.PutUint32(out[16:], 16)
	binary.LittleEndian.PutUint16(out[20:], 1)
	binary.LittleEndian.PutUint16(out[22:], 1)
	binary.LittleEndian.PutUint32(out[24:], uint32(sampleRate))
	binary.LittleEndian.PutUint32(out[28:], uint32(sampleRate*2))
	binary.LittleEndian.PutUint16(out[32:], 2)
	binary.LittleEndian.PutUint16(out[34:], 16)
	copy(out[36:], "data")
	binary.LittleEndian.PutUint32(out[40:], uint32(n*2))
	for i, b := range mu {
		u := ^b
		sign := u & 0x80
		exp := (u >> 4) & 7
		man := u & 0x0f
		v := (int(man)<<3 + 0x84) << exp
		if sign != 0 {
			v = 0x84 - v
		} else {
			v = v - 0x84
		}
		binary.LittleEndian.PutUint16(out[44+i*2:], uint16(int16(v)))
	}
	return out
}

// asrPrivilegedMember：任务群老板（role=admin）或助理（Jarvis，duty 含助理/名为助理）
// 可跨手机 token_hash 消费全部待识别 ASR（电脑端无 Workers AI，靠 Jarvis 本地 sherpa 识别回填）。
// 普通成员与普通手机令牌不特权，仍只看自己 token_hash 的队列。
func asrPrivilegedMember(d *DB, me map[string]any) bool {
	if me == nil {
		return false
	}
	if strOf(me, "role") == "admin" {
		return true
	}
	a := (&tgCtx{d: d}).assistant()
	return a != nil && idOf(a) == idOf(me) && idOf(me) != 0
}

// asrRowVisible：特权者看全部行；其余只看自己 token_hash 的行。
func asrRowVisible(row map[string]any, th string, privileged bool) bool {
	return privileged || strOf(row, "token_hash") == th
}

func handleXiaozhi(w http.ResponseWriter, r *http.Request, action string, body []byte, d *DB, save func()) {
	tgMu.Lock()
	normalizeDB(d)
	tgMu.Unlock()
	in := parseInput(r, body)
	token := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
	if token == "" {
		token = strings.TrimSpace(r.Header.Get("X-Token"))
	}
	if token == "" {
		token = inStr(in, "token", "")
	}
	if len(token) < 16 {
		xzFail(w, "缺少令牌（Authorization: Bearer 手机令牌）", 401)
		return
	}
	th := sha256Hex(token)
	// ASR 特权消费：助理/老板成员令牌可跨 token_hash 处理全部待识别（仅 asr_pending/asr_audio/asr_done）
	asrPriv := asrPrivilegedMember(d, authMember(r, d))
	wait := clampInt(num(in["wait"]), 0, 25, 0)
	if _, ok := in["wait"]; !ok {
		wait = 0
	}
	deadline := time.Now().Add(time.Duration(wait) * time.Second)
	devOf := func() map[string]any {
		for _, row := range d.XzDevices {
			if strOf(row, "token_hash") == th {
				return row
			}
		}
		return nil
	}
	cmdOf := func(id int64) map[string]any {
		for _, row := range d.XzCmds {
			if idOf(row) == id && strOf(row, "token_hash") == th {
				return row
			}
		}
		return nil
	}

	switch action {
	case "cmd":
		name := inStr(in, "name", "")
		if name == "" {
			xzFail(w, "缺少 name", 400)
			return
		}
		args := "{}"
		if a, ok := in["arguments"].(map[string]any); ok {
			b, _ := json.Marshal(a)
			args = string(b)
		}
		if len(args) > 200000 {
			args = args[:200000]
		}
		tgMu.Lock()
		id := nextID(d.XzCmds)
		d.XzCmds = append(d.XzCmds, map[string]any{"id": id, "token_hash": th, "name": name, "args": args,
			"status": "pending", "result": nil, "created_at": nowBj(), "updated_at": nowBj()})
		// 清理两天前指令
		keep := d.XzCmds[:0]
		for _, row := range d.XzCmds {
			if strOf(row, "token_hash") == th && time.Since(parseBj(strOf(row, "created_at"))) > 48*time.Hour {
				continue
			}
			keep = append(keep, row)
		}
		d.XzCmds = keep
		dev := devOf()
		save()
		tgMu.Unlock()
		online := dev != nil && isOnline(strOf(dev, "last_seen"))
		var lastSeen any
		if dev != nil {
			lastSeen = dev["last_seen"]
		}
		if wait <= 0 {
			writeJSON(w, map[string]any{"ok": true, "id": id, "status": "pending", "phone_online": online, "phone_last_seen": lastSeen})
			return
		}
		for {
			tgMu.Lock()
			c := cmdOf(id)
			st, res := "", ""
			if c != nil {
				st, res = strOf(c, "status"), strOf(c, "result")
			}
			tgMu.Unlock()
			if st == "done" {
				writeJSON(w, map[string]any{"ok": true, "id": id, "status": "done", "result": safeParseJSON(res)})
				return
			}
			if !time.Now().Before(deadline) {
				msg := "手机不在线，指令已排队，手机上线自动执行"
				if online {
					msg = "手机已接单还没回结果，用 action=get 继续等"
				}
				writeJSON(w, map[string]any{"ok": true, "id": id, "status": firstNonEmpty(st, "pending"), "phone_online": online, "msg": msg})
				return
			}
			time.Sleep(500 * time.Millisecond)
		}
	case "poll":
		devName := inStr(in, "name", "小智")
		info := "{}"
		if v, ok := in["info"]; ok {
			b, _ := json.Marshal(v)
			info = string(b)
		}
		if len(info) > 2000 {
			info = info[:2000]
		}
		tgMu.Lock()
		if dev := devOf(); dev != nil {
			dev["name"] = devName
			dev["info"] = info
			dev["last_seen"] = nowBj()
		} else {
			d.XzDevices = append(d.XzDevices, map[string]any{"token_hash": th, "name": devName,
				"info": info, "last_seen": nowBj(), "created_at": nowBj()})
		}
		save()
		tgMu.Unlock()
		for {
			tgMu.Lock()
			cmds := []map[string]any{}
			for _, row := range d.XzCmds {
				if strOf(row, "token_hash") == th && strOf(row, "status") == "pending" && len(cmds) < 10 {
					row["status"] = "delivered"
					row["updated_at"] = nowBj()
					args := safeParseJSON(strOf(row, "args"))
					if args == nil {
						args = map[string]any{}
					}
					cmds = append(cmds, map[string]any{"id": idOf(row), "name": row["name"], "arguments": args})
				}
			}
			if len(cmds) > 0 {
				save()
			}
			tgMu.Unlock()
			if len(cmds) > 0 {
				writeJSON(w, map[string]any{"ok": true, "cmds": cmds})
				return
			}
			if !time.Now().Before(deadline) {
				writeJSON(w, map[string]any{"ok": true, "cmds": []any{}})
				return
			}
			time.Sleep(500 * time.Millisecond)
		}
	case "result":
		id := int64(num(in["id"]))
		if id == 0 {
			xzFail(w, "缺少 id", 400)
			return
		}
		res := ""
		if s, ok := in["result"].(string); ok {
			res = s
		} else {
			b, _ := json.Marshal(in["result"])
			if string(b) == "null" {
				b = []byte("{}")
			}
			res = string(b)
		}
		if len(res) > 1500000 {
			b, _ := json.Marshal(map[string]any{"ok": false, "error": "结果过大已截断", "head": res[:100000]})
			res = string(b)
		}
		tgMu.Lock()
		updated := 0
		if c := cmdOf(id); c != nil {
			c["status"] = "done"
			c["result"] = res
			c["updated_at"] = nowBj()
			updated = 1
		}
		if dev := devOf(); dev != nil {
			dev["last_seen"] = nowBj()
		}
		save()
		tgMu.Unlock()
		writeJSON(w, map[string]any{"ok": true, "updated": updated})
	case "get":
		id := int64(num(in["id"]))
		if id == 0 {
			xzFail(w, "缺少 id", 400)
			return
		}
		for {
			tgMu.Lock()
			c := cmdOf(id)
			var st, name, res string
			if c != nil {
				st, name, res = strOf(c, "status"), strOf(c, "name"), strOf(c, "result")
			}
			tgMu.Unlock()
			if c == nil {
				xzFail(w, "指令不存在", 404)
				return
			}
			if st == "done" {
				writeJSON(w, map[string]any{"ok": true, "id": id, "status": "done", "name": name, "result": safeParseJSON(res)})
				return
			}
			if !time.Now().Before(deadline) {
				writeJSON(w, map[string]any{"ok": true, "id": id, "status": st, "name": name})
				return
			}
			time.Sleep(500 * time.Millisecond)
		}
	case "status":
		tgMu.Lock()
		dev := devOf()
		pending := 0
		for _, row := range d.XzCmds {
			if strOf(row, "token_hash") == th && (strOf(row, "status") == "pending" || strOf(row, "status") == "delivered") {
				pending++
			}
		}
		tgMu.Unlock()
		out := map[string]any{"ok": true, "phone_online": false, "phone_name": nil, "phone_last_seen": nil,
			"phone_info": nil, "pending": pending, "asr_available": false, "asr_model": nil}
		if dev != nil {
			out["phone_online"] = isOnline(strOf(dev, "last_seen"))
			out["phone_name"] = dev["name"]
			out["phone_last_seen"] = dev["last_seen"]
			out["phone_info"] = safeParseJSON(strOf(dev, "info"))
		}
		writeJSON(w, out)
	case "asr":
		b64 := strings.Join(strings.Fields(inStr(in, "audio_b64", "")), "")
		fmt_ := inStr(in, "format", "wav")
		ct := r.Header.Get("Content-Type")
		if strings.HasPrefix(ct, "audio/") && len(body) >= 100 {
			if fmt_ == "mulaw" {
				b64 = base64.StdEncoding.EncodeToString(mulawToWav(body, 16000))
			} else {
				b64 = base64.StdEncoding.EncodeToString(body)
			}
		} else if fmt_ == "mulaw" && b64 != "" {
			if raw, err := base64.StdEncoding.DecodeString(b64); err == nil {
				b64 = base64.StdEncoding.EncodeToString(mulawToWav(raw, 16000))
			}
		}
		if len(b64) < 100 {
			xzFail(w, "缺少 audio_b64（整句 WAV 的 base64）", 400)
			return
		}
		if len(b64) > 1200000 {
			xzFail(w, "音频过大（单句请控制在 15 秒内）", 413)
			return
		}
		langRaw := inStr(in, "language", "zh")
		language := "zh"
		if strings.HasPrefix(langRaw, "en") {
			language = "en"
		} else if strings.HasPrefix(langRaw, "yue") || langRaw == "zh-HK" {
			language = "yue"
		}
		// 电脑端无 Workers AI：与 Worker 未开通 AI 同语义，入队等主控识别
		tgMu.Lock()
		keep := d.XzAsr[:0]
		for _, row := range d.XzAsr {
			if strOf(row, "token_hash") == th && time.Since(parseBj(strOf(row, "created_at"))) > 48*time.Hour {
				continue
			}
			keep = append(keep, row)
		}
		d.XzAsr = keep
		id := nextID(d.XzAsr)
		d.XzAsr = append(d.XzAsr, map[string]any{"id": id, "token_hash": th, "audio_b64": b64,
			"format": fmt_, "language": language, "status": "pending", "text": nil, "msg": nil,
			"created_at": nowBj(), "updated_at": nowBj()})
		save()
		tgMu.Unlock()
		writeJSON(w, map[string]any{"ok": true, "queued": true, "id": id, "msg": "服务器语音识别未开通，音频已入队等主控识别"})
	case "asr_pending":
		tgMu.Lock()
		rows := []map[string]any{}
		for _, row := range d.XzAsr {
			if asrRowVisible(row, th, asrPriv) && strOf(row, "status") == "pending" && len(rows) < 20 {
				rows = append(rows, map[string]any{"id": idOf(row), "format": row["format"],
					"language": row["language"], "status": row["status"], "msg": row["msg"],
					"created_at": row["created_at"], "b64_len": len(strOf(row, "audio_b64"))})
			}
		}
		tgMu.Unlock()
		writeJSON(w, map[string]any{"ok": true, "pending": rows, "count": len(rows), "privileged": asrPriv})
	case "asr_audio":
		id := int64(num(in["id"]))
		if id == 0 {
			xzFail(w, "缺少 id", 400)
			return
		}
		tgMu.Lock()
		var out map[string]any
		for _, row := range d.XzAsr {
			if idOf(row) == id && asrRowVisible(row, th, asrPriv) {
				out = map[string]any{"ok": true, "id": id, "audio_b64": row["audio_b64"],
					"format": row["format"], "language": row["language"], "status": row["status"],
					"created_at": row["created_at"]}
			}
		}
		tgMu.Unlock()
		if out == nil {
			xzFail(w, "音频不存在", 404)
			return
		}
		writeJSON(w, out)
	case "asr_done":
		id := int64(num(in["id"]))
		if id == 0 {
			xzFail(w, "缺少 id", 400)
			return
		}
		text := inStr(in, "text", "")
		failed := in["failed"] == true || text == ""
		tgMu.Lock()
		updated := 0
		for _, row := range d.XzAsr {
			if idOf(row) == id && asrRowVisible(row, th, asrPriv) && strOf(row, "status") == "pending" {
				if failed {
					row["status"] = "failed"
				} else {
					row["status"] = "done"
				}
				if text == "" {
					row["text"] = nil
				} else {
					row["text"] = text
				}
				row["msg"] = inStr(in, "msg", "")
				row["audio_b64"] = ""
				row["updated_at"] = nowBj()
				updated = 1
			}
		}
		save()
		tgMu.Unlock()
		writeJSON(w, map[string]any{"ok": true, "updated": updated})
	case "asr_result":
		id := int64(num(in["id"]))
		if id == 0 {
			xzFail(w, "缺少 id", 400)
			return
		}
		tgMu.Lock()
		var out map[string]any
		for _, row := range d.XzAsr {
			if idOf(row) == id && strOf(row, "token_hash") == th {
				out = map[string]any{"ok": true, "id": id, "status": row["status"],
					"text": strOf(row, "text"), "msg": strOf(row, "msg")}
			}
		}
		tgMu.Unlock()
		if out == nil {
			xzFail(w, "音频不存在", 404)
			return
		}
		writeJSON(w, out)
	case "voice_wait":
		after := int64(num(in["after"]))
		for {
			tgMu.Lock()
			rows := []map[string]any{}
			for _, row := range d.Voice {
				if strOf(row, "token_hash") == th && idOf(row) > after && strOf(row, "status") == "pending" && len(rows) < 20 {
					rows = append(rows, map[string]any{"id": idOf(row), "text": row["text"],
						"agent_name": row["agent_name"], "status": row["status"], "created_at": row["created_at"]})
				}
			}
			tgMu.Unlock()
			if len(rows) > 0 {
				writeJSON(w, map[string]any{"ok": true, "voice": rows, "count": len(rows),
					"last_id": rows[len(rows)-1]["id"]})
				return
			}
			if !time.Now().Before(deadline) {
				writeJSON(w, map[string]any{"ok": true, "voice": []any{}, "count": 0, "last_id": after})
				return
			}
			time.Sleep(500 * time.Millisecond)
		}
	case "voice_ack":
		id := int64(num(in["id"]))
		if id == 0 {
			xzFail(w, "缺少 id", 400)
			return
		}
		tgMu.Lock()
		updated := 0
		for _, row := range d.Voice {
			if idOf(row) == id && strOf(row, "token_hash") == th {
				row["status"] = "done"
				updated = 1
			}
		}
		save()
		tgMu.Unlock()
		writeJSON(w, map[string]any{"ok": true, "updated": updated})
	default:
		xzFail(w, "未知操作：cmd/poll/result/get/status/asr/asr_pending/asr_audio/asr_done/asr_result/voice_wait/voice_ack", 404)
	}
}
