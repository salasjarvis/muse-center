package main

// 成员网页配置调用环境：7名成员各一个隔离环境。
// - 配置页 /env/<slug>，效果页 /env/<slug>/effect，总览 /env/
// - 配置数据按成员分目录隔离：数据/成员环境/<slug>/config.json，只有本人（或老板 admin）可读改
// - 效果互相可见：任意有效成员令牌可看所有人效果（只含 effect 公开段，不含 private 段）
// - 可调用：POST /api/env/<slug>/invoke（本人）ping/echo/set_status，调用日志隔离存放
// - 令牌不进页面/配置：页面只让成员在本机输入自己令牌存 sessionStorage；配置拒绝 token/secret/password/key 类字段

import (
	"encoding/json"
	"fmt"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

type envMember struct {
	Slug string
	Name string
	Role string
}

var envMembers = []envMember{
	{"fengchu", "凤雏", "项目经理"},
	{"wolong", "卧龙", "技术部长"},
	{"yanliang", "颜良", "技术组"},
	{"wenchou", "文丑", "技术组"},
	{"panfeng", "潘凤", "测试验证"},
	{"zilong", "子龙", "技术组"},
	{"machao", "马超", "测试验证"},
}

var envMu sync.Mutex

func envBySlug(slug string) *envMember {
	for i := range envMembers {
		if envMembers[i].Slug == slug {
			return &envMembers[i]
		}
	}
	return nil
}

func envDir(slug string) string {
	return filepath.Join(cfg.DataDir, "成员环境", slug)
}

func envDefaultConfig(m *envMember) map[string]any {
	return map[string]any{
		"effect": map[string]any{
			"title":   m.Name + "的环境",
			"color":   "#07c160",
			"status":  "待配置",
			"note":    "",
			"widgets": []any{},
		},
		"private": map[string]any{},
	}
}

func envLoadConfig(m *envMember) map[string]any {
	b, err := os.ReadFile(filepath.Join(envDir(m.Slug), "config.json"))
	if err != nil {
		return envDefaultConfig(m)
	}
	var c map[string]any
	if json.Unmarshal(b, &c) != nil || c == nil {
		return envDefaultConfig(m)
	}
	if _, ok := c["effect"].(map[string]any); !ok {
		c["effect"] = envDefaultConfig(m)["effect"]
	}
	if _, ok := c["private"].(map[string]any); !ok {
		c["private"] = map[string]any{}
	}
	return c
}

func envSaveConfig(m *envMember, c map[string]any) error {
	envMu.Lock()
	defer envMu.Unlock()
	if err := os.MkdirAll(envDir(m.Slug), 0755); err != nil {
		return err
	}
	b, _ := json.MarshalIndent(c, "", " ")
	tmp := filepath.Join(envDir(m.Slug), "config.json.tmp")
	if err := os.WriteFile(tmp, b, 0644); err != nil {
		return err
	}
	return os.Rename(tmp, filepath.Join(envDir(m.Slug), "config.json"))
}

// 拒绝把令牌/密钥类字段存进配置（防泄露到效果页或备份）
func envHasSecretKey(v any) bool {
	switch t := v.(type) {
	case map[string]any:
		for k, val := range t {
			lk := strings.ToLower(k)
			if strings.Contains(lk, "token") || strings.Contains(lk, "secret") ||
				strings.Contains(lk, "password") || strings.Contains(lk, "passwd") ||
				lk == "key" || strings.HasSuffix(lk, "_key") || strings.Contains(lk, "令牌") || strings.Contains(lk, "密码") {
				return true
			}
			if envHasSecretKey(val) {
				return true
			}
		}
	case []any:
		for _, e := range t {
			if envHasSecretKey(e) {
				return true
			}
		}
	}
	return false
}

func envEffectView(m *envMember) map[string]any {
	c := envLoadConfig(m)
	eff, _ := c["effect"].(map[string]any)
	updated := ""
	if fi, err := os.Stat(filepath.Join(envDir(m.Slug), "config.json")); err == nil {
		updated = fi.ModTime().Format("2006-01-02 15:04:05")
	}
	return map[string]any{
		"slug": m.Slug, "name": m.Name, "role": m.Role,
		"effect": eff, "updated_at": updated,
		"config_url": "/env/" + m.Slug, "effect_url": "/env/" + m.Slug + "/effect",
	}
}

// envAuth 返回当前成员；admin（老板）可操作全部
func envAuth(r *http.Request) (me map[string]any, isAdmin bool) {
	tgMu.Lock()
	defer tgMu.Unlock()
	me = authMember(r, &db)
	if me == nil {
		me = authUniversalTestToken(r, &db)
	}
	if me == nil {
		return nil, false
	}
	return me, strOf(me, "role") == "admin"
}

func envIsOwner(me map[string]any, isAdmin bool, m *envMember) bool {
	return isAdmin || strOf(me, "name") == m.Name
}

func handleEnv(w http.ResponseWriter, r *http.Request, p string, body []byte) bool {
	// 网页壳（无数据，令牌由成员在本机页面输入）
	if p == "/env" || p == "/env/" || strings.HasPrefix(p, "/env/") {
		w.Header().Set("Content-Type", "text/html;charset=utf-8")
		w.Write([]byte(envHTML))
		return true
	}
	if !strings.HasPrefix(p, "/api/env") {
		return false
	}
	me, isAdmin := envAuth(r)
	if me == nil {
		w.WriteHeader(401)
		writeJSON(w, map[string]any{"ok": false, "msg": "需成员令牌（Authorization: Bearer <自己的令牌>）"})
		return true
	}
	rest := strings.Trim(strings.TrimPrefix(p, "/api/env"), "/")
	if rest == "" || rest == "list" {
		var list []map[string]any
		for i := range envMembers {
			list = append(list, envEffectView(&envMembers[i]))
		}
		writeJSON(w, map[string]any{"ok": true, "me": strOf(me, "name"), "envs": list,
			"note": "效果互相可见；配置只有本人可改"})
		return true
	}
	parts := strings.Split(rest, "/")
	if isTestTokenMember(me) && !(len(parts) >= 2 && parts[1] == "emulator" &&
		(parts[0] == "panfeng" || parts[0] == "machao")) {
		w.WriteHeader(403)
		writeJSON(w, map[string]any{"ok": false, "msg": "通用测试令牌只限验机模拟器入口 /api/env/<panfeng|machao>/emulator"})
		return true
	}
	m := envBySlug(parts[0])
	if m == nil || len(parts) < 2 || len(parts) > 3 {
		w.WriteHeader(404)
		writeJSON(w, map[string]any{"ok": false, "msg": "环境不存在"})
		return true
	}
	// 潘凤、马超共用模拟器“验机测试”：/api/env/<panfeng|machao>/emulator[/upload]
	if (m.Slug == "panfeng" || m.Slug == "machao") && parts[1] == "emulator" {
		handlePanfengEmulator(w, r, me, isAdmin, parts, body)
		return true
	}
	if len(parts) != 2 {
		w.WriteHeader(404)
		writeJSON(w, map[string]any{"ok": false, "msg": "环境不存在"})
		return true
	}
	switch parts[1] {
	case "effect":
		// 效果互相可见：任意有效成员可看
		writeJSON(w, map[string]any{"ok": true, "env": envEffectView(m)})
	case "config":
		if !envIsOwner(me, isAdmin, m) {
			w.WriteHeader(403)
			writeJSON(w, map[string]any{"ok": false, "msg": "配置隔离：只能看/改自己的配置，效果页可互相看"})
			return true
		}
		if r.Method == "POST" {
			if len(body) > 64<<10 {
				w.WriteHeader(413)
				writeJSON(w, map[string]any{"ok": false, "msg": "配置过大（上限64KB）"})
				return true
			}
			var c map[string]any
			if json.Unmarshal(body, &c) != nil || c == nil {
				w.WriteHeader(400)
				writeJSON(w, map[string]any{"ok": false, "msg": "配置须为JSON对象"})
				return true
			}
			if envHasSecretKey(c) {
				w.WriteHeader(400)
				writeJSON(w, map[string]any{"ok": false, "msg": "配置里不许存令牌/密码/密钥类字段"})
				return true
			}
			if _, ok := c["effect"].(map[string]any); !ok {
				c["effect"] = envDefaultConfig(m)["effect"]
			}
			if _, ok := c["private"].(map[string]any); !ok {
				c["private"] = map[string]any{}
			}
			if err := envSaveConfig(m, c); err != nil {
				w.WriteHeader(500)
				writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
				return true
			}
			writeJSON(w, map[string]any{"ok": true, "env": envEffectView(m)})
			return true
		}
		writeJSON(w, map[string]any{"ok": true, "slug": m.Slug, "name": m.Name, "config": envLoadConfig(m)})
	case "invoke":
		if r.Method != "POST" {
			w.WriteHeader(405)
			writeJSON(w, map[string]any{"ok": false, "msg": "用POST调用"})
			return true
		}
		if !envIsOwner(me, isAdmin, m) {
			w.WriteHeader(403)
			writeJSON(w, map[string]any{"ok": false, "msg": "调用隔离：只能调用自己的环境"})
			return true
		}
		var in struct {
			Action string         `json:"action"`
			Args   map[string]any `json:"args"`
		}
		json.Unmarshal(body, &in)
		if envHasSecretKey(in.Args) {
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "调用参数不许带令牌/密码/密钥类字段"})
			return true
		}
		var result any
		switch in.Action {
		case "ping":
			result = map[string]any{"pong": true, "env": m.Slug, "time": time.Now().Format("2006-01-02 15:04:05")}
		case "echo":
			result = in.Args
		case "set_status":
			c := envLoadConfig(m)
			eff, _ := c["effect"].(map[string]any)
			if s, ok := in.Args["status"].(string); ok && len([]rune(s)) <= 60 {
				eff["status"] = s
			}
			if s, ok := in.Args["note"].(string); ok && len([]rune(s)) <= 500 {
				eff["note"] = s
			}
			c["effect"] = eff
			if err := envSaveConfig(m, c); err != nil {
				w.WriteHeader(500)
				writeJSON(w, map[string]any{"ok": false, "msg": err.Error()})
				return true
			}
			result = envEffectView(m)
		case "get_effect":
			result = envEffectView(m)
		default:
			w.WriteHeader(400)
			writeJSON(w, map[string]any{"ok": false, "msg": "action只支持 ping/echo/set_status/get_effect"})
			return true
		}
		envLogInvoke(m, strOf(me, "name"), in.Action)
		writeJSON(w, map[string]any{"ok": true, "action": in.Action, "result": result})
	case "logs":
		if !envIsOwner(me, isAdmin, m) {
			w.WriteHeader(403)
			writeJSON(w, map[string]any{"ok": false, "msg": "日志隔离：只能看自己的"})
			return true
		}
		b, _ := os.ReadFile(filepath.Join(envDir(m.Slug), "invocations.log"))
		lines := strings.Split(strings.TrimSpace(string(b)), "\n")
		if len(lines) > 50 {
			lines = lines[len(lines)-50:]
		}
		writeJSON(w, map[string]any{"ok": true, "logs": lines})
	default:
		w.WriteHeader(404)
		writeJSON(w, map[string]any{"ok": false, "msg": "未知环境接口"})
	}
	return true
}

func envLogInvoke(m *envMember, who, action string) {
	envMu.Lock()
	defer envMu.Unlock()
	os.MkdirAll(envDir(m.Slug), 0755)
	f, err := os.OpenFile(filepath.Join(envDir(m.Slug), "invocations.log"), os.O_CREATE|os.O_APPEND|os.O_WRONLY, 0644)
	if err == nil {
		fmt.Fprintf(f, "%s %s %s\n", time.Now().Format("2006-01-02 15:04:05"), who, action)
		f.Close()
	}
	// 日志封顶约256KB，超了截断保留尾部
	p := filepath.Join(envDir(m.Slug), "invocations.log")
	if fi, err := os.Stat(p); err == nil && fi.Size() > 256<<10 {
		b, _ := os.ReadFile(p)
		os.WriteFile(p, b[len(b)/2:], 0644)
	}
}

const envHTML = `<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>成员环境</title>
<style>
*{box-sizing:border-box}body{margin:0;font-family:-apple-system,"PingFang SC","Microsoft YaHei",sans-serif;background:#f7f7f7;color:#111}
header{background:#fff;padding:16px;border-bottom:1px solid #e5e5e5}h1{font-size:20px;margin:0}
main{max-width:760px;margin:0 auto;padding:16px}
.card{background:#fff;border-radius:12px;padding:16px;margin-bottom:12px}
input,textarea{width:100%;padding:10px;border:1px solid #ddd;border-radius:8px;font-size:15px;margin:6px 0}
button{background:#07c160;color:#fff;border:0;border-radius:8px;padding:10px 18px;font-size:15px;cursor:pointer}
button:active{opacity:.8}.muted{color:#555;font-size:13px}.dot{display:inline-block;width:10px;height:10px;border-radius:50%;margin-right:6px}
a{color:#07c160;text-decoration:none}.row{display:flex;justify-content:space-between;align-items:center;gap:8px}
pre{background:#111;color:#eee;padding:12px;border-radius:8px;overflow:auto;font-size:13px}
</style></head><body>
<header><h1 id="t">成员环境</h1><div class="muted">配置各自隔离 · 效果互相可见 · 令牌只存本机浏览器</div></header>
<main>
<div class="card"><label>我的成员令牌</label>
<input id="tok" type="password" placeholder="粘贴自己的令牌">
<button onclick="saveTok()">保存并加载</button> <span class="muted" id="me"></span></div>
<div id="list"></div>
<div class="card" id="mine" style="display:none"><h3>我的配置（只有我能改）</h3>
<label>标题</label><input id="title"><label>状态</label><input id="status">
<label>主题色</label><input id="color" type="color"><label>说明</label><textarea id="note" rows="3"></textarea>
<button onclick="saveCfg()">保存配置</button> <button onclick="invokePing()">调用 ping</button>
<pre id="out"></pre></div>
</main>
<script>
var parts=location.pathname.split('/').filter(Boolean); // env[,slug[,effect]]
var slug=parts[1]||'';
function tok(){return sessionStorage.getItem('env_token')||''}
function saveTok(){sessionStorage.setItem('env_token',document.getElementById('tok').value.trim());load()}
function api(path,opt){opt=opt||{};opt.headers={'Authorization':'Bearer '+tok(),'Content-Type':'application/json'};
 return fetch(path,opt).then(function(r){return r.json()})}
function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,function(c){return{'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]})}
function load(){
 if(!tok())return;
 api('/api/env/list').then(function(d){
  if(!d.ok){document.getElementById('me').textContent=d.msg||'令牌不对';return}
  document.getElementById('me').textContent='我是 '+d.me;
  document.getElementById('list').innerHTML=d.envs.map(function(e){
   var f=e.effect||{};
   return '<div class="card"><div class="row"><b><span class="dot" style="background:'+esc(f.color||'#07c160')+'"></span>'+esc(e.name)+' · '+esc(e.role)+'</b><a href="'+e.effect_url+'">效果页</a></div>'+
   '<div>'+esc(f.title||'')+'</div><div class="muted">状态：'+esc(f.status||'')+' '+(e.updated_at?'· 更新 '+esc(e.updated_at):'')+'</div>'+
   (f.note?'<div>'+esc(f.note)+'</div>':'')+'</div>'}).join('');
  var mine=d.envs.filter(function(e){return e.name===d.me})[0];
  if(mine && (!slug||slug===mine.slug)){
   document.getElementById('mine').style.display='block';
   window._slug=mine.slug;
   api('/api/env/'+mine.slug+'/config').then(function(c){
    if(c.ok){var f=c.config.effect||{};title.value=f.title||'';status.value=f.status||'';
     color.value=f.color||'#07c160';note.value=f.note||'';window._cfg=c.config}});
  }
 });
}
function saveCfg(){var c=window._cfg||{effect:{},private:{}};
 c.effect=Object.assign({},c.effect,{title:title.value,status:status.value,color:color.value,note:note.value});
 api('/api/env/'+window._slug+'/config',{method:'POST',body:JSON.stringify(c)}).then(function(d){
  out.textContent=JSON.stringify(d,null,1);load()})}
function invokePing(){api('/api/env/'+window._slug+'/invoke',{method:'POST',body:JSON.stringify({action:'ping'})})
 .then(function(d){out.textContent=JSON.stringify(d,null,1)})}
if(slug)document.getElementById('t').textContent='成员环境 · '+slug;
load();
</script></body></html>`
