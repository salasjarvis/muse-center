package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;

// 回复汇总页：各账号回复集中一页，全局时间正序平铺、最新在最下面、自动滚到底。
// 只看汇总、无发送框（发消息去聊天群聊/叠话），两页拆清。
// 每条标明谁回复了谁（from → to）、原消息引用、时间、状态；完整内容、
// 长回复展开、复制、文件预览、搜索、只看失败并重试。
public class RepliesActivity extends Activity {
    static final int VIOLET=UiTokens.PRIMARY, AMBER=UiTokens.AMBER;
    boolean dark; int TEXT,SUB,CARD,LINE,INPUT,ROOTBG;
    LinearLayout listBox; EditText searchIn; Button failBtn, allBtn;
    ScrollView scrollView; TextView retryBanner;
    boolean onlyFailed=false, foreground=false;
    Handler handler=new Handler(Looper.getMainLooper());
    // 增量渲染：内容签名不变不重建列表（不跳屏、媒体不重启）；展开状态按条目保留
    String lastRenderSig=null, cachedItemsSig=null;
    List<Item> cachedItems=null;
    Set<String> expandedKeys=new HashSet<>();
    Runnable searchDebounce; boolean restoringSearch=false;
    // 重试结果接收：reqId 登记到共享 pending，轮询原生文件收终态写回历史。
    // 与叠话共用 pending_native_v1 登记，任一页在前台都能接管收尾，不再无人接收。
    static class Retry{
        int slot; String reqId,prompt,name,lastSig="",lastSeenSig=null,lastNote="";
        long started,lastProgress,lastCheck; boolean watchdog=false;
        List<String> queue=new ArrayList<>();
    }
    Map<Integer,Retry> pendingRetries=new LinkedHashMap<>();
    Set<String> terminalRecorded=new HashSet<>();
    Runnable retryPoll;

    static class Item{
        int slot; String name,role,text,from,to,quote,prompt; long ts; JSONArray media;
    }
    MediaViews mediaViews;

    SharedPreferences prefs(){return getSharedPreferences("dashboard",MODE_PRIVATE);}
    int dp(float v){return Math.round(v*0.86f*getResources().getDisplayMetrics().density);}
    GradientDrawable bg(int c,int r){GradientDrawable g=new GradientDrawable();g.setColor(c);g.setCornerRadius(dp(UiTokens.radius(r)));return g;}
    GradientDrawable bg(int c,int r,int stroke){GradientDrawable g=bg(c,r);if(stroke!=0)g.setStroke(dp(1),stroke);return g;}
    void palette(){TEXT=UiTokens.onSurface(dark);SUB=UiTokens.onSurfaceVariant(dark);
        CARD=UiTokens.surfaceContainerLow(dark);LINE=UiTokens.outlineVariant(dark);
        INPUT=UiTokens.surfaceContainerHigh(dark);ROOTBG=UiTokens.surface(dark);}
    TextView tv(String t,float s,int c,boolean bold){TextView v=new TextView(this);v.setText(t);v.setTextSize(UiTokens.textSize(s));
        v.setTextColor(c);if(bold)v.setTypeface(Typeface.DEFAULT_BOLD);v.setIncludeFontPadding(false);return v;}
    Button btn(String t,int bgc,int tc){Button b=new Button(this);b.setText(t);b.setTextColor(tc);b.setTextSize(UiTokens.textSize(14f));b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false);b.setSingleLine(true);b.setIncludeFontPadding(false);b.setGravity(Gravity.CENTER);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),bg(bgc,999),bg(UiTokens.MASK,999)));b.setPadding(dp(12),0,dp(12),0);
        b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));
        b.setStateListAnimator(null);b.setElevation(0);return b;}
    void toast(String t){Toast.makeText(this,t,Toast.LENGTH_LONG).show();}
    // 装饰背景：斜向渐变 + 两颗半透明光晕圆（纯图形，不拦截触摸）
    Drawable decorBg(){
        GradientDrawable base=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            UiTokens.pageGradient(dark));
        GradientDrawable orb1=new GradientDrawable();orb1.setShape(GradientDrawable.OVAL);
        orb1.setColor(dark?UiTokens.ORB_PRIMARY_DARK:UiTokens.ORB_PRIMARY_LIGHT);
        GradientDrawable orb2=new GradientDrawable();orb2.setShape(GradientDrawable.OVAL);
        orb2.setColor(dark?UiTokens.ORB_TEAL:UiTokens.ORB_ORANGE);
        LayerDrawable ld=new LayerDrawable(new Drawable[]{base,orb1,orb2});
        ld.setLayerInset(1,dp(190),-dp(150),-dp(120),dp(430));
        ld.setLayerInset(2,-dp(140),dp(430),dp(210),-dp(110));
        return ld;}
    // 最新在最下面：进入/刷新/搜索筛选/新回复一律无条件滚到底（二次延时兜异步媒体撑高）
    void scrollBottom(){
        if(scrollView==null)return;
        scrollView.post(()->scrollView.fullScroll(View.FOCUS_DOWN));
        scrollView.postDelayed(()->scrollView.fullScroll(View.FOCUS_DOWN),160);}

    JSONArray accounts(){try{return new JSONArray(prefs().getString("accounts","[]"));}catch(Exception e){return new JSONArray();}}
    JSONObject accountBySlot(int slot){JSONArray a=accounts();
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x!=null&&x.optInt("slot",0)==slot)return x;}return null;}
    String readFile(String name){
        try{File f=new File(getFilesDir(),name);if(!f.exists())return null;
            if(f.length()>8*1024*1024)return null;
            byte[] buf=new byte[(int)f.length()];int off=0;
            FileInputStream is=new FileInputStream(f);
            while(off<buf.length){int n=is.read(buf,off,buf.length-off);if(n<0)break;off+=n;}
            is.close();return new String(buf,0,off,"UTF-8");}catch(Exception e){return null;}}

    List<Item> loadItems(){
        List<Item> out=new ArrayList<>();
        for(int slot=1;slot<=10;slot++){
            String t=readFile("quad_history_slot"+slot+".json");if(t==null)continue;
            JSONArray a;try{a=new JSONArray(t);}catch(Exception e){continue;}
            JSONObject acc=accountBySlot(slot);
            String name=acc!=null?acc.optString("name","槽位"+slot):"槽位"+slot;
            for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o==null)continue;
                Item it=new Item();it.slot=slot;it.name=name;
                it.role=o.optString("role");it.text=o.optString("text");it.ts=o.optLong("ts",0);
                it.from=o.optString("from");it.to=o.optString("to");it.quote=o.optString("quote");
                it.prompt=o.optString("prompt");
                it.media=o.optJSONArray("media");
                if(it.from.isEmpty())it.from="user".equals(it.role)?"我":name;
                if(it.to.isEmpty())it.to="user".equals(it.role)?"@"+name:"我";
                out.add(it);}
        }
        // 全局时间正序：旧在上、新在下；同刻按槽位稳定排序
        Collections.sort(out,(x,y)->x.ts!=y.ts?Long.compare(x.ts,y.ts):Integer.compare(x.slot,y.slot));
        return out;
    }

    String historySig(){
        StringBuilder sb=new StringBuilder();
        for(int slot=1;slot<=10;slot++){
            File f=new File(getFilesDir(),"quad_history_slot"+slot+".json");
            sb.append(slot).append(':').append(f.exists()?f.lastModified():0)
              .append(':').append(f.exists()?f.length():0).append(';');}
        return sb.toString();}
    List<Item> itemsCached(){
        String sig=historySig();
        if(cachedItems!=null&&sig.equals(cachedItemsSig))return cachedItems;
        cachedItems=loadItems();cachedItemsSig=sig;return cachedItems;}
    // ---- 共享 pending 登记（与 QuadActivity 同格式）----
    JSONObject pendingAll(){
        try{return new JSONObject(prefs().getString("pending_native_v1","{}"));}
        catch(Exception e){return new JSONObject();}}
    JSONObject pendingOf(int slot){return pendingAll().optJSONObject(String.valueOf(slot));}
    void pendingPut(int slot,String reqId,String prompt,String name,long started,List<String> queue){
        try{JSONObject all=pendingAll();JSONObject o=new JSONObject();
            o.put("reqId",reqId);o.put("prompt",prompt);o.put("name",name);
            o.put("started",started);o.put("origin","replies");
            JSONArray q=new JSONArray();if(queue!=null)for(String t:queue)q.put(t);
            o.put("queue",q);all.put(String.valueOf(slot),o);
            prefs().edit().putString("pending_native_v1",all.toString()).apply();
        }catch(Exception ignored){}}
    void pendingClear(int slot,String reqId){
        try{JSONObject all=pendingAll();JSONObject o=all.optJSONObject(String.valueOf(slot));
            if(o!=null&&reqId.equals(o.optString("reqId"))){
                all.remove(String.valueOf(slot));
                prefs().edit().putString("pending_native_v1",all.toString()).apply();}
        }catch(Exception ignored){}}
    // 历史写入与叠话同格式：终态由本页接管时写回，叠话靠历史文件同步显示
    void addHistory(int slot,String role,String text,String from,String to,String quote,JSONArray media){
        JSONArray a;String t=readFile("quad_history_slot"+slot+".json");
        try{a=t==null?new JSONArray():new JSONArray(t);}catch(Exception e){a=new JSONArray();}
        JSONObject o=new JSONObject();
        try{o.put("role",role);o.put("text",text);o.put("ts",System.currentTimeMillis());
            if(media!=null&&media.length()>0)o.put("media",media);
            if(from!=null&&!from.isEmpty())o.put("from",from);
            if(to!=null&&!to.isEmpty())o.put("to",to);
            if(quote!=null&&!quote.isEmpty()){
                o.put("quote",quote.length()>120?quote.substring(0,120):quote);
                o.put("prompt",quote);}
        }catch(Exception ignored){}
        a.put(o);
        try{while(a.length()>50)a.remove(0);
            File tmp=new File(getFilesDir(),"quad_history_slot"+slot+".tmp."+System.nanoTime());
            FileOutputStream os=new FileOutputStream(tmp);
            os.write(a.toString().getBytes("UTF-8"));os.close();
            File dst=new File(getFilesDir(),"quad_history_slot"+slot+".json");
            if(!tmp.renameTo(dst)){dst.delete();tmp.renameTo(dst);}}catch(Exception ignored){}
        cachedItems=null;cachedItemsSig=null;
    }
    String accName(int slot){JSONObject a=accountBySlot(slot);
        return a!=null?a.optString("name","槽位"+slot):"槽位"+slot;}

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        dark=prefs().getBoolean("dark",false);palette();
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(decorBg());
        LinearLayout bar=new LinearLayout(this);bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);bar.setPadding(dp(8),dp(6),dp(8),dp(6));
        GradientDrawable barBg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            UiTokens.headerGradient(dark));
        barBg.setCornerRadii(new float[]{0,0,0,0,dp(22),dp(22),dp(22),dp(22)});
        bar.setBackground(barBg);bar.setElevation(dp(5));
        Button back=btn("‹",UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);back.setTextSize(UiTokens.textSize(20));
        back.setOnClickListener(v->finish());
        bar.addView(back,new LinearLayout.LayoutParams(dp(44),dp(44)));
        LinearLayout tt=new LinearLayout(this);tt.setOrientation(LinearLayout.VERTICAL);tt.setPadding(dp(8),0,dp(4),0);
        tt.addView(tv("回复汇总",16,UiTokens.ON_PRIMARY,true));
        TextView sub=tv("只看汇总 · 最新在最下面 · 发消息去聊天",11,UiTokens.ON_HEADER_SUB,false);tt.addView(sub);
        bar.addView(tt,new LinearLayout.LayoutParams(0,-2,1));
        Button refresh=btn("刷新",UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);
        refresh.setOnClickListener(v->render());
        bar.addView(refresh,new LinearLayout.LayoutParams(dp(56),dp(44)));
        root.addView(bar,new LinearLayout.LayoutParams(-1,dp(56)));
        // 搜索 + 筛选一行
        LinearLayout tools=new LinearLayout(this);tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);tools.setPadding(dp(8),dp(8),dp(8),dp(8));
        tools.setBackground(bg(CARD,18,LINE));tools.setElevation(dp(4));
        searchIn=new EditText(this);searchIn.setHint("搜索回复内容/成员…");
        searchIn.setTextColor(TEXT);searchIn.setHintTextColor(SUB);searchIn.setTextSize(UiTokens.textSize(13));
        searchIn.setBackground(bg(INPUT,12,LINE));searchIn.setPadding(dp(10),dp(4),dp(10),dp(4));
        searchIn.setSingleLine(true);
        searchIn.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){
                if(restoringSearch)return;
                // 防抖：连续输入不逐字整表重建；筛选后自动滚到底看最新匹配
                if(searchDebounce!=null)handler.removeCallbacks(searchDebounce);
                searchDebounce=()->render(true);
                handler.postDelayed(searchDebounce,250);}
            public void afterTextChanged(Editable s){}});
        tools.addView(searchIn,new LinearLayout.LayoutParams(0,dp(42),1));
        allBtn=btn("全部",VIOLET,UiTokens.ON_PRIMARY);
        allBtn.setOnClickListener(v->{onlyFailed=false;render(true);});
        LinearLayout.LayoutParams ap=new LinearLayout.LayoutParams(dp(54),dp(42));ap.leftMargin=dp(6);
        tools.addView(allBtn,ap);
        failBtn=btn("只看失败",INPUT,TEXT);
        failBtn.setOnClickListener(v->{onlyFailed=true;render(true);});
        LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(dp(72),dp(42));fp.leftMargin=dp(6);
        tools.addView(failBtn,fp);
        LinearLayout.LayoutParams toolsLp=new LinearLayout.LayoutParams(-1,-2);
        toolsLp.setMargins(dp(10),dp(10),dp(10),dp(2));root.addView(tools,toolsLp);
        // 重试进行中状态条：原地更新文字，不重建列表不跳屏
        retryBanner=tv("",12.5f,UiTokens.primaryText(dark),true);
        retryBanner.setBackground(bg(UiTokens.warningBanner(dark),0,AMBER));
        retryBanner.setPadding(dp(12),dp(7),dp(12),dp(7));
        retryBanner.setVisibility(View.GONE);
        root.addView(retryBanner,new LinearLayout.LayoutParams(-1,-2));
        ScrollView sv=new ScrollView(this);sv.setFillViewport(true);scrollView=sv;
        listBox=new LinearLayout(this);listBox.setOrientation(LinearLayout.VERTICAL);
        listBox.setPadding(dp(8),dp(6),dp(8),dp(12));
        sv.addView(listBox,new ScrollView.LayoutParams(-1,-2));
        root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        mediaViews=new MediaViews(this,dark,TEXT,SUB,INPUT,LINE);
        if(b!=null){
            onlyFailed=b.getBoolean("onlyFailed",false);
            String q=b.getString("q","");
            if(!q.isEmpty()){restoringSearch=true;searchIn.setText(q);restoringSearch=false;}
            render(); // 进入一律滚到底看最新，不恢复旧滚动位置
        }else render();
    }
    @Override protected void onResume(){super.onResume();foreground=true;
        if(prefs().getBoolean("dark",false)!=dark){recreate();return;}
        adoptPending();render();startRetryPoll();}
    @Override protected void onPause(){super.onPause();foreground=false;
        if(retryPoll!=null)handler.removeCallbacks(retryPoll);
        if(searchDebounce!=null)handler.removeCallbacks(searchDebounce);}
    @Override protected void onDestroy(){
        handler.removeCallbacksAndMessages(null);
        if(mediaViews!=null)mediaViews.release();super.onDestroy();}
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if(searchIn!=null)out.putString("q",searchIn.getText().toString());
        out.putBoolean("onlyFailed",onlyFailed);
        if(scrollView!=null)out.putInt("scrollY",scrollView.getScrollY());}
    // 接管共享 pending：叠话发出/上次重试未收尾的请求，本页在前台就负责收终态
    void adoptPending(){
        JSONObject all=pendingAll();
        for(int slot=1;slot<=10;slot++){
            JSONObject o=all.optJSONObject(String.valueOf(slot));if(o==null)continue;
            String reqId=o.optString("reqId");if(reqId.isEmpty())continue;
            Retry cur=pendingRetries.get(slot);
            if(cur!=null&&reqId.equals(cur.reqId))continue;
            Retry r=new Retry();r.slot=slot;r.reqId=reqId;
            r.prompt=o.optString("prompt");r.name=o.optString("name",accName(slot));
            r.started=o.optLong("started",System.currentTimeMillis());
            // 无进展基准：原生文件最后变化时间与开始时间取晚者，避免刚接管就误判超时
            File nf=new File(getFilesDir(),"quad_native_slot"+slot+".json");
            r.lastProgress=Math.max(r.started,nf.exists()?nf.lastModified():0);
            r.lastSeenSig=nf.exists()?nf.lastModified()+":"+nf.length():"";
            r.watchdog=o.optBoolean("watchdog",false);
            JSONArray q=o.optJSONArray("queue");
            if(q!=null)for(int i=0;i<q.length();i++)r.queue.add(q.optString(i));
            pendingRetries.put(slot,r);
        }
        updateRetryBanner();
    }
    void startRetryPoll(){
        if(retryPoll==null)retryPoll=new Runnable(){public void run(){
            if(!foreground)return;
            pollRetries();
            if(!pendingRetries.isEmpty())handler.postDelayed(this,300);}};
        handler.removeCallbacks(retryPoll);
        if(foreground&&!pendingRetries.isEmpty())handler.postDelayed(retryPoll,300);
    }
    void updateRetryBanner(){
        if(retryBanner==null)return;
        if(pendingRetries.isEmpty()){retryBanner.setVisibility(View.GONE);return;}
        StringBuilder sb=new StringBuilder();
        for(Retry r:pendingRetries.values()){
            if(sb.length()>0)sb.append("\n");
            long wait=Math.max(0,(System.currentTimeMillis()-r.started)/1000);
            sb.append(r.watchdog?"◐ ":"◐ ").append(r.name)
              .append(r.watchdog?" 已超时明示，仍在等迟到回复（已等待 ":" 回复中（已等待 ")
              .append(wait).append(" 秒）");
            if(!r.lastNote.isEmpty())sb.append(" · ").append(r.lastNote);
            if(!r.queue.isEmpty())sb.append(" · 后面排队 ").append(r.queue.size()).append(" 条");
        }
        retryBanner.setText(sb.toString());
        retryBanner.setVisibility(View.VISIBLE);
    }
    // 轮询终态：签名=mtime+长度，解析成功且 reqId 匹配才消费；
    // 解析失败/reqId 不符不消费签名并定时复读，终态不因同 mtime 或半截文件被漏掉。
    void pollRetries(){
        if(pendingRetries.isEmpty()){updateRetryBanner();return;}
        long now=System.currentTimeMillis();
        for(Retry r:new ArrayList<>(pendingRetries.values())){
            File f=new File(getFilesDir(),"quad_native_slot"+r.slot+".json");
            String sig=f.exists()?f.lastModified()+":"+f.length():"";
            // lastSeenSig 只判文件是否变化；lastSig 只在成功处理本 reqId 后消费。
            // 两者分开，解析失败/他条文件不会每轮都误刷新进展时间、拖死看门狗。
            boolean changed=!sig.equals(r.lastSeenSig);
            r.lastSeenSig=sig;
            if(changed)r.lastProgress=now; // 文件有变化=服务还活着（含排队在他条后面）
            if(!changed&&now-r.lastCheck<2000){
                checkRetryWatchdog(r,now);
                continue;
            }
            r.lastCheck=now;
            String t=readFile("quad_native_slot"+r.slot+".json");
            if(t==null){checkRetryWatchdog(r,now);continue;} // 不消费签名，下轮复读
            JSONObject o;try{o=new JSONObject(t);}
            catch(Exception e){checkRetryWatchdog(r,now);continue;}
            if(!r.reqId.equals(o.optString("reqId"))){
                checkRetryWatchdog(r,now);continue;} // 他条请求的文件，不消费
            r.lastSig=sig;
            String state=o.optString("state"),text=o.optString("text"),note=o.optString("note");
            r.lastNote=note.isEmpty()?state:note;
            if("done".equals(state)||"failed".equals(state)){
                finishRetry(r,state,text,note,o.optJSONArray("media"));
            }else checkRetryWatchdog(r,now);
        }
        updateRetryBanner();
    }
    // 看门狗：300 秒文件无任何变化（原生层流式空闲超时 180 秒），明示失败不无限等
    boolean checkRetryWatchdog(Retry r,long now){
        if(pendingRetries.get(r.slot)!=r)return false;
        if(r.watchdog){
            if(now-r.started>20*60_000L){
                pendingRetries.remove(r.slot);pendingClear(r.slot,r.reqId);
                updateRetryBanner();}
            return false;
        }
        if(now-r.lastProgress>300_000L&&now-r.started>300_000L){
            if(r.queue.isEmpty()){
                // 明示失败但保留迟到监听：终态迟到仍保存，不重复记失败
                r.watchdog=true;r.lastNote="等待超时已明示";
                if(terminalRecorded.add(r.reqId+":watchdog")&&!alreadyRecorded(r,"failed",""))
                    addHistory(r.slot,"failed",
                        "等待超时：300 秒无任何进展，服务可能已退出。可再次重试。\n[prompt]"+r.prompt,
                        r.name,"我",r.prompt,null);
                try{JSONObject all=pendingAll();
                    JSONObject o=all.optJSONObject(String.valueOf(r.slot));
                    if(o!=null&&r.reqId.equals(o.optString("reqId"))){
                        o.put("watchdog",true);all.put(String.valueOf(r.slot),o);
                        prefs().edit().putString("pending_native_v1",all.toString()).apply();}
                }catch(Exception ignored){}
                toast(r.name+" 等待超时已明示，迟到回复仍会保存");
                updateRetryBanner();render();
            }else{
                finishRetry(r,"failed","","等待超时：300 秒无任何进展，服务可能已退出。可再次重试。");
            }
            return true;}
        return false;
    }
    boolean alreadyRecorded(Retry r,String state,String text){
        String t=readFile("quad_history_slot"+r.slot+".json");if(t==null)return false;
        JSONArray a;try{a=new JSONArray(t);}catch(Exception e){return false;}
        String wantRole="done".equals(state)?"assistant":"failed";
        for(int i=a.length()-1;i>=0;i--){JSONObject o=a.optJSONObject(i);if(o==null)continue;
            if(o.optLong("ts",0)<r.started-1000)break;
            if(!wantRole.equals(o.optString("role")))continue;
            if(!r.prompt.equals(o.optString("prompt")))continue;
            if("done".equals(state)&&!text.equals(o.optString("text")))continue;
            return true;}
        return false;
    }
    void finishRetry(Retry r,String state,String text,String note){
        finishRetry(r,state,text,note,null);}
    void finishRetry(Retry r,String state,String text,String note,JSONArray media){
        String key=r.reqId+":"+state;
        pendingRetries.remove(r.slot);
        pendingClear(r.slot,r.reqId);
        if(terminalRecorded.add(key)&&!alreadyRecorded(r,state,text)){
            if("done".equals(state)&&(!text.trim().isEmpty()||(media!=null&&media.length()>0))){
                addHistory(r.slot,"assistant",text,r.name,"我",r.prompt,media);
                toast(r.name+(r.watchdog?" 迟到回复已保存":" 已回复")+"，结果在下方列表");
            }else if("done".equals(state)){
                addHistory(r.slot,"failed","重试返回空回复\n[prompt]"+r.prompt,r.name,"我",r.prompt,null);
                toast(r.name+" 返回空回复，已记为失败可再重试");
            }else{
                String msg=note==null||note.isEmpty()?"发送失败":note;
                addHistory(r.slot,"failed",msg+"\n[prompt]"+r.prompt,r.name,"我",r.prompt,null);
                toast(r.name+" 重试失败："+msg);
            }
        }
        // 排队下一条由收尾方接管派发（叠话排队的消息不在本页就没人发）
        dispatchQueued(r);
        updateRetryBanner();
        render(); // 新结果在最下面，自动滚到底
        startRetryPoll();
    }
    void dispatchQueued(Retry prev){
        List<String> q=new ArrayList<>(prev.queue);
        while(!q.isEmpty()){
            String next=q.remove(0);
            JSONObject acc=accountBySlot(prev.slot);
            if(acc==null){
                addHistory(prev.slot,"failed","账号卡已删除，排队消息未发送\n[prompt]"+next,
                    prev.name,"我",next,null);
                continue;
            }
            Retry r=new Retry();r.slot=prev.slot;r.prompt=next;r.name=accName(prev.slot);
            r.reqId=UUID.randomUUID().toString();r.started=System.currentTimeMillis();
            r.lastProgress=r.started;r.queue=q;
            File nf=new File(getFilesDir(),"quad_native_slot"+r.slot+".json");
            r.lastSeenSig=nf.exists()?nf.lastModified()+":"+nf.length():"";
            pendingPut(r.slot,r.reqId,next,r.name,r.started,q);
            if(startNative(r,acc)){
                pendingRetries.put(r.slot,r);
                toast("排队消息已自动发给 "+r.name);
            }else{
                pendingClear(r.slot,r.reqId);
                addHistory(r.slot,"failed","排队消息启动失败\n[prompt]"+next,r.name,"我",next,null);
                // 继续处理后面排队的，不整队丢失
                Retry rest=new Retry();rest.slot=prev.slot;rest.name=prev.name;rest.queue=q;
                dispatchQueued(rest);
            }
            return;
        }
    }
    boolean startNative(Retry r,JSONObject acc){
        Class<?>[] cls={Slot1ChatService.class,Slot2ChatService.class,Slot3ChatService.class,
            Slot4ChatService.class,Slot5ChatService.class,Slot6ChatService.class,Slot7ChatService.class,
            Slot8ChatService.class,Slot9ChatService.class,Slot10ChatService.class};
        Intent in=new Intent(this,cls[r.slot-1]);
        in.putExtra("reqId",r.reqId);in.putExtra("prompt",r.prompt);
        if(acc!=null){in.putExtra("proxy",acc.optString("proxy"));
            in.putExtra("ua",acc.optString("fp_ua"));in.putExtra("lang",acc.optString("fp_lang"));}
        try{startService(in);return true;}
        catch(Exception e){toast("启动失败："+e.getMessage());return false;}
    }

    void render(){render(false);}
    void render(boolean toBottomIgnored){ // 参数保留兼容旧调用；一律滚到底
        if(listBox==null)return;
        allBtn.setBackground(bg(onlyFailed?INPUT:VIOLET,12));
        allBtn.setTextColor(onlyFailed?TEXT:UiTokens.ON_PRIMARY);
        failBtn.setBackground(bg(onlyFailed?AMBER:INPUT,12));
        String q=searchIn==null?"":searchIn.getText().toString().trim().toLowerCase(Locale.CHINA);
        // 内容+筛选签名不变直接跳过重建：刷新/onResume 不跳屏、视频音频不重启、展开不丢
        String sig=historySig()+"|"+q+"|"+onlyFailed;
        if(sig.equals(lastRenderSig)&&listBox.getChildCount()>0){
            scrollBottom(); // 内容没变不重建（不跳屏/媒体不重启），但刷新仍滚到底
            return;}
        lastRenderSig=sig;
        if(mediaViews!=null)mediaViews.release();
        listBox.removeAllViews();
        List<Item> items=itemsCached(); // 已全局时间正序
        List<Item> shown=new ArrayList<>();
        for(Item it:items){
            if(onlyFailed&&!"failed".equals(it.role))continue;
            if(!q.isEmpty()){
                String hay=(it.name+" "+it.from+" "+it.to+" "+it.text+" "+it.quote).toLowerCase(Locale.CHINA);
                if(!hay.contains(q))continue;}
            shown.add(it);
        }
        if(shown.isEmpty()){
            TextView t=tv(onlyFailed?"没有失败记录。":"暂无回复。在叠话发一句话，这里集中显示谁回复了什么。",13,SUB,false);
            t.setGravity(Gravity.CENTER);t.setPadding(dp(16),dp(40),dp(16),dp(16));
            listBox.addView(t);
            scrollBottom();
            return;
        }
        // 全局时间正序平铺（不按账号分组）：旧在上、最新在最下面
        TextView head=tv("共 "+shown.size()+" 条 · 时间正序 · 最新在最下面",12,SUB,true);
        head.setGravity(Gravity.CENTER);head.setBackground(bg(INPUT,12,LINE));
        head.setPadding(dp(10),dp(6),dp(10),dp(6));
        LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);
        hp.topMargin=dp(4);hp.bottomMargin=dp(10);listBox.addView(head,hp);
        for(int i=0;i<shown.size();i++){
            View c=card(shown.get(i));
            // 入场动画只给最下面几条（滚到底后正好看见），适度不跳屏
            int fromEnd=shown.size()-1-i;
            if(fromEnd<6){c.setAlpha(0f);c.setTranslationY(dp(14));
                c.animate().alpha(1f).translationY(0).setDuration(300)
                 .setStartDelay((5-fromEnd)*45L)
                 .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();}
            listBox.addView(c);
        }
        scrollBottom(); // 进入/刷新/搜索筛选/新回复一律滚到底
    }

    View card(final Item it){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        boolean failed="failed".equals(it.role);
        GradientDrawable cardBg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            failed?(dark?new int[]{UiTokens.replyCardGradientStart(true,true),UiTokens.surfaceContainerLow(true)}:new int[]{UiTokens.replyCardGradientStart(false,true),UiTokens.ON_PRIMARY})
                  :(dark?new int[]{UiTokens.replyCardGradientStart(true,false),UiTokens.surfaceContainerLow(true)}:new int[]{UiTokens.ON_PRIMARY,UiTokens.replyCardGradientEnd(false,false)}));
        cardBg.setCornerRadius(dp(18));cardBg.setStroke(dp(1),failed?UiTokens.DANGER:LINE);
        box.setBackground(cardBg);box.setElevation(dp(3));
        if(Build.VERSION.SDK_INT>=28){box.setOutlineSpotShadowColor(dark?UiTokens.SHADOW:UiTokens.PRIMARY);
            box.setOutlineAmbientShadowColor(dark?UiTokens.SHADOW:UiTokens.PRIMARY_SOFT);}
        box.setPadding(dp(12),dp(10),dp(12),dp(10));
        LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,-2);bp.bottomMargin=dp(9);
        box.setLayoutParams(bp);
        String state=failed?"✕ 失败":"user".equals(it.role)?"● 已发送":"● 已回复";
        String time=it.ts>0?new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date(it.ts)):"";
        LinearLayout headRow=new LinearLayout(this);headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView rel=tv(it.from+" → "+it.to,13,failed?UiTokens.DANGER:VIOLET,true);
        rel.setSingleLine(true);rel.setEllipsize(TextUtils.TruncateAt.END);
        headRow.addView(rel,new LinearLayout.LayoutParams(0,-2,1));
        TextView pill=tv(state+" · "+time,11,
            failed?UiTokens.ON_PRIMARY:(UiTokens.primaryText(dark)),true);
        pill.setGravity(Gravity.CENTER);pill.setPadding(dp(8),dp(3),dp(8),dp(3));
        pill.setBackground(bg(failed?UiTokens.DANGER:(UiTokens.selectedContainer(dark)),10));
        headRow.addView(pill,new LinearLayout.LayoutParams(-2,-2));
        box.addView(headRow);
        if(!it.quote.isEmpty()){
            TextView qt=tv("引用原消息："+it.quote,11.5f,SUB,false);
            qt.setBackground(bg(INPUT,8));qt.setPadding(dp(8),dp(5),dp(8),dp(5));
            LinearLayout.LayoutParams qp=new LinearLayout.LayoutParams(-1,-2);qp.topMargin=dp(6);
            box.addView(qt,qp);
        }
        String body=it.text;
        String prompt="";
        int pi=body.indexOf("\n[prompt]");
        if(pi>=0){prompt=body.substring(pi+9);body=body.substring(0,pi);}
        final String fullBody=body;
        final String retryPrompt=!prompt.isEmpty()?prompt
            :(it.prompt!=null&&!it.prompt.isEmpty()?it.prompt:it.quote);
        final String itemKey=it.slot+":"+it.ts+":"+body.hashCode();
        final TextView content=tv(body,13.5f,TEXT,false);
        content.setLineSpacing(0,1.15f);
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2);cp.topMargin=dp(6);
        box.addView(content,cp);
        // 生成的东西直接看：图片/SVG/HTML动画/视频/音频/文档文件卡
        if(it.media!=null&&it.media.length()>0&&mediaViews!=null){
            mediaViews.addAll(box,it.media,false);
        }else if("assistant".equals(it.role)&&!body.contains("http")
                &&(body.contains("图在这里")||body.contains("文件在这里")
                   ||body.contains("视频在这里")||body.contains("在这里。"))){
            TextView hint=tv("⚠ 这条是旧记录，生成文件当时没保存下来；重新发一次，新版会直接显示图片/网页/动画/视频。",
                12,UiTokens.DANGER,false);
            hint.setBackground(bg(INPUT,8));hint.setPadding(dp(8),dp(6),dp(8),dp(6));
            LinearLayout.LayoutParams hlp=new LinearLayout.LayoutParams(-1,-2);
            hlp.topMargin=dp(6);box.addView(hint,hlp);
        }
        // 文件预览：链接逐个出预览按钮
        Matcher m=Pattern.compile("https?://[^\\s<>\"'）)]+").matcher(body);
        Set<String> seen=new HashSet<>();
        while(m.find()){
            String url=m.group();
            while(url.endsWith(".")||url.endsWith(",")||url.endsWith("。"))url=url.substring(0,url.length()-1);
            if(!seen.add(url))continue;
            final String fu=url;
            Button fb=btn("📎 预览文件："+shortUrl(url),INPUT,TEXT);
            fb.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            fb.setOnClickListener(v->preview(fu));
            LinearLayout.LayoutParams flp=new LinearLayout.LayoutParams(-1,dp(38));flp.topMargin=dp(6);
            box.addView(fb,flp);
            if(seen.size()>=6)break;
        }
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(-1,dp(38));rp.topMargin=dp(8);
        if(body.length()>360){
            boolean exp=expandedKeys.contains(itemKey);
            if(!exp){content.setMaxLines(8);content.setEllipsize(TextUtils.TruncateAt.END);}
            final Button fold=btn(exp?"收起":"展开全文",INPUT,TEXT);
            fold.setOnClickListener(v->{
                // 原地展开/收起，不整表重建不跳屏；状态保留到下次刷新
                if(expandedKeys.contains(itemKey)){expandedKeys.remove(itemKey);
                    content.setMaxLines(8);content.setEllipsize(TextUtils.TruncateAt.END);
                    fold.setText("展开全文");}
                else{expandedKeys.add(itemKey);content.setMaxLines(Integer.MAX_VALUE);
                    content.setEllipsize(null);fold.setText("收起");}});
            row.addView(fold,new LinearLayout.LayoutParams(0,dp(38),1));
        }
        Button copy=btn("复制",INPUT,TEXT);
        copy.setOnClickListener(v->{
            android.content.ClipboardManager cb=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            cb.setPrimaryClip(ClipData.newPlainText("reply",fullBody));toast("已复制");});
        LinearLayout.LayoutParams cop=new LinearLayout.LayoutParams(0,dp(38),1);
        if(row.getChildCount()>0)cop.leftMargin=dp(6);
        row.addView(copy,cop);
        if(failed){
            Button retry=btn("重试",AMBER,UiTokens.PRIMARY_DARK);
            retry.setOnClickListener(v->retry(it,retryPrompt));
            LinearLayout.LayoutParams rep=new LinearLayout.LayoutParams(0,dp(38),1);rep.leftMargin=dp(6);
            row.addView(retry,rep);
        }
        box.addView(row,rp);
        return box;
    }
    String shortUrl(String u){return u.length()>42?u.substring(0,42)+"…":u;}

    void retry(Item it,String prompt){
        if(prompt==null||prompt.trim().isEmpty()){toast("原消息不见了，无法重试");return;}
        JSONObject acc=accountBySlot(it.slot);
        if(acc==null){toast("账号卡已不存在，无法重试（原消息还在，可复制后手动发）");return;}
        // 同槽位已有进行中请求：不并发派发覆盖单文件终态，明示等待
        adoptPending();
        if(pendingRetries.containsKey(it.slot)){
            startRetryPoll();
            Retry cur=pendingRetries.get(it.slot);
            toast(it.name+(cur.watchdog
                ?" 上一条已超时明示、仍在等迟到回复，稍后再重试避免覆盖"
                :" 还有进行中的请求，完成后再重试，避免结果互相覆盖"));return;}
        Retry r=new Retry();r.slot=it.slot;r.prompt=prompt;r.name=it.name;
        r.reqId=UUID.randomUUID().toString();r.started=System.currentTimeMillis();
        r.lastProgress=r.started;
        File nf=new File(getFilesDir(),"quad_native_slot"+r.slot+".json");
        r.lastSeenSig=nf.exists()?nf.lastModified()+":"+nf.length():"";
        pendingPut(r.slot,r.reqId,prompt,r.name,r.started,r.queue);
        if(!startNative(r,acc)){pendingClear(r.slot,r.reqId);return;}
        pendingRetries.put(r.slot,r);
        updateRetryBanner();startRetryPoll();
        toast("已重新发给 "+it.name+"，结果会直接显示在本页");
    }

    void preview(String url){
        String low=url.toLowerCase(Locale.US);
        boolean img=low.matches(".*\\.(png|jpe?g|gif|webp|bmp)(\\?.*)?$");
        boolean web=low.matches(".*\\.(html?|svg)(\\?.*)?$")||!low.matches(".*\\.[a-z0-9]{2,5}(\\?.*)?$");
        AlertDialog.Builder b=new AlertDialog.Builder(this,dark?R.style.DialogDark:R.style.DialogLight)
            .setTitle("文件预览").setMessage(url);
        if(img){
            ImageView iv=new ImageView(this);iv.setAdjustViewBounds(true);
            iv.setMaxHeight(dp(420));b.setView(iv);
            new Thread(()->{try{
                java.net.HttpURLConnection c=(java.net.HttpURLConnection)new java.net.URL(url).openConnection();
                c.setConnectTimeout(8000);c.setReadTimeout(12000);
                InputStream is=c.getInputStream();Bitmap bmp=BitmapFactory.decodeStream(is);
                is.close();c.disconnect();
                if(bmp!=null)handler.post(()->{if(!isFinishing())iv.setImageBitmap(bmp);});
                else handler.post(()->{if(!isFinishing())toast("图片加载失败，可外部打开或下载");});
            }catch(Exception e){handler.post(()->{if(!isFinishing())toast("图片加载失败："+e.getMessage());});}}).start();
        }else if(web){
            WebView wv=new WebView(this);
            wv.getSettings().setJavaScriptEnabled(true);
            wv.setWebViewClient(new WebViewClient());
            wv.loadUrl(url);
            b.setView(wv);
        }
        b.setPositiveButton("外部打开",(d,w)->{
            try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}
            catch(Exception e){toast("打不开："+e.getMessage());}});
        b.setNeutralButton("下载",(d,w)->{
            try{DownloadManager dm=(DownloadManager)getSystemService(DOWNLOAD_SERVICE);
                DownloadManager.Request req=new DownloadManager.Request(Uri.parse(url));
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                String seg=Uri.parse(url).getLastPathSegment();
                req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,
                    seg==null||seg.isEmpty()?"download":seg);
                dm.enqueue(req);toast("已开始下载到「下载」文件夹");
            }catch(Exception e){toast("下载失败："+e.getMessage());}});
        b.setNegativeButton("关闭",null);
        b.show();
    }
}
