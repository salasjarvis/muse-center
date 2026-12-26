//go:build windows

package main

import (
	"encoding/json"
	"fmt"
	"os"
	"runtime"
	"sync"

	webview2 "github.com/jchv/go-webview2"
)

// runDesktopWindow 打开真桌面窗口（WebView2 内嵌界面，不弹浏览器）。
// 返回 false 表示 WebView2 运行时不可用，调用方回退浏览器模式。
// 窗口关闭后返回 true，调用方随之关服务退出。
func runDesktopWindow(url string) bool {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	w := webview2.NewWithOptions(webview2.WebViewOptions{
		AutoFocus: true,
		WindowOptions: webview2.WindowOptions{
			Title:  "Muse中心电脑版 v" + version,
			Width:  1280,
			Height: 860,
			Center: true,
		},
	})
	if w == nil {
		return false
	}
	defer w.Destroy()
	w.SetSize(1024, 680, webview2.HintMin)
	w.Navigate(url)
	w.Run()
	return true
}

// openQuotaWindow 为单个账号打开独立数据目录的 WebView2 窗口登录 muse.ai，
// 登录后在窗口内同源 fetch 查询额度（Cookie 由 WebView2 自动携带，不读取、
// 不导出 Cookie）。结果经 Bind 回传；用户关窗则返回 nil。
func openQuotaWindow(accountID, name, dataPath string) (*webviewQuotaPayload, error) {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := os.MkdirAll(dataPath, 0700); err != nil {
		return nil, fmt.Errorf("创建账号独立数据目录失败：%v", err)
	}
	w := webview2.NewWithOptions(webview2.WebViewOptions{
		AutoFocus: true,
		DataPath:  dataPath,
		WindowOptions: webview2.WindowOptions{
			Title:  "登录并读取额度 - " + name,
			Width:  980,
			Height: 760,
			Center: true,
		},
	})
	if w == nil {
		return nil, fmt.Errorf("WebView2 运行时不可用，请改用粘贴 Cookie 方案")
	}
	defer w.Destroy()

	var mu sync.Mutex
	var result *webviewQuotaPayload
	_ = w.Bind("quotaDone", func(payload string) {
		var p webviewQuotaPayload
		if json.Unmarshal([]byte(payload), &p) == nil {
			mu.Lock()
			if result == nil {
				cp := p
				result = &cp
			}
			mu.Unlock()
		}
		w.Terminate()
	})
	w.Init(quotaWindowScript)
	w.Navigate("https://muse.ai/")
	w.Run()
	mu.Lock()
	defer mu.Unlock()
	return result, nil
}

// 窗口内脚本：只在 muse.ai 域运行；未登录时提示并轮询，登录后调
// auth/check + next-action 额度接口，失败时尝试从首页脚本发现新 action id。
const quotaWindowScript = `
(function(){
  if (location.hostname !== 'muse.ai') return;
  if (window.__quotaRunning) return;
  window.__quotaRunning = true;
  var ACTION = '40e0249eeae158685b6a8d0c3b203f53dd4f2c7d63';
  var done = false;
  function overlay(text){
    try{
      var d = document.getElementById('__quota_tip');
      if(!d){ d=document.createElement('div'); d.id='__quota_tip';
        d.style.cssText='position:fixed;left:16px;right:16px;bottom:16px;z-index:2147483647;background:#2d1b4e;color:#fff;padding:14px 18px;border-radius:14px;font-size:15px;line-height:1.6;box-shadow:0 8px 30px rgba(0,0,0,.4)';
        (document.body||document.documentElement).appendChild(d); }
      d.textContent = text;
    }catch(e){}
  }
  function finish(payload){
    if(done) return; done = true;
    overlay(payload.ok ? '登录成功，额度已读取，窗口即将自动关闭。' : ('读取失败：'+(payload.msg||'')+' 窗口即将关闭，可改用粘贴 Cookie。'));
    var tries = 0;
    (function send(){
      if (typeof window.quotaDone === 'function') { window.quotaDone(JSON.stringify(payload)); }
      else if (++tries < 50) { setTimeout(send, 200); }
    })();
  }
  function postAction(id){
    return fetch('/', {method:'POST', credentials:'same-origin',
      headers:{'Accept':'text/x-component','Content-Type':'text/plain;charset=UTF-8','next-action':id},
      body:'[{"includeAgreement":true}]'})
      .then(function(r){ return r.text().then(function(t){ return {status:r.status, body:t}; }); });
  }
  function looksOk(body){ return body && (body.indexOf('percentUsed')>=0 || body.indexOf('quotaStatus')>=0 || body.indexOf('UNLIMITED')>=0); }
  function discover(){
    return fetch('/', {credentials:'same-origin'}).then(function(r){return r.text();}).then(function(html){
      var paths = [], re = /\/_next\/static\/[^"']+\.js/g, m;
      while((m = re.exec(html)) && paths.length < 12){ if(paths.indexOf(m[0])<0) paths.push(m[0]); }
      var i = 0;
      function next(){
        if(i >= paths.length) return Promise.resolve('');
        return fetch(paths[i++], {credentials:'same-origin'}).then(function(r){return r.text();}).then(function(js){
          var pos = js.indexOf('fetchSubscriptionAction');
          if(pos >= 0){
            var slice = js.slice(Math.max(0,pos-220), pos);
            var ref = slice.lastIndexOf('createServerReference');
            if(ref >= 0) slice = slice.slice(ref);
            var parts = slice.split('"');
            for(var k=parts.length-1;k>=0;k--){
              if(parts[k].length>=32 && parts[k].length<=64 && /^[0-9a-fA-F]+$/.test(parts[k])) return parts[k];
            }
          }
          return next();
        }).catch(function(){ return next(); });
      }
      return next();
    }).catch(function(){ return ''; });
  }
  function query(){
    return postAction(ACTION).then(function(r){
      if(r.status===401 || r.status===403){ finish({ok:false,code:'auth',msg:'登录已过期或被拦截（HTTP '+r.status+'）'}); return; }
      if(r.status===429 || r.status>=500){ finish({ok:false,code:'action',msg:'额度接口暂时不可用（HTTP '+r.status+'）'}); return; }
      if(looksOk(r.body)){ finish({ok:true,actionStatus:r.status,body:r.body}); return; }
      return discover().then(function(fresh){
        if(!fresh || fresh===ACTION){ finish({ok:true,actionStatus:r.status,body:r.body}); return; }
        return postAction(fresh).then(function(r2){ finish({ok:true,actionStatus:r2.status,body:r2.body}); });
      });
    }).catch(function(e){ finish({ok:false,code:'network',msg:'额度接口请求失败（网络）：'+e}); });
  }
  function check(){
    if(done) return;
    fetch('/api/auth/check', {method:'POST', credentials:'same-origin',
      headers:{'Content-Type':'application/json','Accept':'application/json'}, body:'{}'})
    .then(function(r){ return r.text().then(function(t){ return {status:r.status, body:t}; }); })
    .then(function(r){
      var ok = false;
      try{ ok = JSON.parse(r.body).ok === true; }catch(e){}
      if(ok){ overlay('已登录，正在读取额度…'); query(); }
      else {
        overlay('请在这个窗口里登录该账号。登录成功后会自动读取额度并关闭窗口；若已登录仍停留在此，请关闭窗口改用粘贴 Cookie。');
        setTimeout(check, 3000);
      }
    })
    .catch(function(){ overlay('网络连接中…请稍候，或先完成登录。'); setTimeout(check, 3000); });
  }
  if(document.readyState === 'loading'){ document.addEventListener('DOMContentLoaded', function(){ setTimeout(check, 600); }); }
  else { setTimeout(check, 600); }
})();
`

// openQuadWindow 叠话单格：该账号独立数据目录打开 muse.ai，自动填入
// 一句话并发送，观察回复文本增长、稳定后回传。窗口可见，未登录时提示
// 用户先登录，登录后自动继续。结果经 Bind 回传；用户关窗返回 nil。
func openQuadWindow(accountID, name, dataPath, prompt string) (*webviewQuadPayload, error) {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	if err := os.MkdirAll(dataPath, 0700); err != nil {
		return nil, fmt.Errorf("创建账号独立数据目录失败：%v", err)
	}
	w := webview2.NewWithOptions(webview2.WebViewOptions{
		AutoFocus: true,
		DataPath:  dataPath,
		WindowOptions: webview2.WindowOptions{
			Title:  "叠话 - " + name,
			Width:  760,
			Height: 640,
			Center: true,
		},
	})
	if w == nil {
		return nil, fmt.Errorf("WebView2 运行时不可用，叠话发送需要 Windows 电脑版窗口")
	}
	defer w.Destroy()
	var mu sync.Mutex
	var result *webviewQuadPayload
	_ = w.Bind("quadDone", func(payload string) {
		var p webviewQuadPayload
		if json.Unmarshal([]byte(payload), &p) == nil {
			mu.Lock()
			if result == nil {
				cp := p
				result = &cp
			}
			mu.Unlock()
		}
		w.Terminate()
	})
	promptJSON, _ := json.Marshal(prompt)
	w.Init("window.__quadPrompt = " + string(promptJSON) + ";\n" + quadWindowScript)
	w.Navigate("https://muse.ai/")
	w.Run()
	mu.Lock()
	defer mu.Unlock()
	return result, nil
}

const quadWindowScript = `
(function(){
  if (location.hostname !== 'muse.ai') return;
  if (window.__quadRunning) return;
  window.__quadRunning = true;
  var prompt = window.__quadPrompt || '';
  var done = false, sent = false, beforeText = '', lastText = '', lastChange = 0, sentAt = 0;
  function overlay(text){
    try{
      var d = document.getElementById('__quad_tip');
      if(!d){ d=document.createElement('div'); d.id='__quad_tip';
        d.style.cssText='position:fixed;left:16px;right:16px;bottom:16px;z-index:2147483647;background:#2d1b4e;color:#fff;padding:14px 18px;border-radius:14px;font-size:15px;line-height:1.6;box-shadow:0 8px 30px rgba(0,0,0,.4)';
        (document.body||document.documentElement).appendChild(d); }
      d.textContent = text;
    }catch(e){}
  }
  function finish(payload){
    if(done) return; done = true;
    overlay(payload.ok ? '回复已收到，窗口即将自动关闭。' : ('叠话发送失败：'+(payload.msg||'')+' 窗口即将关闭，可回叠话页重试。'));
    var tries = 0;
    (function send(){
      if (typeof window.quadDone === 'function') { window.quadDone(JSON.stringify(payload)); }
      else if (++tries < 50) { setTimeout(send, 200); }
    })();
  }
  function composer(){
    var els = document.querySelectorAll('textarea, [contenteditable="true"], [contenteditable=""]');
    var best = null;
    for (var i=0;i<els.length;i++){
      var e = els[i], r = e.getBoundingClientRect();
      if (r.width < 80 || r.height < 10) continue;
      var hint = ((e.getAttribute('placeholder')||'') + ' ' + (e.getAttribute('aria-label')||'')).toLowerCase();
      if (!best || /message|send|输入|消息|发送|ask|chat/.test(hint)) best = e;
    }
    return best;
  }
  function pageText(){
    var main = document.querySelector('main') || document.body;
    return (main ? (main.innerText || '') : '').replace(/\s+\n/g,'\n').trim();
  }
  function setValue(e, text){
    e.focus();
    if (e.tagName === 'TEXTAREA' || e.tagName === 'INPUT'){
      var proto = e.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
      var setter = Object.getOwnPropertyDescriptor(proto, 'value').set;
      setter.call(e, text);
      e.dispatchEvent(new Event('input', {bubbles:true}));
      e.dispatchEvent(new Event('change', {bubbles:true}));
    } else {
      document.execCommand('selectAll', false, null);
      document.execCommand('insertText', false, text);
      e.dispatchEvent(new InputEvent('input', {bubbles:true, data:text}));
    }
  }
  function clickSend(e){
    var btns = document.querySelectorAll('button');
    for (var i=0;i<btns.length;i++){
      var b = btns[i];
      var label = ((b.getAttribute('aria-label')||'') + ' ' + (b.title||'') + ' ' + (b.innerText||'')).trim();
      if (/^(send|发送|提交)$/i.test(label) || /send message|发送消息/i.test(label)){
        if (!b.disabled){ b.click(); return true; }
      }
    }
    // 找不到发送按钮就按 Enter（多数聊天框 Enter 发送）
    ['keydown','keypress','keyup'].forEach(function(t){
      e.dispatchEvent(new KeyboardEvent(t, {key:'Enter', code:'Enter', keyCode:13, which:13, bubbles:true}));
    });
    return true;
  }
  function replyText(now){
    var t = now;
    if (beforeText && t.indexOf(beforeText) === 0) t = t.slice(beforeText.length).trim();
    // 去掉自己发出的那句和常见界面字样
    var idx = t.indexOf(prompt);
    if (idx >= 0) t = t.slice(idx + prompt.length).trim();
    return t.replace(/^(Muse|Jarvis|Assistant|助手)\s*/i,'').trim();
  }
  function watch(){
    if (done) return;
    var now = pageText();
    var reply = replyText(now);
    if (reply && reply !== lastText){ lastText = reply; lastChange = Date.now(); }
    var waited = Date.now() - sentAt;
    if (lastText && Date.now() - lastChange > 8000 && waited > 12000){
      finish({ok:true, text:lastText.slice(0, 20000)}); return;
    }
    if (waited > 210000){
      if (lastText) finish({ok:true, text:lastText.slice(0, 20000)});
      else finish({ok:false, msg:'等了 210 秒没看到回复文本（页面结构可能变了），请在该账号窗口手动确认后回叠话页重试'});
      return;
    }
    overlay(lastText ? '回复生成中，稳定后自动回填叠话格子…' : '已发送，等待回复…（窗口不要关）');
    setTimeout(watch, 1500);
  }
  function trySend(){
    if (done || sent) return;
    fetch('/api/auth/check', {method:'POST', credentials:'same-origin',
      headers:{'Content-Type':'application/json','Accept':'application/json'}, body:'{}'})
    .then(function(r){ return r.text().then(function(t){ return {status:r.status, body:t}; }); })
    .then(function(r){
      var ok = false;
      try{ ok = JSON.parse(r.body).ok === true; }catch(e){}
      if (!ok){
        overlay('请先在这个窗口登录该账号，登录后会自动发送叠话这句话。');
        setTimeout(trySend, 3000); return;
      }
      var e = composer();
      if (!e){
        overlay('已登录，正在找输入框…');
        setTimeout(trySend, 2000); return;
      }
      beforeText = pageText();
      setValue(e, prompt);
      setTimeout(function(){
        sent = true; sentAt = Date.now(); lastChange = Date.now();
        clickSend(e);
        overlay('已发送，等待回复…（窗口不要关）');
        setTimeout(watch, 2000);
      }, 600);
    })
    .catch(function(){ overlay('网络连接中…请稍候，或先完成登录。'); setTimeout(trySend, 3000); });
  }
  if(document.readyState === 'loading'){ document.addEventListener('DOMContentLoaded', function(){ setTimeout(trySend, 800); }); }
  else { setTimeout(trySend, 800); }
})();
`
