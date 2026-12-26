package main

// 桌面端界面（WebView2 窗口内渲染）：数据可视化总览 + 成员/任务 + 数据 + 日志 + 操作 + 设置。
// 增量刷新不跳屏：只更新数字与画布，不重建页面，保持滚动位置。
const uiHTML = `<!doctype html><html lang=zh><head><meta charset=utf-8><meta name=viewport content="width=device-width,initial-scale=1"><title>电脑服务器</title>
<style>
*{box-sizing:border-box}html,body{margin:0;height:100%}
body{font-family:"Microsoft YaHei",system-ui,sans-serif;background:#0a1428;color:#eef2f8;font-size:15px;display:flex}
::-webkit-scrollbar{width:9px;height:9px}::-webkit-scrollbar-thumb{background:#2a3d63;border-radius:99px}::-webkit-scrollbar-track{background:transparent}
.side{width:208px;flex:none;background:linear-gradient(180deg,#0d1b36,#0a1428);border-right:1px solid #1d2f52;padding:20px 14px;display:flex;flex-direction:column;gap:4px}
.logo{display:flex;align-items:center;gap:11px;padding:2px 8px 18px}
.logo .ic{width:42px;height:42px;border-radius:12px;background:linear-gradient(135deg,#07c160,#0a84ff);display:flex;align-items:center;justify-content:center;font-size:22px;flex:none}
.logo b{font-size:17px;display:block}.logo span{font-size:12px;color:#8fa3c4}
.nav{border:0;background:transparent;color:#b9c8e2;text-align:left;padding:11px 14px;border-radius:11px;font-size:15px;cursor:pointer;font-family:inherit;transition:.15s}
.nav:hover{background:#16264a;color:#fff}.nav.on{background:linear-gradient(90deg,#07c160,#0a9d58);color:#fff;font-weight:700}
.nav .bd{float:right;background:#ff4757;color:#fff;border-radius:99px;padding:0 8px;font-size:12px;line-height:19px}
.side .foot{margin-top:auto;padding:12px 8px 2px;border-top:1px solid #1d2f52;font-size:13px;color:#8fa3c4;line-height:1.9}
.dot{display:inline-block;width:9px;height:9px;border-radius:99px;background:#07c160;margin-right:6px;box-shadow:0 0 8px #07c160}
.dot.off{background:#ff4757;box-shadow:0 0 8px #ff4757}
.main{flex:1;overflow-y:auto;padding:24px 28px 40px;min-width:0}
.head{display:flex;align-items:center;gap:14px;flex-wrap:wrap;margin-bottom:18px}
.head h1{font-size:24px;margin:0}.head .sub{color:#8fa3c4;font-size:13px}
.head .sp{flex:1}
button{background:#16264a;color:#dbe6f7;border:1px solid #2a3d63;border-radius:10px;padding:9px 17px;font-size:14px;cursor:pointer;font-family:inherit;transition:.15s}
button:hover{background:#1d3260;color:#fff}button:active{transform:scale(.97)}
button.pri{background:linear-gradient(90deg,#07c160,#0a9d58);border-color:transparent;color:#fff;font-weight:700}
button.danger{background:#3a1622;border-color:#6e2438;color:#ff8fa3}button.danger:hover{background:#4d1a2c;color:#ffb3c0}
.page{display:none}.page.on{display:block;animation:fade .25s}
@keyframes fade{from{opacity:0;transform:translateY(5px)}to{opacity:1;transform:none}}
.cards{display:grid;grid-template-columns:repeat(auto-fit,minmax(178px,1fr));gap:14px;margin-bottom:14px}
.card{background:linear-gradient(160deg,#111f3d,#0e1a33);border:1px solid #1d2f52;border-radius:16px;padding:17px 18px}
.card .lab{color:#8fa3c4;font-size:13px}.card .big{font-size:29px;font-weight:800;margin:5px 0 2px;font-variant-numeric:tabular-nums}
.card .big small{font-size:14px;color:#8fa3c4;font-weight:400}.card .note{color:#8fa3c4;font-size:12px}
.bar{height:8px;background:#1a2a4c;border-radius:99px;overflow:hidden;margin-top:10px}
.bar i{display:block;height:100%;border-radius:99px;background:linear-gradient(90deg,#07c160,#2fd47e);transition:width .6s}
.bar i.warn{background:linear-gradient(90deg,#f5a623,#ffc53d)}.bar i.hot{background:linear-gradient(90deg,#ff4757,#ff7a59)}
.row{display:grid;grid-template-columns:1.65fr 1fr;gap:14px;margin-bottom:14px}
.row2{display:grid;grid-template-columns:1fr 1fr;gap:14px;margin-bottom:14px}
@media(max-width:1050px){.row,.row2{grid-template-columns:1fr}}
.panel{background:linear-gradient(160deg,#111f3d,#0e1a33);border:1px solid #1d2f52;border-radius:16px;padding:18px}
.panel h2{font-size:16px;margin:0 0 4px}.panel .hint{color:#8fa3c4;font-size:12px;margin-bottom:12px}
canvas.chart{width:100%;height:190px;display:block}
.legend{display:flex;gap:16px;font-size:12px;color:#8fa3c4;margin-top:8px;flex-wrap:wrap}
.legend i{display:inline-block;width:18px;height:3px;border-radius:9px;vertical-align:middle;margin-right:5px}
.gauge{display:flex;align-items:center;gap:18px}
.ring{position:relative;width:118px;height:118px;flex:none}
.ring svg{transform:rotate(-90deg)}.ring .val{position:absolute;inset:0;display:flex;flex-direction:column;align-items:center;justify-content:center}
.ring .val b{font-size:27px}.ring .val span{font-size:11px;color:#8fa3c4}
.kv{display:grid;grid-template-columns:auto 1fr;gap:7px 16px;font-size:14px}
.kv dt{color:#8fa3c4}.kv dd{margin:0;text-align:right;font-variant-numeric:tabular-nums;word-break:break-all}
.member{display:flex;align-items:center;gap:12px;padding:11px 6px;border-bottom:1px solid #182a4e}
.member:last-child{border-bottom:0}
.ava{width:40px;height:40px;border-radius:12px;flex:none;display:flex;align-items:center;justify-content:center;font-weight:800;font-size:16px;color:#fff}
.member .nm{flex:1;min-width:0}.member .nm b{display:block;font-size:15px}.member .nm span{color:#8fa3c4;font-size:12px}
.pill{border-radius:99px;padding:2px 11px;font-size:12px;flex:none}
.pill.busy{background:#3a2a10;color:#ffc53d}.pill.online{background:#0d3320;color:#2fd47e}.pill.offline{background:#232c42;color:#8fa3c4}
.hbar{display:grid;grid-template-columns:96px 1fr 52px;align-items:center;gap:11px;margin:9px 0;font-size:13px}
.hbar .tr{height:13px;background:#1a2a4c;border-radius:99px;overflow:hidden}
.hbar .tr i{display:block;height:100%;border-radius:99px;transition:width .6s}
.hbar .n{text-align:right;font-variant-numeric:tabular-nums;color:#b9c8e2}
pre{background:#081020;border:1px solid #182a4e;border-radius:13px;padding:15px;white-space:pre-wrap;word-break:break-all;max-height:480px;overflow:auto;font-size:13px;line-height:1.65;margin:0}
input,select{width:100%;padding:10px 13px;border-radius:10px;border:1px solid #2a3d63;background:#0a1730;color:#eef2f8;font-size:14px;margin:5px 0 14px;font-family:inherit}
label{color:#8fa3c4;font-size:13px}
.btns{display:flex;flex-wrap:wrap;gap:10px}
.app{display:flex;justify-content:space-between;align-items:center;gap:12px;padding:13px 6px;border-bottom:1px solid #182a4e;flex-wrap:wrap}
.app:last-child{border-bottom:0}.app span{color:#8fa3c4;font-size:13px}
.toast{position:fixed;left:50%;bottom:28px;transform:translateX(-50%) translateY(20px);background:#16264a;border:1px solid #2a3d63;color:#fff;padding:11px 22px;border-radius:99px;font-size:14px;opacity:0;pointer-events:none;transition:.25s;z-index:50;box-shadow:0 8px 30px rgba(0,0,0,.45)}
.toast.show{opacity:1;transform:translateX(-50%)}
</style></head><body>
<aside class=side>
<div class=logo><div class=ic>🖥️</div><div><b>电脑服务器</b><span id=logoVer>桌面版</span></div></div>
<button class="nav on" onclick="tab('home',this)">📊 数据总览</button>
<button class=nav onclick="tab('team',this)">👥 成员与任务<span class=bd id=pendingBd style="display:none"></span></button>
<button class=nav onclick="tab('data',this)">🗄️ 数据与软件</button>
<button class=nav onclick="tab('logs',this)">📜 运行日志</button>
<button class=nav onclick="tab('ops',this)">🛠️ 操作</button>
<button class=nav onclick="tab('settings',this)">⚙️ 设置</button>
<div class=foot><span class=dot id=sideDot></span><span id=sideState>正在连接…</span><br><span id=sideUp></span><br>关窗不关服，后台继续运行<br>双击图标可重新打开</div>
</aside>
<div class=main>
<div class=head><h1 id=pageTitle>数据总览</h1><span class=sub id=headSub></span><div class=sp></div>
<button onclick="refresh(true)">↻ 立即刷新</button><button onclick="act('/api/backup','备份完成')">📦 备份</button>
<button class=danger onclick="restartSrv()">♻️ 重启服务器</button></div>

<div class="page on" id=page-home>
<div class=cards>
<div class=card><div class=lab>健康评分</div><div class=big id=cHealth>–</div><div class=note id=cHealthNote>自检中</div><div class=bar><i id=cHealthBar style="width:0%"></i></div></div>
<div class=card><div class=lab>系统 CPU</div><div class=big id=cCpu>–</div><div class=note id=cCpuNote>服务器进程 –</div><div class=bar><i id=cCpuBar style="width:0%"></i></div></div>
<div class=card><div class=lab>服务器内存</div><div class=big id=cMem>–</div><div class=note id=cMemNote>分配上限 –</div><div class=bar><i id=cMemBar style="width:0%"></i></div></div>
<div class=card><div class=lab>存储占用</div><div class=big id=cDisk>–</div><div class=note id=cDiskNote>分配上限 –</div><div class=bar><i id=cDiskBar style="width:0%"></i></div></div>
<div class=card><div class=lab>今日请求</div><div class=big id=cReq>–</div><div class=note id=cReqNote>近1分钟 –</div><div class=bar><i id=cReqBar style="width:0%"></i></div></div>
<div class=card><div class=lab>成员在线</div><div class=big id=cMembers>–</div><div class=note id=cMembersNote>忙碌 – · 离线 –</div><div class=bar><i id=cMembersBar style="width:0%"></i></div></div>
</div>
<div class=row>
<div class=panel><h2>实时负荷</h2><div class=hint>每2秒采样 · 最近约3分钟 · 增量刷新不跳屏</div>
<canvas class=chart id=chartLoad></canvas>
<div class=legend><span><i style="background:#2fd47e"></i>系统CPU %</span><span><i style="background:#0a84ff"></i>系统内存 %</span><span><i style="background:#ffc53d"></i>近1分钟请求（缩放）</span></div></div>
<div class=panel><h2>运行状态</h2><div class=hint>服务器本体与连接情况</div>
<div class=gauge><div class=ring><svg width=118 height=118><circle cx=59 cy=59 r=50 fill=none stroke=#1a2a4c stroke-width=11/><circle id=ringArc cx=59 cy=59 r=50 fill=none stroke=#07c160 stroke-width=11 stroke-linecap=round stroke-dasharray=314 stroke-dashoffset=314/></svg>
<div class=val><b id=ringVal>–</b><span>健康评分</span></div></div>
<dl class=kv style="flex:1">
<dt>版本</dt><dd id=kVer>–</dd><dt>已运行</dt><dd id=kUp>–</dd><dt>端口</dt><dd id=kPort>–</dd>
<dt>局域网</dt><dd id=kLan>–</dd><dt>公网隧道</dt><dd id=kTunnel>–</dd><dt>活跃请求</dt><dd id=kActive>–</dd>
<dt>平均延迟</dt><dd id=kLat>–</dd><dt>SSE连接</dt><dd id=kSse>–</dd><dt>开机启动</dt><dd id=kAuto>–</dd>
<dt>上次备份</dt><dd id=kBackup>–</dd></dl></div></div>
</div>
<div class=row2>
<div class=panel><h2>数据规模</h2><div class=hint>Muse中心主数据条数</div><div id=countsBars></div></div>
<div class=panel><h2>异常报警 <span class=pill busy id=alertPill style="display:none"></span></h2><div class=hint>有异常第一时间显示在这里</div>
<pre id=alerts style="max-height:230px">加载中…</pre>
<div class=btns style="margin-top:12px"><button onclick="act('/api/alerts?ack=1','报警已标为已读')">全部标为已读</button>
<button onclick="showOut('/health')">健康自检明细</button><button onclick="showOut('/api/server_status')">完整状态数据</button></div></div>
</div>
</div>

<div class=page id=page-team>
<div class=cards>
<div class=card><div class=lab>待回复</div><div class=big id=tPending>–</div><div class=note>需成员实质回复的提及</div></div>
<div class=card><div class=lab>进行中任务</div><div class=big id=tDoing>–</div><div class=note id=tDoingNote>全部任务 –</div></div>
<div class=card><div class=lab>今日消息</div><div class=big id=tToday>–</div><div class=note id=tTodayNote>消息总数 –</div></div>
<div class=card><div class=lab>自由交流</div><div class=big id=tFree>–</div><div class=note>归属群聊天，总群不闲聊</div></div>
</div>
<div class=row>
<div class=panel><h2>成员状态</h2><div class=hint>忙碌 = 有进行中任务或待回复 · 按状态排序</div><div id=memberList>加载中…</div></div>
<div>
<div class=panel style="margin-bottom:14px"><h2>任务分布</h2><div class=hint>按任务状态统计</div><div id=taskBars></div></div>
<div class=panel><h2>会话消息量</h2><div class=hint>总聊天 / 技术组 / 测试组 / 项目</div><div id=sessionBars></div></div>
</div></div>
<div class=panel><h2>正在执行的任务</h2><div class=hint>最多显示20条</div><div id=doingList>加载中…</div></div>
</div>

<div class=page id=page-data>
<div class=cards>
<div class=card><div class=lab>数据目录</div><div class=big id=dData>–</div><div class=note id=dDataPath>–</div></div>
<div class=card><div class=lab>软件目录</div><div class=big id=dSoft>–</div><div class=note id=dSoftPath>–</div></div>
<div class=card><div class=lab>卡密</div><div class=big id=dCards>–</div><div class=note id=dCardsNote>–</div></div>
<div class=card><div class=lab>群文件</div><div class=big id=dFiles>–</div><div class=note>成员上传文件记录</div></div>
</div>
<div class=panel><h2>多软件数据隔离</h2><div class=hint>每个软件独立数据，互不串数据</div><div id=applist>加载中…</div>
<label>新建软件隔离空间</label><input id=newapp placeholder="软件名"><button class=pri onclick=createApp()>新建隔离空间</button></div>
</div>

<div class=page id=page-logs>
<div class=panel><h2>运行日志</h2><div class=hint>最新在最下面 · 打开本页自动跟随</div>
<pre id=logbox style="max-height:560px">加载中…</pre>
<div class=btns style="margin-top:12px"><button onclick="loadLogs(true)">↻ 刷新日志</button></div></div>
</div>

<div class=page id=page-ops>
<div class=row2>
<div class=panel><h2>常用操作</h2><div class=hint>点完有结果提示，不用看黑框</div><div class=btns>
<button class=pri onclick="act('/api/deploy','部署完成')">🚀 一键部署</button>
<button onclick="act('/api/backup','备份完成')">📦 一键备份</button>
<button onclick="act('/api/daily-backup','每日备份完成')">🗓️ 每日备份</button>
<button onclick="act('/api/cleanup','清理完成')">🧹 清理缓存日志</button>
<button onclick="act('/api/autostart?on=1','开机启动已开')">⏰ 开开机启动</button>
<button onclick="act('/api/autostart?on=0','开机启动已关')">关开机启动</button>
<button onclick="act('/api/firewall','防火墙已放行')">🧱 放行防火墙</button>
<button onclick="showOut('/api/routes')">线路表</button>
<button onclick="showOut('/api/files')">软件文件列表</button>
</div></div>
<div class=panel><h2>上传软件</h2><div class=hint>传到软件目录，可生成直链下载</div>
<input type=file id=up><button class=pri onclick=upload()>⬆️ 上传到软件目录</button>
<div class=hint style="margin-top:14px">服务器控制</div><div class=btns>
<button class=danger onclick="restartSrv()">♻️ 重启服务器</button>
<button class=danger onclick="exitSrv()">⏹️ 停止服务器</button></div>
<div class=hint style="margin-top:10px">停止后需双击桌面图标或等看门狗拉起；平时关窗口即可，服务器后台继续跑。</div></div>
</div>
<div class=panel><h2>执行结果</h2><pre id=out style="max-height:300px">暂无</pre></div>
</div>

<div class=page id=page-settings>
<div class=panel><h2>服务器设置</h2><div class=hint>保存后立即生效</div>
<div class=row2><div><label>数据目录</label><input id=dataDir><label>软件目录</label><input id=softDir>
<label>内存分配 MB（16384 = 16GB）</label><input id=mem type=number>
<label>存储分配 GB</label><input id=disk type=number>
<label>线程</label><select id=threads><option>64</option><option>128</option><option>256</option></select></div>
<div><label>自动重启</label><select id=autoRestart><option value=1>开</option><option value=0>关</option></select>
<label>每日自动重启时刻（点，-1关）</label><input id=restartHour type=number>
<label>每日备份时刻（点，-1关）</label><input id=backupHour type=number>
<label>定时清理缓存日志</label><select id=autoClean><option value=1>开</option><option value=0>关</option></select>
<label>清理间隔（小时）</label><select id=cleanH><option>6</option><option>12</option><option>24</option><option>72</option><option>168</option></select>
<label>日志保留天数</label><input id=logKeep type=number><label>缓存保留天数</label><input id=cacheKeep type=number>
<label>异常报警推送地址（可选）</label><input id=webhook></div></div>
<button class=pri onclick=save()>保存并部署</button></div>
</div>
</div>
<div class=toast id=toast></div>
<script>
const CT="__CTRL_TOKEN__";const _fetch=window.fetch.bind(window);
window.fetch=(u,o)=>{o=o||{};o.headers=Object.assign({},o.headers||{},CT?{Authorization:'Bearer '+CT}:{});return _fetch(u,o)};
const $=id=>document.getElementById(id);
let cur='home',cfg={},hist=[],settingsLoaded=false,toastTimer=0;
const titles={home:'数据总览',team:'成员与任务',data:'数据与软件',logs:'运行日志',ops:'操作',settings:'设置'};
function tab(n,el){cur=n;document.querySelectorAll('.page').forEach(p=>p.classList.remove('on'));$('page-'+n).classList.add('on');
document.querySelectorAll('.nav').forEach(b=>b.classList.remove('on'));el.classList.add('on');$('pageTitle').textContent=titles[n];
if(n=='logs')loadLogs(true);if(n=='data')loadApps();if(n=='settings'&&!settingsLoaded)loadSettings()}
function toast(msg){const t=$('toast');t.textContent=msg;t.classList.add('show');clearTimeout(toastTimer);toastTimer=setTimeout(()=>t.classList.remove('show'),2600)}
function esc(s){return String(s==null?'':s).replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]))}
function fmtUp(sec){sec=+sec||0;const d=Math.floor(sec/86400),h=Math.floor(sec%86400/3600),m=Math.floor(sec%3600/60);
return (d?d+'天':'')+(h?h+'小时':'')+m+'分钟'}
function setBar(id,pct){const el=$(id);pct=Math.max(0,Math.min(100,pct||0));el.style.width=pct+'%';
el.className=pct>=85?'hot':pct>=65?'warn':''}
function bars(el,rows){const max=Math.max(1,...rows.map(r=>r[1]));
el.innerHTML=rows.map(r=>'<div class=hbar><span>'+esc(r[0])+'</span><div class=tr><i style="width:'+(r[1]/max*100)+'%;background:'+r[2]+'"></i></div><span class=n>'+r[1]+'</span></div>').join('')||'<div class=hint>暂无数据</div>'}
function drawChart(){const cv=$('chartLoad');if(!cv||cur!='home')return;
const dpr=window.devicePixelRatio||1,W=cv.clientWidth,H=cv.clientHeight;if(!W)return;
if(cv.width!=W*dpr){cv.width=W*dpr;cv.height=H*dpr}
const x=cv.getContext('2d');x.setTransform(dpr,0,0,dpr,0,0);x.clearRect(0,0,W,H);
x.strokeStyle='#1a2a4c';x.lineWidth=1;x.fillStyle='#5f76a3';x.font='11px Microsoft YaHei';
[0,25,50,75,100].forEach(v=>{const y=H-14-(H-28)*v/100;x.beginPath();x.moveTo(34,y);x.lineTo(W-6,y);x.stroke();x.fillText(v+'',8,y+4)});
if(hist.length<2){x.fillStyle='#8fa3c4';x.fillText('采样中…',44,30);return}
const series=[[0,'#2fd47e'],[1,'#0a84ff'],[2,'#ffc53d']];
series.forEach(s=>{x.beginPath();x.strokeStyle=s[1];x.lineWidth=2.2;x.lineJoin='round';
hist.forEach((p,i)=>{const px=34+(W-44)*i/89,py=H-14-(H-28)*Math.min(100,p[s[0]]||0)/100;
i?x.lineTo(px,py):x.moveTo(px,py)});x.stroke();
const last=hist[hist.length-1],lx=34+(W-44)*(hist.length-1)/89,ly=H-14-(H-28)*Math.min(100,last[s[0]]||0)/100;
x.beginPath();x.fillStyle=s[1];x.arc(lx,ly,3.6,0,7);x.fill()})}
async function refresh(manual){try{
const [st,ss,dt,al]=await Promise.all([
fetch('/api/status').then(r=>r.json()),fetch('/api/server_status').then(r=>r.json()),
fetch('/api/desktop').then(r=>r.json()),fetch('/api/alerts').then(r=>r.json())]);
const score=ss.health_score==null?0:ss.health_score;
$('logoVer').textContent='桌面版 v'+st.version;
$('sideDot').className='dot';$('sideState').textContent='运行中 · 端口 '+st.port;
$('sideUp').textContent='已运行 '+fmtUp(st.uptimeSec);
$('headSub').textContent='v'+st.version+' · '+st.url+' · 每2秒自动刷新';
$('cHealth').innerHTML=score+'<small> / 100</small>';setBar('cHealthBar',score);
$('cHealthNote').textContent=score>=90?'状态很好':score>=70?'基本正常，看报警':'有异常，看报警区';
$('ringVal').textContent=score;$('ringArc').style.strokeDashoffset=314*(1-score/100);
$('ringArc').style.stroke=score>=90?'#07c160':score>=70?'#ffc53d':'#ff4757';
const cpu=ss.system_cpu_percent,pcpu=ss.process_cpu_percent;
$('cCpu').innerHTML=(cpu==null?'–':cpu.toFixed(0)+'<small> %</small>');setBar('cCpuBar',cpu);
$('cCpuNote').textContent='服务器进程 '+(pcpu==null?'–':pcpu.toFixed(1)+'%')+' · '+st.cpuCores+'核';
$('cMem').innerHTML=st.memUsedMB.toFixed(0)+'<small> MB</small>';
setBar('cMemBar',st.memUsedMB/st.memLimitMB*100);
$('cMemNote').textContent='分配 '+(st.memLimitMB/1024)+'GB · 系统内存 '+(ss.system_memory_used_percent==null?'–':ss.system_memory_used_percent.toFixed(0)+'%');
$('cDisk').innerHTML=(st.diskUsedGB||0).toFixed(2)+'<small> GB</small>';
setBar('cDiskBar',(st.diskUsedGB||0)/st.diskLimitGB*100);
$('cDiskNote').textContent='分配 '+st.diskLimitGB+'GB · 数据 '+st.dataUsedMB.toFixed(0)+'MB · 软件 '+st.softUsedMB.toFixed(0)+'MB';
$('cReq').textContent=ss.requests_today==null?'–':ss.requests_today;
setBar('cReqBar',Math.min(100,(ss.requests_1m||0)/3));
$('cReqNote').textContent='近1分钟 '+(ss.requests_1m||0)+' · 近5分钟 '+(ss.requests_5m||0)+' · 活跃 '+(ss.active_requests||0);
const reach=(ss.members_online||0)+(ss.members_busy||0);
$('cMembers').innerHTML=reach+'<small> / '+(ss.members_total||0)+' 人</small>';
setBar('cMembersBar',ss.members_total?reach/ss.members_total*100:0);
$('cMembersNote').textContent='忙碌 '+(ss.members_busy||0)+' · 空闲在线 '+(ss.members_online||0)+' · 离线 '+(ss.members_offline||0);
$('kVer').textContent='v'+st.version;$('kUp').textContent=fmtUp(st.uptimeSec);$('kPort').textContent=st.port;
$('kLan').textContent=st.url;$('kTunnel').textContent=st.tunnelUrl||'外部隧道转发中';
$('kActive').textContent=(ss.active_requests||0)+' 个';
$('kLat').textContent=ss.avg_latency_ms_5m==null?'暂无样本':ss.avg_latency_ms_5m.toFixed(0)+' ms（p95 '+(ss.p95_latency_ms_5m==null?'–':ss.p95_latency_ms_5m.toFixed(0))+'）';
$('kSse').textContent=(ss.sse_connections||0)+' 条 · '+(ss.members_connected_sse||0)+' 人';
$('kAuto').textContent=st.autoStart?'开（后台自启）':'关';
$('kBackup').textContent=ss.last_backup_at||'暂无';
const c=st.counts||{};
bars($('countsBars'),[['消息',c.messages||0,'#0a84ff'],['提及',c.mentions||0,'#7b3cff'],['任务',c.tasks||0,'#07c160'],
['成员',c.members||0,'#ffc53d'],['文件',c.files||0,'#ff7a59'],['卡密',c.ck_cards||0,'#2fd4c4'],['会话',c.sessions||0,'#5f76a3']]);
const un=al.unacked||0;$('alertPill').style.display=un?'inline-block':'none';$('alertPill').textContent=un+' 条未读';
$('alerts').textContent=al.alerts&&al.alerts.length?al.alerts.slice(-30).map(a=>(a.ack?'':'🔴 ')+a.time+' ['+a.kind+'] '+a.msg).join('\n'):'暂无异常报警，服务器很稳。';
// 成员与任务
const pend=dt.pending_total||0;
$('pendingBd').style.display=pend?'inline-block':'none';$('pendingBd').textContent=pend;
$('tPending').textContent=pend;
const tb=dt.tasks_by_status||{},taskTotal=Object.values(tb).reduce((a,b)=>a+b,0);
$('tDoing').textContent=tb.doing||0;$('tDoingNote').textContent='全部任务 '+taskTotal+' · 已完成 '+(tb.done||tb.completed||0);
$('tToday').textContent=dt.today_messages||0;$('tTodayNote').textContent='消息总数 '+(c.messages||0);
$('tFree').textContent=dt.free_chat?'开':'关';
const colors=['#07c160','#0a84ff','#7b3cff','#ff7a59','#f5a623','#2fd4c4','#ff5c8a','#5f76a3'];
$('memberList').innerHTML=(dt.members||[]).map((m,i)=>{
const stTxt=m.state=='busy'?'忙碌':m.state=='online'?'在线':'离线';
return '<div class=member><div class=ava style="background:'+colors[i%colors.length]+'">'+esc((m.name||'?').slice(0,1))+'</div>'+
'<div class=nm><b>'+esc(m.name)+'</b><span>'+esc(m.title||m.role||'')+(m.pending?' · 待回复 '+m.pending:'')+(m.doing?' · 执行中 '+m.doing:'')+(m.sse?' · SSE×'+m.sse:'')+'</span></div>'+
'<span class="pill '+m.state+'">'+stTxt+'</span></div>'}).join('')||'暂无成员';
const tNames={doing:'进行中',todo:'待开始',pending:'待处理',done:'已完成',completed:'已完成',closed:'已关闭',blocked:'受阻'};
bars($('taskBars'),Object.keys(tb).map((k,i)=>[tNames[k]||k,tb[k],colors[i%colors.length]]));
bars($('sessionBars'),(dt.sessions||[]).slice(0,8).map((s,i)=>[s.title,s.messages,colors[i%colors.length]]));
$('doingList').innerHTML=(dt.doing_tasks||[]).map(t=>'<div class=app><div><b>#'+t.id+' '+esc(t.title||'未命名任务')+'</b><br><span>负责人 '+(esc(t.assignee)||'未分配')+(t.updated_at?' · 更新 '+esc(t.updated_at):'')+'</span></div><span class="pill busy">进行中</span></div>').join('')||'<div class=hint>暂无进行中任务</div>';
// 数据页
$('dData').innerHTML=st.dataUsedMB.toFixed(0)+'<small> MB</small>';$('dDataPath').textContent=st.dataDir;
$('dSoft').innerHTML=st.softUsedMB.toFixed(0)+'<small> MB</small>';$('dSoftPath').textContent=st.softDir;
$('dCards').innerHTML=(dt.cards_total||0)+'<small> 张</small>';
$('dCardsNote').textContent='可用 '+(dt.cards_active||0)+' · 已绑设备 '+(dt.cards_bound||0);
$('dFiles').textContent=dt.files_total||0;
hist.push([cpu||0,ss.system_memory_used_percent||0,Math.min(100,(ss.requests_1m||0)/3)]);
if(hist.length>90)hist.shift();
drawChart();
if(manual)toast('已刷新');
}catch(e){$('sideDot').className='dot off';$('sideState').textContent='连接失败，重试中…';if(manual)toast('连接失败：'+e)}}
async function loadLogs(scroll){try{const d=await(await fetch('/api/logs')).json();
const box=$('logbox'),nearBottom=box.scrollHeight-box.scrollTop-box.clientHeight<80;
box.textContent=(d.logs||[]).join('\n')||'暂无日志';
if(scroll||nearBottom)box.scrollTop=box.scrollHeight}catch(e){}}
async function loadApps(){try{const d=await(await fetch('/api/apps')).json();
$('applist').innerHTML=(d.apps||[]).map(a=>'<div class=app><div><b>'+esc(a.name)+'</b><br><span>成员'+a.counts.members+' · 消息'+a.counts.messages+' · 任务'+a.counts.tasks+' · 卡密'+a.counts.ck_cards+' · '+a.sizeMB.toFixed(2)+'MB</span></div>'+
'<div class=btns><button onclick="act(\'/api/apps/'+encodeURIComponent(a.name)+'/backup\',\'备份完成\')">备份</button>'+
'<button onclick="showOut(\'/api/apps/'+encodeURIComponent(a.name)+'/export\')">导出</button></div></div>').join('')||'暂无隔离空间'}catch(e){}}
async function createApp(){const n=$('newapp').value.trim();if(!n){toast('先填软件名');return}
const r=await fetch('/api/apps?name='+encodeURIComponent(n),{method:'POST'});const d=await r.json();
toast(d.ok?'隔离空间已建':'失败：'+(d.msg||''));$('newapp').value='';loadApps();refresh()}
async function act(u,okMsg){try{const r=await fetch(u);const d=await r.json();
$('out').textContent=JSON.stringify(d,null,2);toast(d.ok===false?'失败：'+(d.msg||'看执行结果'):(okMsg||'完成'));refresh()}catch(e){toast('失败：'+e)}}
async function showOut(u){try{const r=await fetch(u);const d=await r.json();
$('out').textContent=JSON.stringify(d,null,2);
document.querySelectorAll('.nav')[4].click();toast('结果在操作页')}catch(e){toast('失败：'+e)}}
function restartSrv(){if(!confirm('重启服务器？约几秒恢复，成员连接会自动重连。'))return;
fetch('/api/restart').then(()=>toast('正在重启，稍等几秒')).catch(()=>toast('正在重启，稍等几秒'))}
function exitSrv(){if(!confirm('停止服务器？停止后任务群、卡密、语音都会断，直到重新打开。'))return;
fetch('/api/exit',{method:'POST'}).then(()=>toast('服务器已停止')).catch(()=>toast('服务器已停止'))}
async function loadSettings(){try{cfg=await(await fetch('/api/config')).json();settingsLoaded=true;
$('dataDir').value=cfg.dataDir;$('softDir').value=cfg.softDir;$('mem').value=cfg.memLimitMB;$('disk').value=cfg.diskLimitGB;
$('threads').value=cfg.threads;$('autoRestart').value=cfg.autoRestart?'1':'0';$('restartHour').value=cfg.restartHour;
$('backupHour').value=cfg.dailyBackupHour;$('webhook').value=cfg.alertWebhook||'';
$('autoClean').value=cfg.autoClean?'1':'0';$('cleanH').value=cfg.cleanIntervalHours||24;
$('logKeep').value=cfg.logKeepDays||14;$('cacheKeep').value=cfg.cacheKeepDays==null?7:cfg.cacheKeepDays}catch(e){}}
async function save(){cfg.dataDir=$('dataDir').value;cfg.softDir=$('softDir').value;cfg.memLimitMB=+$('mem').value;
cfg.diskLimitGB=+$('disk').value;cfg.threads=+$('threads').value;cfg.perfMax=true;
cfg.autoRestart=$('autoRestart').value=='1';cfg.restartHour=+$('restartHour').value;cfg.dailyBackupHour=+$('backupHour').value;
cfg.alertWebhook=$('webhook').value;cfg.autoClean=$('autoClean').value=='1';cfg.cleanIntervalHours=+$('cleanH').value;
cfg.logKeepDays=+$('logKeep').value;cfg.cacheKeepDays=+$('cacheKeep').value;
const r=await fetch('/api/config',{method:'POST',body:JSON.stringify(cfg)});const d=await r.json();
toast(d.ok?'设置已保存并部署':'保存失败');refresh()}
async function upload(){const f=$('up').files[0];if(!f){toast('先选文件');return}
const fd=new FormData();fd.append('file',f);toast('上传中…');
const r=await fetch('/api/upload',{method:'POST',body:fd});const d=await r.json();
$('out').textContent=JSON.stringify(d,null,2);toast(d.ok?'上传完成：'+d.file:'上传失败：'+(d.msg||''));refresh()}
window.addEventListener('resize',drawChart);
refresh();setInterval(()=>{refresh();if(cur=='logs')loadLogs(false)},2000);
</script></body></html>`
