package com.musecenter.musedashboard;
import org.json.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.*;

// 移植叠号(Apache-2.0)额度同步：muse.ai 网页自己的 Next.js Server Action 只读查询。
// Cookie 只在槽位进程内传入本类使用，不落盘、不外发、不记日志。
//
// v2.6.1 一键更新修复要点：
// - 每次读取独立上下文（截止时间/取消/连接/阶段回调/Set-Cookie 回写），不再用
//   全局静态状态互相覆盖：同槽位进程里叠话自动额度与额度页一键读取并发时，
//   后者排队等前者完成，不再立刻报「正在读取中」失败，取消也只取消自己那次。
// - 网络异常 / HTTP 429 / 5xx 自动重试 2 次（退避 0.7s、1.8s，尊重 Retry-After
//   上限 5s）；401/403/404、解析失败不重试，直接明示原因。
// - 禁止自动跟随重定向：3xx 明示为未登录/被重定向（旧版 POST 重定向不跟随又
//   没处理 3xx，鉴权阶段误报「登录正常」后在额度阶段含糊失败）。
// - 服务端 Set-Cookie（会话轮换）合并进本次后续请求并回写 WebView Cookie 库，
//   避免鉴权后旧 Cookie 失效导致额度 action 403。
// - Cookie 去重（同名保留首个）：WebView 按不同路径/域返回同名 Cookie 时，
//   整串发送服务端取哪个不确定，会间歇鉴权失败。
public class QuotaApi {
    static final String ORIGIN="https://muse.ai";
    static final String DEFAULT_ACTION="40e0249eeae158685b6a8d0c3b203f53dd4f2c7d63";
    // 与参考实现 protocol_client CHROME_UA + muse_headers sec-ch 完全一致的一套
    static final String UA="Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";
    static volatile String cachedAction=null;

    public interface StageListener{void onStage(String stage);}
    public interface CookieSink{void onSetCookie(String setCookie);}
    // 旧调用方兼容的静态回调（新代码请用 Handle 传入，避免并发覆盖）
    public static volatile StageListener stageListener=null;
    public static volatile CookieSink cookieSink=null;

    /** 一次读取的句柄：调用方持有它来取消自己这次读取，不误伤同进程其他读取。 */
    public static final class Handle{
        final Ctx ctx=new Ctx();
        public void cancel(){ctx.cancel();}
        public boolean isCancelled(){return ctx.aborted;}
    }
    static final class Ctx{
        volatile long deadlineMs=0;
        volatile boolean aborted=false;
        volatile HttpURLConnection activeConn=null;
        StageListener stageL; CookieSink sink;
        String cookie=""; // 本次请求用的 Cookie 串，Set-Cookie 轮换后更新
        String lastActionError="";
        void cancel(){
            aborted=true;
            HttpURLConnection c=activeConn;
            if(c!=null){try{c.disconnect();}catch(Exception ignored){}}
        }
        long remainingMs(){return deadlineMs<=0?Long.MAX_VALUE:deadlineMs-System.currentTimeMillis();}
        void checkAlive()throws Exception{
            if(aborted)throw new Exception("已取消读取");
            if(remainingMs()<=0)throw new Exception("读取超时（总时限已到）");
        }
        void stage(String st){StageListener l=stageL;if(l!=null)try{l.onStage(st);}catch(Exception ignored){}}
    }
    // 同一槽位进程内串行执行额度读取（排队等待，不直接失败）
    static final Object FETCH_LOCK=new Object();
    static volatile Ctx activeCtx=null;
    /** 兼容旧调用：取消当前正在执行的那次读取。 */
    public static void cancelActive(){Ctx c=activeCtx;if(c!=null)c.cancel();}

    static Proxy parseProxy(String p){
        if(p==null||p.trim().isEmpty())return Proxy.NO_PROXY;
        try{
            String s=p.trim(); if(!s.contains("://"))s="http://"+s;
            URI u=new URI(s); String host=u.getHost(); int port=u.getPort();
            if(host==null||port<=0)return Proxy.NO_PROXY;
            Proxy.Type t="socks5".equalsIgnoreCase(u.getScheme())||"socks".equalsIgnoreCase(u.getScheme())
                ?Proxy.Type.SOCKS:Proxy.Type.HTTP;
            return new Proxy(t,new InetSocketAddress(host,port));
        }catch(Exception e){return Proxy.NO_PROXY;}
    }
    static String proxyError(String p){
        if(p==null||p.trim().isEmpty())return null;
        try{String t=p.trim(); if(!t.contains("://"))t="http://"+t;
            URI u=new URI(t);
            if(u.getUserInfo()!=null)return "该号代理带账号密码，额度直读不支持带密代理，请换无密代理或去掉代理";
            if(u.getHost()==null||u.getPort()<=0)return "该号代理格式不对（要 主机:端口），已停止直连以免走错出口";
            return null;
        }catch(Exception e){return "该号代理格式不对，已停止直连以免走错出口";}
    }
    // Cookie 去重 + 去掉非法字符：同名只保留首个（WebView 排序靠前的是更具体的路径）
    static String sanitizeCookie(String cookie){
        if(cookie==null)return "";
        LinkedHashMap<String,String> map=new LinkedHashMap<>();
        for(String part:cookie.split(";")){
            String p=part.trim(); int eq=p.indexOf('=');
            if(eq<=0)continue;
            String name=p.substring(0,eq).trim();
            String val=p.substring(eq+1).trim().replaceAll("[\\r\\n]","");
            if(name.isEmpty()||name.matches(".*[\\s\\r\\n;].*"))continue;
            if(!map.containsKey(name))map.put(name,val);
        }
        StringBuilder sb=new StringBuilder();
        for(Map.Entry<String,String> e:map.entrySet()){
            if(sb.length()>0)sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }
    // 把响应 Set-Cookie 合并进本次 Cookie 串（会话轮换/删除）
    static String mergeSetCookie(String cookie,String setCookie){
        if(setCookie==null)return cookie;
        String first=setCookie.split(";",2)[0].trim();
        int eq=first.indexOf('='); if(eq<=0)return cookie;
        String name=first.substring(0,eq).trim(), val=first.substring(eq+1).trim();
        boolean delete=val.isEmpty()||setCookie.toLowerCase(Locale.US).contains("max-age=0");
        LinkedHashMap<String,String> map=new LinkedHashMap<>();
        for(String part:cookie.split(";")){
            String p=part.trim(); int e2=p.indexOf('=');
            if(e2>0)map.put(p.substring(0,e2).trim(),p.substring(e2+1).trim());
        }
        if(delete)map.remove(name);else map.put(name,val);
        StringBuilder sb=new StringBuilder();
        for(Map.Entry<String,String> e:map.entrySet()){
            if(sb.length()>0)sb.append("; ");
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    static class Resp{int code;String body="";String location="";long retryAfterMs=0;}
    static Resp req(Ctx ctx,String method,String url,String proxy,String lang,
                    String body,String accept,String contentType,String action)throws Exception{
        ctx.checkAlive();
        HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection(parseProxy(proxy));
        ctx.activeConn=c;
        try{
            long rem=ctx.remainingMs();
            c.setRequestMethod(method);
            c.setConnectTimeout((int)Math.max(1000,Math.min(7000,rem)));
            c.setReadTimeout((int)Math.max(1000,Math.min(12000,rem)));
            c.setInstanceFollowRedirects(false); // 3xx 自己处理并明示，不静默跟随/丢失
            c.setUseCaches(false);
            if(!ctx.cookie.isEmpty())c.setRequestProperty("Cookie",ctx.cookie);
            c.setRequestProperty("Origin",ORIGIN);
            c.setRequestProperty("Referer",ORIGIN+"/");
            c.setRequestProperty("Accept",accept);
            c.setRequestProperty("User-Agent",UA);
            if(lang!=null&&!lang.trim().isEmpty())
                c.setRequestProperty("Accept-Language",lang.trim());
            if(action!=null)c.setRequestProperty("next-action",action);
            c.setRequestProperty("sec-ch-ua","\"Chromium\";v=\"136\", \"Google Chrome\";v=\"136\", \"Not.A/Brand\";v=\"99\"");
            c.setRequestProperty("sec-ch-ua-mobile","?0");
            c.setRequestProperty("sec-ch-ua-platform","\"macOS\"");
            c.setRequestProperty("sec-fetch-site","same-origin");
            c.setRequestProperty("sec-fetch-mode","cors");
            c.setRequestProperty("sec-fetch-dest","empty");
            if(body!=null){
                c.setDoOutput(true);
                if(contentType!=null)c.setRequestProperty("Content-Type",contentType);
                byte[] b=body.getBytes("UTF-8");
                c.setFixedLengthStreamingMode(b.length);
                OutputStream os=c.getOutputStream(); os.write(b); os.close();
            }
            Resp r=new Resp(); r.code=c.getResponseCode();
            String loc=c.getHeaderField("Location"); if(loc!=null)r.location=loc;
            String ra=c.getHeaderField("Retry-After");
            if(ra!=null){try{r.retryAfterMs=Math.min(5000,Long.parseLong(ra.trim())*1000);}catch(Exception ignored){}}
            // Set-Cookie：合并进本次后续请求 + 回写 WebView 库
            try{for(Map.Entry<String,List<String>> e:c.getHeaderFields().entrySet())
                if(e.getKey()!=null&&e.getKey().equalsIgnoreCase("Set-Cookie")&&e.getValue()!=null)
                    for(String v:e.getValue()){
                        ctx.cookie=mergeSetCookie(ctx.cookie,v);
                        CookieSink sink=ctx.sink;
                        if(sink!=null)try{sink.onSetCookie(v);}catch(Exception ignored){}
                    }}catch(Exception ignored){}
            InputStream is=r.code>=400?c.getErrorStream():c.getInputStream();
            if(is!=null){
                ByteArrayOutputStream bos=new ByteArrayOutputStream(); byte[] buf=new byte[16384]; int n;
                while((n=is.read(buf))>0){ctx.checkAlive();bos.write(buf,0,n); if(bos.size()>8*1024*1024)break;}
                is.close(); r.body=bos.toString("UTF-8");
            }
            return r;
        }finally{
            try{c.disconnect();}catch(Exception ignored){}
            if(ctx.activeConn==c)ctx.activeConn=null;
        }
    }
    static boolean retryableCode(int code){return code==429||code>=500;}
    static boolean retryableError(Exception e){
        // 网络层异常可重试；取消/超时/参数类不重试
        if(e instanceof IOException)return true;
        String m=msg(e);
        return m.contains("timeout")||m.contains("Timeout")||m.contains("timed out")
            ||m.contains("Unable to resolve host")||m.contains("Connection")
            ||m.contains("SSL")||m.contains("EOF")||m.contains("reset");
    }
    /** 带重试的请求：网络异常/429/5xx 最多重试 2 次，退避并明示阶段。 */
    static Resp reqRetry(Ctx ctx,String what,String method,String url,String proxy,String lang,
                         String body,String accept,String contentType,String action)throws Exception{
        long[] backoff={700,1800};
        Exception lastEx=null; Resp lastResp=null;
        for(int attempt=0;attempt<=2;attempt++){
            ctx.checkAlive();
            try{
                Resp r=req(ctx,method,url,proxy,lang,body,accept,contentType,action);
                if(!retryableCode(r.code)||attempt==2)return r;
                lastResp=r;
                long wait=Math.max(backoff[attempt],r.retryAfterMs);
                if(ctx.remainingMs()<wait+3000)return r; // 时限不够就别重试拖死
                ctx.stage(what+"暂时异常 HTTP "+r.code+"，"+(wait/1000.0)+"秒后第"+(attempt+1)+"次重试…");
                sleepCtx(ctx,wait);
            }catch(Exception e){
                if(ctx.aborted)throw e;
                lastEx=e;
                if(!retryableError(e)||attempt==2)throw e;
                long wait=backoff[attempt];
                if(ctx.remainingMs()<wait+3000)throw e;
                ctx.stage(what+"网络异常（"+msg(e)+"），"+(wait/1000.0)+"秒后第"+(attempt+1)+"次重试…");
                sleepCtx(ctx,wait);
            }
        }
        if(lastResp!=null)return lastResp;
        throw lastEx!=null?lastEx:new Exception(what+"请求失败");
    }
    static void sleepCtx(Ctx ctx,long ms)throws Exception{
        long end=System.currentTimeMillis()+ms;
        while(System.currentTimeMillis()<end){ctx.checkAlive();Thread.sleep(Math.min(100,end-System.currentTimeMillis()));}
    }
    static JSONObject err(String m){JSONObject o=new JSONObject();
        try{o.put("ok",false);o.put("error",m);}catch(Exception ignored){} return o;}
    static String msg(Exception e){
        return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    static String redirectNote(Resp r){
        String loc=r.location==null?"":r.location;
        String host=loc;
        try{URI u=new URI(loc);if(u.getHost()!=null)host=u.getHost()+(u.getPath()==null?"":u.getPath());}catch(Exception ignored){}
        return "被重定向 HTTP "+r.code+(host.isEmpty()?"":"（到 "+host+"）");
    }

    public static JSONObject fetch(String cookie,String proxy,String ua,String lang){
        return fetch(new Handle(),cookie,proxy,ua,lang,System.currentTimeMillis()+45000,stageListener,cookieSink);
    }
    public static JSONObject fetch(String cookie,String proxy,String ua,String lang,long deadline){
        return fetch(new Handle(),cookie,proxy,ua,lang,deadline,stageListener,cookieSink);
    }
    public static JSONObject fetch(Handle h,String cookie,String proxy,String ua,String lang,long deadline,
                                   StageListener stageL,CookieSink sink){
        Ctx ctx=h.ctx;
        ctx.deadlineMs=deadline; ctx.stageL=stageL; ctx.sink=sink;
        // 同进程串行：排队等前一次完成（受自己截止时间约束），不再直接失败
        synchronized(FETCH_LOCK){
            activeCtx=ctx;
            try{return fetchInner(ctx,cookie,proxy,lang);}
            finally{if(activeCtx==ctx)activeCtx=null;}
        }
    }
    static JSONObject fetchInner(Ctx ctx,String cookie,String proxy,String lang){
        String clean=sanitizeCookie(cookie);
        if(clean.isEmpty())return err("该槽位还没有登录状态（无登录 Cookie），请先打开账号登录");
        ctx.cookie=clean;
        String pe=proxyError(proxy); if(pe!=null)return err(pe);
        boolean hasProxy=proxy!=null&&!proxy.trim().isEmpty();
        try{
            ctx.checkAlive();
            // 先 auth/check 鉴权（与参考流程一致），再调额度 action
            JSONObject authErr=null; boolean authOk=false;
            ctx.stage("正在验证登录状态…");
            try{
                Resp auth=reqRetry(ctx,"鉴权","POST",ORIGIN+"/api/auth/check",proxy,lang,"{}","application/json","application/json",null);
                if(auth.code==401)return err("鉴权失败：登录已过期(401)，请打开账号重新登录");
                if(auth.code>=300&&auth.code<400)
                    return err("鉴权失败：会话未登录，"+redirectNote(auth)+"，请打开账号重新登录");
                if(auth.code==403){
                    String low=auth.body.trim().toLowerCase(Locale.US);
                    if(low.startsWith("<")||low.contains("cloudflare")||low.contains("just a moment")||low.contains("attention required"))
                        return err("鉴权被风控/WAF拦截(403)"+(hasProxy?"，该号代理节点可能被拦，请换节点":"")+"，不是登录过期");
                    return err("鉴权失败：会话未登录(403)，请打开账号重新登录");
                }
                if(retryableCode(auth.code))
                    authErr=err("鉴权接口暂时异常 HTTP "+auth.code+"（已重试2次）");
                else if(auth.code<200||auth.code>=300)
                    authErr=err("鉴权接口返回 HTTP "+auth.code);
                else{
                    JSONObject v=null;
                    try{v=new JSONObject(auth.body);}catch(Exception ignored){}
                    if(v==null)authErr=err("鉴权响应解析失败 HTTP "+auth.code+"（返回长度"+auth.body.length()+"）");
                    else if(!v.optBoolean("ok"))return err("鉴权失败：会话未登录，请打开账号登录");
                    else authOk=true;
                }
            }catch(Exception e){
                if(ctx.aborted)throw e;
                authErr=err("鉴权请求失败："+msg(e)+(hasProxy?"（该号配了代理，可能是代理不通）":""));
            }
            ctx.stage(authOk?"登录正常，正在查询额度…"
                :"鉴权接口异常，仍直查额度确认…");
            String action=cachedAction!=null?cachedAction:DEFAULT_ACTION;
            JSONObject parsed=postAction(ctx,proxy,lang,action);
            String firstErr=ctx.lastActionError;
            if(parsed==null&&authErr!=null&&!ctx.aborted)
                firstErr="鉴权阶段失败（"+authErr.optString("error")+"）；直查额度也失败："+firstErr;
            if(parsed==null&&!ctx.aborted&&ctx.remainingMs()>5000){
                ctx.stage("额度接口没读到，正在更新接口地址重试…");
                String fresh=discover(ctx,proxy,lang);
                if(fresh!=null&&!fresh.equals(action)){
                    cachedAction=fresh;
                    parsed=postAction(ctx,proxy,lang,fresh);
                    if(parsed==null)firstErr=firstErr+"；换新 action_id 后仍失败："+ctx.lastActionError;
                }else if(fresh==null){
                    firstErr=firstErr+"；action_id 自动发现失败（"+ctx.lastActionError+"）";
                }else{
                    firstErr=firstErr+"；action_id 未变化，网站接口可能改版";
                }
            }
            if(parsed==null)return err("额度读取失败："+firstErr);
            parsed.put("ok",true); parsed.put("source","api");
            return parsed;
        }catch(Exception e){
            if(ctx.aborted)return err("已取消读取");
            return err("额度接口请求失败："+msg(e));
        }
    }
    static JSONObject postAction(Ctx ctx,String proxy,String lang,String action){
        try{
            Resp r=reqRetry(ctx,"额度查询","POST",ORIGIN+"/",proxy,lang,"[{\"includeAgreement\":true}]",
                "text/x-component","text/plain;charset=UTF-8",action);
            if(r.code>=300&&r.code<400){
                ctx.lastActionError="额度 action "+redirectNote(r)+"（会话未登录或登录已过期）";
                return null;
            }
            if(r.code<200||r.code>=300){
                ctx.lastActionError="额度 action 返回 HTTP "+r.code
                    +(r.code==401?"（登录已过期）"
                      :r.code==403?"（可能被风控或 action_id 已失效）"
                      :r.code==404?"（action_id 可能已失效）"
                      :retryableCode(r.code)?"（已重试2次仍异常）":"");
                return null;
            }
            JSONObject parsed=parseRsc(r.body);
            if(parsed==null)ctx.lastActionError="额度 action 返回200但没解析到用量字段（网站可能改版，返回长度"+r.body.length()+"）";
            return parsed;
        }catch(Exception e){
            ctx.lastActionError="额度 action 请求失败："+msg(e);
            return null;
        }
    }
    static String discover(Ctx ctx,String proxy,String lang){
        try{
            Resp home=reqRetry(ctx,"接口发现","GET",ORIGIN+"/",proxy,lang,null,"text/html,application/json",null,null);
            if(home.code>=300&&home.code<400){ctx.lastActionError="首页"+redirectNote(home);return null;}
            if(home.code<200||home.code>=300){ctx.lastActionError="首页返回 HTTP "+home.code;return null;}
            List<String> paths=new ArrayList<>();
            Matcher m=Pattern.compile("/_next/static/[^\"'\\\\ ]+\\.js").matcher(home.body);
            while(m.find()&&paths.size()<12){String p=m.group(); if(!paths.contains(p))paths.add(p);}
            if(paths.isEmpty()){ctx.lastActionError="首页没找到 JS 资源（可能未登录或改版）";return null;}
            for(String p:paths){
                ctx.checkAlive();
                try{
                    Resp js=req(ctx,"GET",ORIGIN+p,proxy,lang,null,"application/javascript",null,null);
                    if(js.code<200||js.code>=300)continue;
                    String id=extractAction(js.body);
                    if(id!=null)return id;
                }catch(Exception e){if(ctx.aborted)throw e;}
            }
            ctx.lastActionError="JS 里没找到 fetchSubscriptionAction（网站可能改版）";
        }catch(Exception e){
            ctx.lastActionError="接口发现失败："+msg(e);
        }
        return null;
    }
    static String extractAction(String js){
        int pos=js.indexOf("fetchSubscriptionAction"); if(pos<0)return null;
        String slice=js.substring(Math.max(0,pos-220),pos);
        int ref=slice.lastIndexOf("createServerReference"); if(ref>0)slice=slice.substring(ref);
        String[] parts=slice.split("\"");
        for(int i=parts.length-1;i>=0;i--){
            String p=parts[i];
            if(p.length()>=32&&p.length()<=64&&p.matches("[0-9a-fA-F]+"))return p;
        }
        return null;
    }
    static JSONObject parseRsc(String body){
        if(body==null||body.isEmpty())return null;
        for(String line:body.split("\n")){
            String t=line.trim();
            int a=t.indexOf('{'), b=t.indexOf('[');
            int start=a<0?b:(b<0?a:Math.min(a,b));
            if(start<0)continue;
            String json=t.substring(start);
            try{JSONObject found=findSub(new JSONObject(json),0); if(found!=null)return found;}catch(Exception ignored){}
            try{JSONObject found=findSub(new JSONArray(json),0); if(found!=null)return found;}catch(Exception ignored){}
        }
        // 兜底：整段里找 "usage":{...} 平衡括号片段（RSC 分行方式变化时）
        int idx=body.indexOf("\"usage\"");
        while(idx>=0){
            int brace=body.indexOf('{',idx);
            if(brace<0)break;
            String frag=balanced(body,brace);
            if(frag!=null){
                try{
                    JSONObject wrap=new JSONObject(); wrap.put("usage",new JSONObject(frag));
                    // 顶层字段（plan/topup）可能在 usage 同级，尽量从外层片段补
                    JSONObject mapped=mapSub(wrap); if(mapped!=null)return mapped;
                }catch(Exception ignored){}
            }
            idx=body.indexOf("\"usage\"",idx+7);
        }
        return null;
    }
    static String balanced(String s,int start){
        int depth=0; boolean inStr=false,esc=false;
        for(int i=start;i<s.length();i++){
            char ch=s.charAt(i);
            if(inStr){if(esc)esc=false;else if(ch=='\\')esc=true;else if(ch=='"')inStr=false;continue;}
            if(ch=='"')inStr=true;
            else if(ch=='{')depth++;
            else if(ch=='}'){depth--;if(depth==0)return s.substring(start,i+1);}
        }
        return null;
    }
    static JSONObject findSub(Object node,int depth){
        if(depth>8||node==null)return null;
        if(node instanceof JSONObject){
            JSONObject o=(JSONObject)node;
            JSONObject mapped=mapSub(o); if(mapped!=null)return mapped;
            Iterator<String> it=o.keys();
            while(it.hasNext()){JSONObject f=findSub(o.opt(it.next()),depth+1); if(f!=null)return f;}
        }else if(node instanceof JSONArray){
            JSONArray a=(JSONArray)node;
            for(int i=0;i<a.length();i++){JSONObject f=findSub(a.opt(i),depth+1); if(f!=null)return f;}
        }
        return null;
    }
    static String str(JSONObject o,String... keys){
        for(String k:keys){String v=o.optString(k,"").trim(); if(!v.isEmpty())return v;} return "";
    }
    static double numVal(JSONObject o,String... keys){
        for(String k:keys){
            if(!o.has(k)||o.isNull(k))continue;
            double v=o.optDouble(k,Double.NaN);
            if(!Double.isNaN(v))return v;
            try{return Double.parseDouble(o.optString(k,"").trim());}catch(Exception ignored){}
        }
        return Double.NaN;
    }
    static JSONObject mapSub(JSONObject node){
        JSONObject s=node.optJSONObject("subscription");
        if(s==null||s.optJSONObject("usage")==null)s=node;
        JSONObject u=s.optJSONObject("usage"); if(u==null)return null;
        if(!u.has("state")&&!u.has("percentUsed")&&!u.has("percent_used")
            &&!u.has("quotaStatus")&&!u.has("quota_status"))return null;
        try{
            JSONObject out=new JSONObject();
            String state=u.optString("state",""), qs=str(u,"quotaStatus","quota_status");
            out.put("state",state); out.put("quotaStatus",qs);
            boolean unlimited="UNLIMITED".equals(state);
            if(unlimited){out.put("unlimited",true);} // 不冒充已用0%，汇总单独处理
            else{
                double p=numVal(u,"percentUsed","percent_used");
                if(!Double.isNaN(p)&&p>=0)out.put("used",(int)Math.round(Math.max(0,Math.min(100,p))));
                else if("DEPLETED".equals(qs))out.put("used",100);
            }
            double resets=numVal(u,"resetsAt","resets_at");
            if(!Double.isNaN(resets)&&resets>1000000000.0){
                long ms=resets>100000000000.0?(long)resets:(long)(resets*1000);
                out.put("reset",ms);
            }else{
                String rs=str(u,"resetsAt","resets_at","resetAt","reset_at");
                if(!rs.isEmpty()){
                    try{out.put("reset",java.time.Instant.parse(rs).toEpochMilli());}
                    catch(Exception ignored){
                        try{out.put("reset",java.time.OffsetDateTime.parse(rs).toInstant().toEpochMilli());}
                        catch(Exception ignored2){}
                    }
                }
            }
            String tier=""; JSONObject tj=s.optJSONObject("tier");
            if(tj!=null)tier=tj.optString("name","").trim();
            String plan=str(s,"usageRowLabel","usage_row_label");
            if(plan.isEmpty())plan=tier;
            if(plan.isEmpty()){
                String st=str(s,"subscriptionType","subscription_type");
                plan="PAID".equals(st)?"订阅版":"COMPLIMENTARY".equals(st)?"赠送版":"FREE".equals(st)?"免费版":"基础额度";
            }
            out.put("plan",plan);
            String subType=str(s,"subscriptionType","subscription_type");
            if(!subType.isEmpty())out.put("subscriptionType",subType);
            String valLabel=str(s,"usageRowValueLabel","usage_row_value_label");
            if(!valLabel.isEmpty())out.put("valueLabel",valLabel);
            String sub=str(s,"statusSubtitle","status_subtitle","usageRowFooter","usage_row_footer");
            if(!sub.isEmpty())out.put("subtitle",sub);
            double tb=numVal(s,"topupBalance","topup_balance");
            if(!Double.isNaN(tb))out.put("topupBalance",tb);
            double tt=numVal(s,"topupTotal","topup_total");
            if(!Double.isNaN(tt))out.put("topupTotal",tt);
            String topLabel=str(s,"topupRowValueLabel","topup_row_value_label");
            if(!topLabel.isEmpty())out.put("topupLabel",topLabel);
            double extraYi=extraYi(out);
            if(extraYi>=0)out.put("extra",extraYi);
            // 没有任何真实用量数（已用/无限/额外）就不算读到，避免假成功
            if(!out.has("used")&&!unlimited&&!out.has("extra")&&!out.has("topupBalance"))
                return null;
            return out;
        }catch(Exception e){return null;}
    }
    // 额外额度统一成「亿」：优先标签里的亿/billion，其次大数值按个换算
    static double extraYi(JSONObject out){
        String label=out.optString("topupLabel","");
        Matcher m=Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*亿").matcher(label);
        if(m.find())return Double.parseDouble(m.group(1));
        m=Pattern.compile("(?i)(\\d+(?:\\.\\d+)?)\\s*(billion|million)").matcher(label);
        if(m.find()){double v=Double.parseDouble(m.group(1));
            return "billion".equalsIgnoreCase(m.group(2))?v*10:v/100.0;}
        if(out.has("topupBalance")){
            double bal=out.optDouble("topupBalance",-1);
            if(bal>=1000000)return bal/100000000.0;
            if(bal>=0&&out.has("topupTotal"))return -1; // 单位不明，只保留原始余额不冒充亿
        }
        return -1;
    }
}
