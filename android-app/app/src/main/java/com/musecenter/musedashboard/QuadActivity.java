package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.*;
import android.text.method.LinkMovementMethod;
import android.text.style.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.regex.*;

// 叠话 v2.4.7：
// - 本机 WebView 支持多档案：每格独立档案 WebView，逐格延迟加载、进程退出自动重建、内存低自动降 2 格。
// - 不支持多档案（真机实测）：绝不多账号共用登录假装隔离。各账号为原生面板，同时看额度/状态/回复摘录；
//   点「对话」进该账号独立进程隔离页直接对话；统一发送自动依次打开各隔离页注入、自动返回，不用手动逐个点。
// - 额度全自动汇总：格内/隔离页打开时静默读取写文件，本页合并汇总，不用手动选/点。
public class QuadActivity extends Activity {
    static final int VIOLET=UiTokens.PRIMARY, AMBER=UiTokens.AMBER;
    boolean dark; int TEXT,SUB,CARD,LINE,INPUT,ROOTBG;
    Handler handler=new Handler(Looper.getMainLooper());
    LinearLayout gridBox; TextView summaryView, noteView, statusView; EditText unifiedInput;
    Map<Integer,Button> segBtns=new HashMap<>();
    int cellCount=4, expanded=-1;
    List<Integer> cellSlots=new ArrayList<>();
    List<Cell> cells=new ArrayList<>();
    Map<Integer,String> quotaNote=new HashMap<>();
    // 本轮接口真实读取状态：slot -> reading/ok/failed，汇总只算 ok
    Map<Integer,String> quotaState=new HashMap<>();
    Map<Integer,String> quotaErr=new HashMap<>();
    long quotaRoundStart=0; boolean quotaTriggered=false;
    boolean foreground=false, quotaScheduled=false;
    long lastQuotaRoundAt=0; int tickSeconds=0;
    Map<Integer,Long> quotaFileMtime=new HashMap<>();
    String summaryCache="";String quotaFailDetail="";int quotaFailCnt=0;
    boolean multiProfile=false, summaryOpen=false, lowMemDowngraded=false;
    String pendingSend=""; Set<Integer> pendingSent=new HashSet<>();
    // 隔离页队列（不支持多档案时统一发送/读回复自动依次执行）
    List<Integer> queue=new ArrayList<>(); String queueMode="", queueText=""; boolean queueRunning=false;
    ValueCallback<Uri[]> fileCallback;
    Runnable tick;
    int tickCount=0;
    // 孤儿接管：换格/删格/减格后进行中请求不丢，detached 继续轮询收终态写历史
    Map<Integer,Cell> detached=new LinkedHashMap<>();
    Set<String> terminalRecorded=new HashSet<>();
    Set<String> expandedBubbles=new HashSet<>();
    Map<Integer,String> cellDrafts=new HashMap<>();
    boolean restoringDraft=false;
    String lastPendingRaw=null;

    static class Cell{
        int idx,slot,rebuilds=0; LinearLayout root; FrameLayout body;
        WebView web; TextView status,excerpt,quotaLine; ProgressBar progress,quotaBar;
        Button expandBtn; LinearLayout overlay; TextView overlayText; Button overlayBtn;
        boolean pageFinished=false, loadScheduled=false;
        LinearLayout msgBox; ScrollView msgScroll; EditText cellInput; Button retryBtn,foldBtn;
        String reqId="",lastPrompt="",streamText="",state="idle"; boolean expandedText=false; long lastRender=0;
        java.util.ArrayDeque<String> sendQueue=new java.util.ArrayDeque<>();
        // 实时同步增量渲染：流式气泡只建一次，原地更新，不重建整格不跳屏
        LinearLayout streamWrap,streamMediaBox,streamLinkBox;
        TextView streamHead,streamBody; MediaViews mediaViews;
        String streamMediaSig="",streamLinkSig="",lastStatusText="";
        long lastNativeMtime=0,lastHistoryMtime=0;
        // 轮询签名与看门狗：lastSeenNativeSig 判文件变化，lastNativeSig 只在成功处理本 reqId 后消费
        String lastNativeSig="",lastSeenNativeSig=null,lastHistorySig="";
        long reqStartedAt=0,lastProgressAt=0,lastNativeCheckAt=0;
        boolean orphanOnly=false,watchdogFired=false;
        int savedScrollY=0,savedSel=0; String savedDraft=""; boolean savedFocus=false;
        List<MediaViews> historyMediaViews=new ArrayList<>();
    }

    SharedPreferences prefs(){return getSharedPreferences("dashboard",MODE_PRIVATE);}
    int dlgTheme(){return dark?R.style.DialogDark:R.style.DialogLight;}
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
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),bg(bgc,999),bg(UiTokens.MASK,999)));
        b.setPadding(dp(12),0,dp(12),0);b.setMinWidth(0);b.setMinimumWidth(0);
        b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setStateListAnimator(null);b.setElevation(0);return b;}
    void toast(String t){Toast.makeText(this,t,Toast.LENGTH_LONG).show();}
    void setStatus(String t){if(statusView!=null)statusView.setText(t);}

    JSONArray accounts(){try{return new JSONArray(prefs().getString("accounts","[]"));}catch(Exception e){return new JSONArray();}}
    void saveAccounts(JSONArray a){prefs().edit().putString("accounts",a.toString()).apply();}
    JSONObject accountBySlot(int slot){JSONArray a=accounts();
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x!=null&&x.optInt("slot",0)==slot)return x;}return null;}
    int freeSlot(){java.util.Set<Integer> occupied=new java.util.HashSet<>();JSONArray a=accounts();
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
            int s=x.optInt("slot",0);if(s>=1&&s<=10)occupied.add(s);}
        // 优先从没用过的槽位，防复用旧槽位继承旧登录（串号修复）
        return SlotOwnership.chooseSlot(occupied,SlotLedger.everUsed(this));}
    void persistCells(){JSONArray a=new JSONArray();for(int s:cellSlots)a.put(s);
        prefs().edit().putString("quad_slots",a.toString()).putInt("quad_count",cellCount).apply();}
    void loadCells(){cellCount=prefs().getInt("quad_count",4);
        if(cellCount!=2&&cellCount!=4&&cellCount!=6)cellCount=4;
        cellSlots.clear();
        try{JSONArray a=new JSONArray(prefs().getString("quad_slots","[]"));
            for(int i=0;i<a.length();i++){int sv=a.optInt(i,0);cellSlots.add(sv>=1&&sv<=10&&!cellSlots.contains(sv)?sv:0);}}catch(Exception ignored){}
        if(cellSlots.isEmpty()){JSONArray a=accounts();
            for(int i=0;i<a.length()&&cellSlots.size()<cellCount;i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
                int s=x.optInt("slot",0);if(s>=1&&s<=10&&!cellSlots.contains(s))cellSlots.add(s);}}
        while(cellSlots.size()<cellCount)cellSlots.add(0);
        while(cellSlots.size()>cellCount)cellSlots.remove(cellSlots.size()-1);
    }
    // ---- 共享 pending 登记（与 RepliesActivity 同格式 pending_native_v1）----
    // 任一页在前台都能接管收终态；进程被杀/离开叠话后回来也能恢复进行中请求。
    JSONObject pendingAll(){
        try{return new JSONObject(prefs().getString("pending_native_v1","{}"));}
        catch(Exception e){return new JSONObject();}}
    JSONObject pendingOf(int slot){return pendingAll().optJSONObject(String.valueOf(slot));}
    void pendingPutCell(Cell cell){
        try{JSONObject all=pendingAll();JSONObject o=new JSONObject();
            o.put("reqId",cell.reqId);o.put("prompt",cell.lastPrompt);
            o.put("name",accName(cell.slot));o.put("started",cell.reqStartedAt);
            o.put("origin","quad");
            JSONArray q=new JSONArray();for(String t:cell.sendQueue)q.put(t);
            o.put("queue",q);all.put(String.valueOf(cell.slot),o);
            String raw=all.toString();lastPendingRaw=raw;
            prefs().edit().putString("pending_native_v1",raw).apply();
        }catch(Exception ignored){}}
    void pendingSyncQueue(Cell cell){
        JSONObject o=pendingOf(cell.slot);if(o==null)return;
        if(cell.reqId!=null&&cell.reqId.equals(o.optString("reqId"))){pendingPutCell(cell);return;}
        // 他页请求进行中：本格排队消息追加到其队列，收尾方接管派发，不覆盖他页队列
        try{JSONObject all=pendingAll();JSONObject cur=all.optJSONObject(String.valueOf(cell.slot));
            if(cur==null)return;
            JSONArray q=cur.optJSONArray("queue");if(q==null)q=new JSONArray();
            // 以本格队列尾部为准补齐，避免重复追加同一批
            List<String> existing=new ArrayList<>();
            for(int i=0;i<q.length();i++)existing.add(q.optString(i));
            for(String t:cell.sendQueue){
                if(existing.contains(t))existing.remove(t);else q.put(t);}
            cur.put("queue",q);all.put(String.valueOf(cell.slot),cur);
            String raw=all.toString();lastPendingRaw=raw;
            prefs().edit().putString("pending_native_v1",raw).apply();
        }catch(Exception ignored){}}
    void pendingClear(int slot,String reqId){
        try{JSONObject all=pendingAll();JSONObject o=all.optJSONObject(String.valueOf(slot));
            if(o!=null&&reqId!=null&&reqId.equals(o.optString("reqId"))){
                all.remove(String.valueOf(slot));
                String raw=all.toString();lastPendingRaw=raw;
                prefs().edit().putString("pending_native_v1",raw).apply();}
        }catch(Exception ignored){}}
    void pendingMarkWatchdog(Cell cell){
        try{JSONObject all=pendingAll();JSONObject o=all.optJSONObject(String.valueOf(cell.slot));
            if(o==null||!cell.reqId.equals(o.optString("reqId")))return;
            o.put("watchdog",true);all.put(String.valueOf(cell.slot),o);
            String raw=all.toString();lastPendingRaw=raw;
            prefs().edit().putString("pending_native_v1",raw).apply();
        }catch(Exception ignored){}}
    String nativeSig(int slot){
        File f=new File(getFilesDir(),"quad_native_slot"+slot+".json");
        return f.exists()?f.lastModified()+":"+f.length():"";}
    boolean cellActive(Cell c){
        return c.reqId!=null&&!c.reqId.isEmpty()
            &&("connecting".equals(c.state)||"thinking".equals(c.state)
            ||"streaming".equals(c.state));}
    // ---- 草稿持久化：格内/统一输入重建、横竖屏、进程被杀都不丢 ----
    void loadDrafts(){
        cellDrafts.clear();
        try{JSONObject o=new JSONObject(prefs().getString("quad_drafts","{}"));
            Iterator<String> it=o.keys();
            while(it.hasNext()){String k=it.next();
                try{cellDrafts.put(Integer.parseInt(k),o.optString(k));}catch(Exception ignored){}}
        }catch(Exception ignored){}}
    void saveDraft(int slot,String text){
        if(slot<=0)return;
        if(text==null||text.isEmpty())cellDrafts.remove(slot);else cellDrafts.put(slot,text);
        try{JSONObject o=new JSONObject();
            for(Map.Entry<Integer,String> e:cellDrafts.entrySet())o.put(String.valueOf(e.getKey()),e.getValue());
            prefs().edit().putString("quad_drafts",o.toString()).apply();
        }catch(Exception ignored){}}
    long availMb(){try{ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo();am.getMemoryInfo(mi);
        return mi.availMem/1024/1024;}catch(Exception e){return 9999;}}
    boolean lowMemory(){try{ActivityManager am=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi=new ActivityManager.MemoryInfo();am.getMemoryInfo(mi);
        return mi.lowMemory||mi.availMem/1024/1024<600;}catch(Exception e){return false;}}

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        dark=prefs().getBoolean("dark",false);palette();loadCells();loadDrafts();
        String qs=getIntent().getStringExtra("quad_slots");
        pendingSend=getIntent().getStringExtra("quad_send");if(pendingSend==null)pendingSend="";
        if(qs!=null&&!qs.isEmpty()){cellSlots.clear();
            for(String part:qs.split(",")){try{int s=Integer.parseInt(part.trim());
                if(s>=1&&s<=10&&!cellSlots.contains(s))cellSlots.add(s);}catch(Exception ignored){}}
            cellCount=cellSlots.size()<=2?2:(cellSlots.size()<=4?4:6);
            while(cellSlots.size()<cellCount)cellSlots.add(0);
            while(cellSlots.size()>cellCount)cellSlots.remove(cellSlots.size()-1);
            persistCells();}
        try{multiProfile=androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.MULTI_PROFILE);}
        catch(Exception ignored){multiProfile=false;}
        // 内存低且格内 WebView 模式：自动降 2 格并明示（原生面板模式一次只开一个隔离页，不降格）
        if(multiProfile&&cellCount>2&&lowMemory()){
            cellCount=2;while(cellSlots.size()>2)cellSlots.remove(cellSlots.size()-1);
            persistCells();lowMemDowngraded=true;}
        buildRoot();
        buildGrid();
        adoptPending(); // 恢复离开/进程被杀前进行中的请求，不成孤儿
        // v2.9.0 沿用 v2.8.9：叠话只对话，不读额度、不自动弹任何页面；额度去首页成员卡/额度管理手动读。
        if(!pendingSend.isEmpty()&&b==null){
            handler.postDelayed(()->{String t=pendingSend;pendingSend="";sendNativeAll(t);},600);
        }
        startNativePoll();
    }
    void buildRoot(){
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ROOTBG);
        // 顶栏：固定 56dp，小按钮一行等高
        LinearLayout bar=new LinearLayout(this);bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);bar.setPadding(dp(6),dp(4),dp(6),dp(4));
        bar.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
            UiTokens.headerGradient(dark)));
        Button back=btn("‹",UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);back.setTextSize(UiTokens.textSize(20));back.setContentDescription("返回");
        back.setOnClickListener(v->finish());
        bar.addView(back,new LinearLayout.LayoutParams(dp(36),dp(38)));
        LinearLayout tt=new LinearLayout(this);tt.setOrientation(LinearLayout.VERTICAL);tt.setPadding(dp(8),0,dp(4),0);
        TextView title=tv("叠话",16,UiTokens.ON_PRIMARY,true);title.setSingleLine(true);tt.addView(title);
        TextView sub=tv("多账号同步",10,UiTokens.ON_HEADER_SUB,false);
        sub.setSingleLine(true);tt.addView(sub);
        bar.addView(tt,new LinearLayout.LayoutParams(0,-2,1));
        segBtns.clear();
        for(int n:new int[]{2,4,6}){Button cb=btn(n+"个",cellCount==n?AMBER:UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);
            cb.setOnClickListener(v->setCellCount(n));segBtns.put(n,cb);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(36),dp(38));lp.leftMargin=dp(3);bar.addView(cb,lp);}
        Button add=btn("＋账号",UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);add.setOnClickListener(v->addAccountDialog(-1));
        LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(dp(52),dp(38));alp.leftMargin=dp(3);bar.addView(add,alp);
        root.addView(bar,new LinearLayout.LayoutParams(-1,dp(48)));
        summaryView=null; // 叠话取消额度汇总
        // 状态/说明一行
        statusView=tv("并行发送 · 回复/文件实时同步 · 失败明示",
            11,SUB,false);
        statusView.setSingleLine(true);statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusView.setGravity(Gravity.CENTER_VERTICAL);statusView.setPadding(dp(12),0,dp(12),0);
        statusView.setBackground(bg(CARD,0));
        statusView.setOnClickListener(v->new AlertDialog.Builder(this,dlgTheme())
            .setTitle("叠话说明").setMessage(statusView.getText()
                +"\n\n可用内存约 "+availMb()+"MB。额度不在叠话读取，去首页成员卡或额度管理手动更新。")
            .setPositiveButton("知道了",null).show());
        statusView.setVisibility(View.GONE);root.addView(statusView,new LinearLayout.LayoutParams(-1,dp(1)));
        // 网格占满剩余高度
        gridBox=new LinearLayout(this);gridBox.setOrientation(LinearLayout.VERTICAL);
        gridBox.setPadding(dp(3),dp(3),dp(3),dp(3));
        root.addView(gridBox,new LinearLayout.LayoutParams(-1,0,1));
        // 底部统一输入固定（adjustResize，键盘弹出不遮挡）
        LinearLayout bottom=new LinearLayout(this);bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);bottom.setPadding(dp(8),dp(6),dp(8),dp(8));
        bottom.setBackground(bg(CARD,0,LINE));
        unifiedInput=new EditText(this);unifiedInput.setHint("");
        unifiedInput.setTextColor(TEXT);unifiedInput.setHintTextColor(SUB);unifiedInput.setTextSize(UiTokens.textSize(14));
        unifiedInput.setBackground(bg(INPUT,16,LINE));unifiedInput.setPadding(dp(12),dp(8),dp(12),dp(8));
        unifiedInput.setSingleLine(false);unifiedInput.setMaxLines(3);
        unifiedInput.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEND);
        String savedUnified=prefs().getString("quad_unified_draft","");
        if(!savedUnified.isEmpty())unifiedInput.setText(savedUnified);
        unifiedInput.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){
                if(!restoringDraft)
                    prefs().edit().putString("quad_unified_draft",s.toString()).apply();}
            public void afterTextChanged(Editable s){}});
        unifiedInput.setOnEditorActionListener((v,act,ev)->{sendAll();return true;});
        bottom.addView(unifiedInput,new LinearLayout.LayoutParams(0,dp(44),1));
        Button sendAll=btn("发送",VIOLET,UiTokens.ON_PRIMARY);sendAll.setOnClickListener(v->sendAll());
        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(dp(64),dp(44));slp.leftMargin=dp(8);
        bottom.addView(sendAll,slp);
        root.addView(bottom,new LinearLayout.LayoutParams(-1,-2));
        setContentView(root);
    }
    void refreshSeg(){for(Map.Entry<Integer,Button> e:segBtns.entrySet()){
        int n=e.getKey();Button b=e.getValue();
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(UiTokens.SCRIM),
            bg(cellCount==n?AMBER:UiTokens.HEADER_BUTTON_BG,12),bg(UiTokens.MASK,12)));}}
    void setCellCount(int n){
        if(multiProfile&&n>2&&lowMemory()){
            toast("可用内存约 "+availMb()+"MB，网页模式先用 2 个防进程退出；关掉其他应用后再切 4 个");return;}
        cellCount=n;expanded=-1;
        while(cellSlots.size()<n)cellSlots.add(0);
        while(cellSlots.size()>n)cellSlots.remove(cellSlots.size()-1);
        persistCells();refreshSeg();buildGrid();
        for(Cell c:detached.values())if(cellActive(c)||!c.sendQueue.isEmpty()){
            toast(accName(c.slot)+" 进行中回复已转后台接管，结果写入回复汇总");break;}}
    int cols(){boolean land=getResources().getConfiguration().orientation==Configuration.ORIENTATION_LANDSCAPE;
        if(cellCount==2)return 2;
        if(cellCount==6)return land?3:2;
        return land?4:2;}
    void snapshotCell(Cell c){
        if(c.cellInput!=null){c.savedDraft=c.cellInput.getText().toString();
            c.savedFocus=c.cellInput.hasFocus();
            c.savedSel=c.cellInput.getSelectionStart();
            if(c.slot>0&&!c.orphanOnly)saveDraft(c.slot,c.savedDraft);}
        if(c.msgScroll!=null)c.savedScrollY=c.msgScroll.getScrollY();
        if(c.mediaViews!=null){c.mediaViews.release();c.mediaViews=null;}
        for(MediaViews mv:c.historyMediaViews)mv.release();
        c.historyMediaViews.clear();
    }
    void buildGrid(){
        Map<Integer,Cell> oldBySlot=new LinkedHashMap<>();
        for(Cell c:detached.values())if(c.slot>0)oldBySlot.put(c.slot,c);
        for(Cell c:cells)if(c.slot>0)oldBySlot.put(c.slot,c);
        for(Cell c:oldBySlot.values())snapshotCell(c);
        boolean unifiedFocus=unifiedInput!=null&&unifiedInput.hasFocus();
        destroyWebs();
        gridBox.removeAllViews();cells.clear();
        int cols=cols(), rows=(cellCount+cols-1)/cols;
        for(int r=0;r<rows;r++){LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
            for(int c=0;c<cols;c++){int idx=r*cols+c;if(idx>=cellCount)break;
                Cell cell=buildCell(idx);cells.add(cell);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,1);
                lp.setMargins(dp(3),dp(3),dp(3),dp(3));row.addView(cell.root,lp);}
            boolean rowFilled=false;
            for(int c=0;c<cols;c++){int idx=r*cols+c;if(idx<cellCount&&cellSlots.get(idx)>0)rowFilled=true;}
            gridBox.addView(row,new LinearLayout.LayoutParams(-1,0,rowFilled?1.7f:0.42f));}
        // 按槽位恢复进行中状态/草稿/滚动/焦点：换格数、横竖屏、改名都不丢
        for(Cell cell:cells){
            if(cell.slot<=0)continue;
            Cell old=oldBySlot.get(cell.slot);
            if(old!=null&&old!=cell&&!old.orphanOnly&&cell.msgBox!=null){
                oldBySlot.remove(cell.slot);
                transferCell(old,cell);
            }
        }
        // 没回到网格的旧格转 detached 接管：进行中继续轮询收终态，排队继续派发
        detached.clear();
        for(Cell old:oldBySlot.values()){detached.put(old.slot,old);
            // 释放旧格视图/媒体，状态与队列保留接管；回网格时按历史重建
            if(old.msgBox!=null)old.msgBox.removeAllViews();
            clearStreamRefs(old);}
        applyExpand();
        if(unifiedFocus&&unifiedInput!=null)unifiedInput.post(()->unifiedInput.requestFocus());
    }
    void transferCell(Cell old,Cell cell){
        cell.reqId=old.reqId;cell.lastPrompt=old.lastPrompt;
        cell.state=old.state;cell.streamText=old.streamText;
        cell.sendQueue=old.sendQueue;cell.expandedText=old.expandedText;
        cell.reqStartedAt=old.reqStartedAt;cell.lastProgressAt=old.lastProgressAt;
        cell.lastNativeSig=old.lastNativeSig;cell.lastSeenNativeSig=old.lastSeenNativeSig;
        cell.lastNativeCheckAt=old.lastNativeCheckAt;cell.watchdogFired=old.watchdogFired;
        cell.savedScrollY=old.savedScrollY;cell.savedDraft=old.savedDraft;
        cell.savedFocus=old.savedFocus;cell.savedSel=old.savedSel;
        if(cell.cellInput!=null&&old.savedDraft!=null&&!old.savedDraft.isEmpty()){
            restoringDraft=true;cell.cellInput.setText(old.savedDraft);restoringDraft=false;
            int sel=Math.max(0,Math.min(old.savedSel,old.savedDraft.length()));
            cell.cellInput.setSelection(sel);}
        restoreCellStatus(cell);
        if(cellActive(cell)&&!cell.streamText.isEmpty()){
            String st=cell.streamText;cell.streamText="";
            updateStream(cell,st,null,"回复中…",false);}
        scrollBottom(cell); // 换格/重建后也停在最新一条，不恢复旧滚动位置
        if(old.savedFocus&&cell.cellInput!=null)
            cell.cellInput.post(()->cell.cellInput.requestFocus());
    }
    void restoreCellStatus(Cell cell){
        if(cell.status==null)return;
        String label=null;boolean failed=false;
        if("connecting".equals(cell.state))label="◐ 发送中…";
        else if("thinking".equals(cell.state))label="◐ 思考中…";
        else if("streaming".equals(cell.state))label="◐ 回复中…";
        else if("done".equals(cell.state))label="● 完成";
        else if("failed".equals(cell.state)){label=cell.watchdogFired
            ?"✕ 等待超时已明示，迟到回复仍会保存":"✕ 失败，可点重试";failed=true;}
        if(label!=null)setCellStatus(cell,label,failed);
        if(cell.retryBtn!=null)
            cell.retryBtn.setVisibility("failed".equals(cell.state)?View.VISIBLE:View.GONE);
    }
    // 接管共享 pending：他页派发/上次离开未收尾的请求恢复到格子或 detached
    void adoptPending(){
        String raw=prefs().getString("pending_native_v1","{}");
        if(raw.equals(lastPendingRaw))return;
        lastPendingRaw=raw;
        JSONObject all;try{all=new JSONObject(raw);}catch(Exception e){return;}
        for(int slot=1;slot<=10;slot++){
            JSONObject o=all.optJSONObject(String.valueOf(slot));if(o==null)continue;
            String reqId=o.optString("reqId");if(reqId.isEmpty())continue;
            Cell target=detached.get(slot);
            if(target==null||!target.orphanOnly){
                target=null;
                for(Cell c:cells)if(c.slot==slot&&c.msgBox!=null)target=c;
                if(target==null)target=detached.get(slot);}
            if(target!=null&&reqId.equals(target.reqId))continue;
            if(target!=null&&cellActive(target)){
                lastPendingRaw=null;continue;} // 本格正忙，下轮再接管不丢
            if(target==null){target=new Cell();target.slot=slot;target.idx=-1;
                detached.put(slot,target);}
            target.reqId=reqId;target.lastPrompt=o.optString("prompt");
            target.reqStartedAt=o.optLong("started",System.currentTimeMillis());
            File nf=new File(getFilesDir(),"quad_native_slot"+slot+".json");
            target.lastProgressAt=Math.max(target.reqStartedAt,
                nf.exists()?nf.lastModified():0);
            target.lastSeenNativeSig=nativeSig(slot);
            target.lastNativeSig="";target.lastNativeCheckAt=0;
            target.watchdogFired=o.optBoolean("watchdog",false);
            target.state=target.watchdogFired?"failed":"thinking";
            // 队列：pending 里的排队消息接管；本格队列头若就是当前条则去重
            JSONArray q=o.optJSONArray("queue");
            if(target.sendQueue.isEmpty()&&q!=null)
                for(int i=0;i<q.length();i++)target.sendQueue.add(q.optString(i));
            if("replies".equals(o.optString("origin"))
                    &&!target.sendQueue.isEmpty()
                    &&target.sendQueue.peek().equals(target.lastPrompt))
                target.sendQueue.poll(); // 他页已派发队首，本格队列去重
            if(cells.contains(target))restoreCellStatus(target);
        }
    }
    Cell buildCell(int idx){
        Cell cell=new Cell();cell.idx=idx;cell.slot=cellSlots.get(idx);
        JSONObject acc=cell.slot>0?accountBySlot(cell.slot):null;
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(bg(CARD,14,LINE));root.setPadding(dp(5),dp(4),dp(5),dp(5));
        cell.root=root;
        // 格头 38dp 等高小按钮
        LinearLayout head=new LinearLayout(this);head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        String name=acc!=null?acc.optString("name"):(cell.slot>0?"槽位"+cell.slot:"空位");
        TextView av=tv(name.isEmpty()?"?":name.substring(0,1),12,UiTokens.ON_PRIMARY,true);
        av.setGravity(Gravity.CENTER);av.setBackground(bg(VIOLET,15));
        head.addView(av,new LinearLayout.LayoutParams(dp(24),dp(24)));
        LinearLayout mid=new LinearLayout(this);mid.setOrientation(LinearLayout.VERTICAL);mid.setPadding(dp(6),0,dp(2),0);
        TextView nm=tv(name,12.5f,TEXT,true);nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);mid.addView(nm);
        cell.quotaLine=null; // 格头不显示额度
        head.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
        Button more=btn("⋯",INPUT,TEXT);more.setTextSize(UiTokens.textSize(16));more.setContentDescription("换账号改账号删格子");
        more.setOnClickListener(v->new AlertDialog.Builder(this,dlgTheme())
            .setTitle(name).setItems(new String[]{"换账号","改账号","删除格子"},(d,w)->{
                if(w==0)switchDialog(idx);else if(w==1)editDialog(idx);else deleteCellDialog(idx);}).show());
        LinearLayout.LayoutParams mlp=new LinearLayout.LayoutParams(dp(30),dp(30));mlp.leftMargin=dp(2);
        head.addView(more,mlp);
        Button exp=btn("⛶",INPUT,TEXT);exp.setTextSize(UiTokens.textSize(11.5f));cell.expandBtn=exp;
        exp.setOnClickListener(v->toggleExpand(idx));
        LinearLayout.LayoutParams elp=new LinearLayout.LayoutParams(dp(30),dp(30));elp.leftMargin=dp(2);
        head.addView(exp,elp);
        root.addView(head,new LinearLayout.LayoutParams(-1,dp(30)));
        cell.body=new FrameLayout(this);
        root.addView(cell.body,new LinearLayout.LayoutParams(-1,0,1));
        if(cell.slot==0||acc==null)buildEmpty(cell);
        else buildNativeCell(cell,acc);
        return cell;
    }
    void buildEmpty(Cell cell){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);box.setPadding(dp(4),dp(3),dp(4),dp(3));
        Button pick=btn("选账号",VIOLET,UiTokens.ON_PRIMARY);pick.setTextSize(UiTokens.textSize(12));
        pick.setOnClickListener(v->switchDialog(cell.idx));
        box.addView(pick,new LinearLayout.LayoutParams(0,dp(32),1));
        Button add=btn("＋新增",INPUT,TEXT);add.setTextSize(UiTokens.textSize(12));
        add.setOnClickListener(v->addAccountDialog(cell.idx));
        LinearLayout.LayoutParams p2=new LinearLayout.LayoutParams(0,dp(32),1);p2.leftMargin=dp(5);box.addView(add,p2);
        cell.body.addView(box,new FrameLayout.LayoutParams(-1,-1));
    }
    // ---- 原生协议面板：多账号同时在线、并行发送、流式回复 ----
    void buildNativeCell(Cell cell,JSONObject acc){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(4),dp(4),dp(4),dp(2));
        cell.quotaBar=null; // 叠话不显示额度条
        cell.status=tv("● 待命",10,SUB,false);cell.status.setSingleLine(true);
        cell.status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sp=new LinearLayout.LayoutParams(-1,-2);sp.topMargin=dp(3);box.addView(cell.status,sp);
        cell.msgScroll=new ScrollView(this);cell.msgScroll.setFillViewport(true);
        cell.msgScroll.setPadding(0,dp(2),0,dp(4));cell.msgScroll.setClipToPadding(false);
        cell.msgScroll.setVerticalScrollBarEnabled(true);cell.msgScroll.setScrollbarFadingEnabled(false);
        cell.msgBox=new LinearLayout(this);cell.msgBox.setOrientation(LinearLayout.VERTICAL);
        cell.msgScroll.addView(cell.msgBox,new ScrollView.LayoutParams(-1,-2));
        LinearLayout.LayoutParams svp=new LinearLayout.LayoutParams(-1,0,1);svp.topMargin=dp(4);
        box.addView(cell.msgScroll,svp);
        renderHistory(cell);
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        cell.cellInput=new EditText(this);cell.cellInput.setHint("");
        cell.cellInput.setTextColor(TEXT);cell.cellInput.setHintTextColor(SUB);cell.cellInput.setTextSize(UiTokens.textSize(12.5f));
        cell.cellInput.setBackground(bg(INPUT,12,LINE));cell.cellInput.setPadding(dp(9),dp(4),dp(9),dp(4));
        cell.cellInput.setSingleLine(false);cell.cellInput.setMaxLines(2);
        String draft=cellDrafts.get(cell.slot);
        if(draft!=null&&!draft.isEmpty()){
            restoringDraft=true;cell.cellInput.setText(draft);restoringDraft=false;
            cell.cellInput.setSelection(draft.length());}
        cell.cellInput.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){
                if(!restoringDraft)saveDraft(cell.slot,s.toString());}
            public void afterTextChanged(Editable s){}});
        row.addView(cell.cellInput,new LinearLayout.LayoutParams(0,dp(38),1));
        Button send=btn("发送",VIOLET,UiTokens.ON_PRIMARY);
        send.setOnClickListener(v->{String t=cell.cellInput.getText().toString().trim();
            if(t.isEmpty()){toast("先输入内容");return;}
            // 发送被拒（队列满/账号不存在）保留草稿；接受后才清空
            if(sendNative(cell,t))cell.cellInput.setText("");});
        LinearLayout.LayoutParams slp2=new LinearLayout.LayoutParams(dp(52),dp(38));slp2.leftMargin=dp(5);row.addView(send,slp2);
        LinearLayout.LayoutParams rowp=new LinearLayout.LayoutParams(-1,dp(38));rowp.topMargin=dp(4);
        box.addView(row,rowp);
        LinearLayout row2=new LinearLayout(this);row2.setOrientation(LinearLayout.HORIZONTAL);
        Button talk=btn("隔离页",INPUT,TEXT);
        talk.setOnClickListener(v->openSlot(cell.slot,"dialogue",""));
        row2.addView(talk,new LinearLayout.LayoutParams(0,dp(32),1));
        Button copy=btn("复制回复",INPUT,TEXT);
        copy.setOnClickListener(v->{String t=lastReply(cell.slot);
            if(t.isEmpty()){toast("暂无回复可复制");return;}
            android.content.ClipboardManager cb=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            cb.setPrimaryClip(ClipData.newPlainText("reply",t));toast("回复已复制");});
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(0,dp(32),1);cp.leftMargin=dp(5);row2.addView(copy,cp);
        cell.retryBtn=btn("重试",AMBER,UiTokens.PRIMARY_DARK);cell.retryBtn.setVisibility(View.GONE);
        cell.retryBtn.setOnClickListener(v->{
            if(cell.lastPrompt.isEmpty()||cellActive(cell))return;
            cell.retryBtn.setVisibility(View.GONE);
            if(!sendNative(cell,cell.lastPrompt,true))
                cell.retryBtn.setVisibility(View.VISIBLE);});
        LinearLayout.LayoutParams rp2=new LinearLayout.LayoutParams(0,dp(32),1);rp2.leftMargin=dp(5);row2.addView(cell.retryBtn,rp2);
        LinearLayout.LayoutParams row2p=new LinearLayout.LayoutParams(-1,dp(32));row2p.topMargin=dp(4);
        box.addView(row2,row2p);
        cell.body.addView(box,new FrameLayout.LayoutParams(-1,-1));
    }
    // 历史记录（本地保留，每格最近 50 条）
    JSONArray history(int slot){
        String t=readFile("quad_history_slot"+slot+".json");
        if(t==null)return new JSONArray();
        try{return new JSONArray(t);}catch(Exception e){
            try{java.io.File f=new java.io.File(getFilesDir(),"quad_history_slot"+slot+".json");
                java.io.File bak=new java.io.File(getFilesDir(),"quad_history_slot"+slot+".bad."+System.currentTimeMillis()+".json");
                f.renameTo(bak);}catch(Exception ignored){}
            return new JSONArray();}}
    void saveHistory(int slot,JSONArray a){
        try{while(a.length()>50)a.remove(0);
            java.io.File tmp=new java.io.File(getFilesDir(),"quad_history_slot"+slot+".tmp."+System.nanoTime());
            FileOutputStream os=new FileOutputStream(tmp);
            os.write(a.toString().getBytes("UTF-8"));os.close();
            java.io.File dst=new File(getFilesDir(),"quad_history_slot"+slot+".json");
            if(!tmp.renameTo(dst)){dst.delete();tmp.renameTo(dst);}}catch(Exception ignored){}}
    void addHistory(int slot,String role,String text){addHistory(slot,role,text,"","","");}
    // 回复关系：from=谁发的，to=回复对象（我/某成员/@谁），quote=原消息引用
    void addHistory(int slot,String role,String text,String from,String to,String quote){
        addHistory(slot,role,text,from,to,quote,null);}
    void addHistory(int slot,String role,String text,String from,String to,String quote,JSONArray media){
        JSONArray a=history(slot);JSONObject o=new JSONObject();
        try{o.put("role",role);o.put("text",text);o.put("ts",System.currentTimeMillis());
            if(media!=null&&media.length()>0)o.put("media",media);
            if(from!=null&&!from.isEmpty())o.put("from",from);
            if(to!=null&&!to.isEmpty())o.put("to",to);
            if(quote!=null&&!quote.isEmpty()){o.put("quote",quote.length()>120?quote.substring(0,120):quote);o.put("prompt",quote);}
        }catch(Exception ignored){}
        a.put(o);saveHistory(slot,a);}
    String accName(int slot){JSONObject a=accountBySlot(slot);
        return a!=null?a.optString("name","槽位"+slot):"槽位"+slot;}
    String lastReply(int slot){
        JSONArray a=history(slot);
        for(int i=a.length()-1;i>=0;i--){JSONObject o=a.optJSONObject(i);
            if(o!=null&&"assistant".equals(o.optString("role")))return o.optString("text");}
        return "";}
    void renderHistory(Cell cell){
        if(cell.msgBox==null)return;
        String sig=historySig(cell.slot);
        // 历史没变不重建：不跳屏、媒体不重启、展开状态不丢
        if(sig.equals(cell.lastHistorySig)&&cell.msgBox.getChildCount()>0)return;
        cell.lastHistorySig=sig;
        boolean inputFocus=cell.cellInput!=null&&cell.cellInput.hasFocus();
        final int sel=inputFocus?cell.cellInput.getSelectionStart():0;
        clearStreamRefs(cell);
        if(cell.mediaViews!=null){cell.mediaViews.release();cell.mediaViews=null;}
        for(MediaViews mv:cell.historyMediaViews)mv.release();
        cell.historyMediaViews.clear();
        cell.lastHistoryMtime=fileMtime("quad_history_slot"+cell.slot+".json");
        cell.msgBox.removeAllViews();
        JSONArray a=history(cell.slot);
        if(a.length()==0){
            TextView t=tv("暂无对话。\n底部统一输入，多账号并行发送，或在格内单独发送。",12,SUB,false);
            cell.msgBox.addView(t);scrollBottom(cell);return;}
        int from=Math.max(0,a.length()-8);
        String prevKey="";
        for(int i=from;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o==null)continue;
            String txt=o.optString("text").trim();
            JSONArray md=o.optJSONArray("media");
            if(txt.isEmpty()&&(md==null||md.length()==0))continue;
            String key=o.optString("role")+"|"+txt;
            if(key.equals(prevKey))continue;prevKey=key;
            addBubble(cell,o.optString("role"),txt,false,md,o.optLong("ts",0));}
        scrollBottom(cell); // 最新在最下面：历史重渲染无条件滚到底
        if(inputFocus&&cell.cellInput!=null)cell.cellInput.post(()->{
            cell.cellInput.requestFocus();
            int len=cell.cellInput.getText().length();
            cell.cellInput.setSelection(Math.max(0,Math.min(sel,len)));});
    }
    void scrollBottom(Cell cell){
        if(cell.msgScroll==null)return;
        cell.msgScroll.post(()->cell.msgScroll.fullScroll(View.FOCUS_DOWN));
        // 二次延时滚：兜住生成图片/文件卡异步撑高后仍停在最新一条
        cell.msgScroll.postDelayed(()->cell.msgScroll.fullScroll(View.FOCUS_DOWN),160);}
    LinearLayout addBubble(Cell cell,String role,String text,boolean streaming){
        return addBubble(cell,role,text,streaming,null);}
    LinearLayout addBubble(Cell cell,String role,String text,boolean streaming,JSONArray media){
        return addBubble(cell,role,text,streaming,media,0);}
    LinearLayout addBubble(Cell cell,String role,String text,boolean streaming,JSONArray media,long ts){
        boolean user="user".equals(role);
        LinearLayout wrap=new LinearLayout(this);wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(7),dp(5),dp(7),dp(5));
        wrap.setBackground(bg(user?INPUT:CARD,10,LINE));
        TextView head=tv(user?"我":"failed".equals(role)?"失败":"回复"+(streaming?" ▌":""),10.5f,SUB,true);
        wrap.addView(head);
        final String bubbleKey=cell.slot+":"+ts+":"+text.hashCode();
        boolean expandedBubble=expandedBubbles.contains(bubbleKey);
        boolean longText=!streaming&&text.length()>280;
        String show=longText&&!expandedBubble?text.substring(0,280)+"…":text;
        final TextView bodyView=markdownView(show);
        wrap.addView(bodyView);
        if(media!=null&&media.length()>0){
            MediaViews mv=new MediaViews(this,dark,TEXT,SUB,INPUT,LINE);
            cell.historyMediaViews.add(mv);mv.addAll(wrap,media,true);}
        addMediaViews(wrap,text);
        if(longText){
            // 原地展开/折叠这一条，不整格重建不跳屏，状态按条目保留
            final Button fold=btn(expandedBubble?"折叠":"展开全文（"+text.length()+"字）",INPUT,TEXT);
            fold.setOnClickListener(v->{
                if(expandedBubbles.contains(bubbleKey)){expandedBubbles.remove(bubbleKey);
                    bodyView.setText(markdownSpannable(text.substring(0,280)+"…"));
                    fold.setText("展开全文（"+text.length()+"字）");}
                else{expandedBubbles.add(bubbleKey);
                    bodyView.setText(markdownSpannable(text));fold.setText("折叠");}});
            LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-1,dp(38));fp.topMargin=dp(6);
            wrap.addView(fold,fp);
        }
        LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(-1,-2);
        wp.topMargin=dp(4);if(user)wp.leftMargin=dp(14);else wp.rightMargin=dp(4);
        cell.msgBox.addView(wrap,wp);
        return wrap;
    }
    // ---- 实时同步：流式气泡原地增量更新 ----
    boolean nearBottom(Cell cell){
        if(cell.msgScroll==null||cell.msgBox==null)return true;
        int content=cell.msgBox.getHeight(),view=cell.msgScroll.getHeight();
        if(content<=view)return true;
        return content-(cell.msgScroll.getScrollY()+view)<dp(96);}
    String mediaSig(JSONArray media){
        if(media==null||media.length()==0)return "";
        StringBuilder sb=new StringBuilder();
        for(int i=0;i<media.length();i++){JSONObject m=media.optJSONObject(i);
            if(m==null)continue;
            sb.append(m.optString("file")).append('|').append(m.optString("url"))
              .append('|').append(m.optString("kind")).append('|')
              .append(m.optString("name")).append('|').append(m.optString("error"))
              .append(';');}
        return sb.toString();}
    String linkSig(String text){
        if(text==null)return "";
        Matcher m=Pattern.compile("https?://[^\\s)\\]]+").matcher(text);
        StringBuilder sb=new StringBuilder();
        while(m.find())sb.append(m.group()).append(';');
        return sb.toString();}
    void ensureStreamBubble(Cell cell){
        if(cell.streamWrap!=null&&cell.streamWrap.getParent()==cell.msgBox)return;
        // 去掉空对话占位
        if(cell.msgBox.getChildCount()==1&&cell.msgBox.getChildAt(0) instanceof TextView
                &&((TextView)cell.msgBox.getChildAt(0)).getText().toString().startsWith("暂无对话"))
            cell.msgBox.removeAllViews();
        LinearLayout wrap=new LinearLayout(this);wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(8),dp(6),dp(8),dp(6));
        wrap.setBackground(bg(CARD,12,LINE));
        cell.streamHead=tv("回复 ▌",10.5f,SUB,true);wrap.addView(cell.streamHead);
        cell.streamBody=new TextView(this);cell.streamBody.setTextSize(UiTokens.textSize(12));
        cell.streamBody.setTextColor(TEXT);cell.streamBody.setLineSpacing(dp(1),1.08f);
        cell.streamBody.setSingleLine(false);cell.streamBody.setEllipsize(null);
        cell.streamBody.setTextIsSelectable(true);
        cell.streamBody.setMovementMethod(LinkMovementMethod.getInstance());
        wrap.addView(cell.streamBody);
        cell.streamMediaBox=new LinearLayout(this);
        cell.streamMediaBox.setOrientation(LinearLayout.VERTICAL);wrap.addView(cell.streamMediaBox);
        cell.streamLinkBox=new LinearLayout(this);
        cell.streamLinkBox.setOrientation(LinearLayout.VERTICAL);wrap.addView(cell.streamLinkBox);
        cell.streamMediaSig="\u0000";cell.streamLinkSig="\u0000";
        LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(-1,-2);
        wp.topMargin=dp(6);wp.rightMargin=dp(6);
        cell.msgBox.addView(wrap,wp);
        cell.streamWrap=wrap;
    }
    // text/media 任一变化只更新对应部分；生成文件一到立刻出现；每次更新无条件滚到底
    void updateStream(Cell cell,String text,JSONArray media,String note,boolean finished){
        if(cell.msgBox==null)return;
        ensureStreamBubble(cell);
        String head=finished?"回复":(note!=null&&(note.contains("生成")||note.contains("等待文件"))
            ?"回复 · 生成中 ▌":"回复 ▌");
        if(!head.contentEquals(cell.streamHead.getText()))cell.streamHead.setText(head);
        String show=text==null?"":text;
        if(!show.equals(cell.streamText)||finished){
            cell.streamText=show;
            cell.streamBody.setText(markdownSpannable(show));
            cell.streamBody.setVisibility(show.isEmpty()?View.GONE:View.VISIBLE);
        }
        boolean generating=!finished&&(media==null||media.length()==0)
            &&note!=null&&(note.contains("生成")||note.contains("等待文件")
            ||note.contains("下载生成"));
        String msig=mediaSig(media)+(generating?"|generating":"");
        // 定稿时 media 为 null 表示本次没带媒体，不清掉已同步显示的生成文件
        if(finished&&media==null)msig=cell.streamMediaSig;
        if(!msig.equals(cell.streamMediaSig)){
            cell.streamMediaSig=msig;
            cell.streamMediaBox.removeAllViews();
            if(media!=null&&media.length()>0){
                if(cell.mediaViews==null)
                    cell.mediaViews=new MediaViews(this,dark,TEXT,SUB,INPUT,LINE);
                cell.mediaViews.addAll(cell.streamMediaBox,media,true);
            }else if(generating){
                TextView g=tv("⏳ 生成中…文件好了直接显示在这里",12,SUB,false);
                g.setPadding(0,dp(6),0,dp(2));cell.streamMediaBox.addView(g);
            }
        }
        String lsig=linkSig(show);
        if(!lsig.equals(cell.streamLinkSig)){
            cell.streamLinkSig=lsig;
            cell.streamLinkBox.removeAllViews();
            addMediaViews(cell.streamLinkBox,show);
        }
        scrollBottom(cell); // 流式更新无条件滚到底，最新回复永远在最下面
    }
    void clearStreamRefs(Cell cell){
        cell.streamWrap=null;cell.streamHead=null;cell.streamBody=null;
        cell.streamMediaBox=null;cell.streamLinkBox=null;
        cell.streamMediaSig="";cell.streamLinkSig="";}
    void appendUserBubble(Cell cell,String text){
        if(cell.msgBox==null)return;
        if(cell.msgBox.getChildCount()==1&&cell.msgBox.getChildAt(0) instanceof TextView
                &&((TextView)cell.msgBox.getChildAt(0)).getText().toString().startsWith("暂无对话"))
            cell.msgBox.removeAllViews();
        addBubble(cell,"user",text,false);
        scrollBottom(cell);
    }
    long fileMtime(String name){
        try{File f=new File(getFilesDir(),name);
            return f.exists()?f.lastModified():0;}catch(Exception e){return 0;}}
    // Markdown 简渲染：标题/粗体/行内代码/代码块/链接
    TextView markdownView(String text){
        TextView tv=new TextView(this);tv.setTextSize(UiTokens.textSize(12));tv.setTextColor(TEXT);
        tv.setLineSpacing(dp(1),1.08f);tv.setTextIsSelectable(true);
        tv.setSingleLine(false);tv.setEllipsize(null);
        if(android.os.Build.VERSION.SDK_INT>=23)tv.setBreakStrategy(android.text.Layout.BREAK_STRATEGY_SIMPLE);
        tv.setMovementMethod(LinkMovementMethod.getInstance());
        tv.setText(markdownSpannable(text));return tv;
    }
    CharSequence markdownSpannable(String text){
        SpannableStringBuilder sb=new SpannableStringBuilder();
        String[] lines=text.split("\n",-1);boolean inCode=false;
        for(int li=0;li<lines.length;li++){
            String line=lines[li];
            if(line.trim().startsWith("```")){inCode=!inCode;continue;}
            int start=sb.length();
            if(inCode){
                sb.append(line);
                sb.setSpan(new TypefaceSpan("monospace"),start,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(INPUT),start,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }else if(line.startsWith("#")){
                String h=line.replaceFirst("^#+\\s*","");
                sb.append(h);
                sb.setSpan(new StyleSpan(Typeface.BOLD),start,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new RelativeSizeSpan(1.15f),start,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }else{
                appendInline(sb,line);
            }
            if(li<lines.length-1)sb.append("\n");
        }
        return sb;
    }
    void appendInline(SpannableStringBuilder sb,String line){
        // [文字](url) 与 **粗体** 与 `代码` 与裸链接
        Pattern pat=Pattern.compile("\\[([^\\]]+)\\]\\((https?://[^)\\s]+)\\)|\\*\\*([^*]+)\\*\\*|`([^`]+)`|(https?://[^\\s)]+)");
        Matcher m=pat.matcher(line);int last=0;
        while(m.find()){
            sb.append(line.substring(last,m.start()));
            int st=sb.length();
            if(m.group(1)!=null){sb.append(m.group(1));
                sb.setSpan(new URLSpan(m.group(2)),st,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
            else if(m.group(3)!=null){sb.append(m.group(3));
                sb.setSpan(new StyleSpan(Typeface.BOLD),st,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
            else if(m.group(4)!=null){sb.append(m.group(4));
                sb.setSpan(new TypefaceSpan("monospace"),st,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new BackgroundColorSpan(INPUT),st,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
            else if(m.group(5)!=null){sb.append(m.group(5));
                sb.setSpan(new URLSpan(m.group(5)),st,sb.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
            last=m.end();
        }
        sb.append(line.substring(last));
    }
    // 文件预览：图片/SVG/HTML/视频/音频/文档/压缩包/链接都能预览或打开下载，显示不了明示原因
    String mediaKind(String url){
        String u=url.toLowerCase(Locale.US);
        int q=u.indexOf('?'); if(q>0)u=u.substring(0,q);
        if(u.matches(".*\\.(png|jpe?g|gif|webp|bmp)$"))return "图片";
        if(u.endsWith(".svg"))return "SVG";
        if(u.matches(".*\\.(html?|xhtml)$"))return "HTML";
        if(u.matches(".*\\.(mp4|webm|mov|mkv|avi)$"))return "视频";
        if(u.matches(".*\\.(mp3|wav|ogg|m4a|aac|flac)$"))return "音频";
        if(u.matches(".*\\.(pdf|docx?|xlsx?|pptx?|md|txt|csv|json)$"))return "文档";
        if(u.matches(".*\\.(zip|rar|7z|tar|gz|apk)$"))return "压缩包";
        return "链接";
    }
    String mediaIcon(String kind){
        if("图片".equals(kind))return "🖼"; if("SVG".equals(kind))return "🎨";
        if("HTML".equals(kind))return "🌐"; if("视频".equals(kind))return "🎬";
        if("音频".equals(kind))return "🎵"; if("文档".equals(kind))return "📄";
        if("压缩包".equals(kind))return "🗜"; return "🔗";
    }
    void addMediaViews(LinearLayout wrap,String text){
        Matcher m=Pattern.compile("!?\\[[^\\]]*\\]\\((https?://[^)\\s]+)\\)|(https?://[^\\s)\\]]+)",Pattern.CASE_INSENSITIVE).matcher(text);
        Set<String> seen=new HashSet<>();int count=0;
        while(m.find()&&count<6){
            String url=m.group(1)!=null?m.group(1):m.group(2);
            if(url==null)continue;
            url=url.replaceAll("[，。；：、]+$","");
            if(!seen.add(url))continue;count++;
            String kind=mediaKind(url);
            if("图片".equals(kind)){
                ImageView iv=new ImageView(this);iv.setAdjustViewBounds(true);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);iv.setBackground(bg(INPUT,10,LINE));
                final String fu=url;
                iv.setOnClickListener(v->previewMedia(fu,kind));
                LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(-1,dp(140));ip.topMargin=dp(6);
                wrap.addView(iv,ip);loadThumb(iv,url);
            }
            String name=url.substring(url.lastIndexOf('/')+1);
            int q=name.indexOf('?');if(q>0)name=name.substring(0,q);
            if(name.isEmpty())name=url;
            if(name.length()>34)name=name.substring(0,34)+"…";
            Button fb=btn(mediaIcon(kind)+" "+kind+" · "+name,INPUT,TEXT);
            fb.setGravity(Gravity.CENTER_VERTICAL|Gravity.LEFT);fb.setPadding(dp(10),0,dp(8),0);
            final String fu2=url;
            fb.setOnClickListener(v->previewMedia(fu2,kind));
            LinearLayout.LayoutParams fp=new LinearLayout.LayoutParams(-1,dp(42));fp.topMargin=dp(6);
            wrap.addView(fb,fp);
        }
    }
    void downloadMedia(String url){
        try{
            android.app.DownloadManager dm=(android.app.DownloadManager)getSystemService(DOWNLOAD_SERVICE);
            android.app.DownloadManager.Request req=new android.app.DownloadManager.Request(Uri.parse(url));
            String name=url.substring(url.lastIndexOf('/')+1);
            int q=name.indexOf('?');if(q>0)name=name.substring(0,q);
            if(name.isEmpty())name="download";
            req.setTitle(name);req.setNotificationVisibility(
                android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS,name);
            dm.enqueue(req);toast("已开始下载到「下载」文件夹");
        }catch(Exception e){
            try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}
            catch(Exception e2){toast("下载失败："+e.getMessage());}
        }
    }
    void openExternalMedia(String url){
        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}
        catch(Exception e){toast("没有能打开的应用，可点下载保存");downloadMedia(url);}
    }
    void previewMedia(String url,String kind){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14),dp(8),dp(14),dp(8));
        TextView urlTv=tv(url,11,SUB,false);urlTv.setTextIsSelectable(true);box.addView(urlTv);
        final android.media.MediaPlayer[] player={null};
        if("图片".equals(kind)||"SVG".equals(kind)||"HTML".equals(kind)){
            WebView wv=new WebView(this);
            wv.getSettings().setJavaScriptEnabled(true);
            wv.getSettings().setDomStorageEnabled(true);
            wv.getSettings().setLoadWithOverviewMode(true);
            wv.getSettings().setUseWideViewPort(true);
            wv.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_DEFAULT);
            wv.setWebViewClient(new WebViewClient(){
                @Override public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError err){
                    if(req!=null&&req.isForMainFrame())
                        Toast.makeText(QuadActivity.this,"预览加载失败（"+err.getDescription()+"），可点下载",Toast.LENGTH_LONG).show();}
            });
            if("图片".equals(kind))wv.loadDataWithBaseURL(null,
                "<html><body style='margin:0;background:#111'><img src='"+url+"' style='width:100%'/></body></html>",
                "text/html","UTF-8",null);
            else wv.loadUrl(url);
            LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(-1,dp(420));wp.topMargin=dp(8);
            box.addView(wv,wp);
        }else if("视频".equals(kind)){
            VideoView vv=new VideoView(this);
            vv.setVideoURI(Uri.parse(url));
            android.widget.MediaController mc=new android.widget.MediaController(this);
            mc.setAnchorView(vv);vv.setMediaController(mc);
            vv.setOnErrorListener((mp,what,extra)->{
                Toast.makeText(this,"视频播放失败（格式可能不支持），可点下载",Toast.LENGTH_LONG).show();return true;});
            LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(-1,dp(260));vp.topMargin=dp(8);
            box.addView(vv,vp);vv.start();
        }else if("音频".equals(kind)){
            TextView hint=tv("点播放试听，失败可下载。",12,SUB,false);box.addView(hint);
            Button play=btn("▶ 播放",VIOLET,UiTokens.ON_PRIMARY);
            play.setOnClickListener(v->{
                try{
                    if(player[0]!=null&&player[0].isPlaying()){player[0].pause();play.setText("▶ 继续播放");return;}
                    if(player[0]==null){player[0]=new android.media.MediaPlayer();
                        player[0].setDataSource(url);player[0].prepareAsync();
                        player[0].setOnPreparedListener(mp->{mp.start();play.setText("⏸ 暂停");});
                        player[0].setOnErrorListener((mp,w,e)->{toast("音频播放失败，可点下载");return true;});
                        play.setText("加载中…");}
                    else{player[0].start();play.setText("⏸ 暂停");}
                }catch(Exception e){toast("音频播放失败："+e.getMessage()+"，可点下载");}
            });
            LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(48));pp.topMargin=dp(8);
            box.addView(play,pp);
        }else{
            String reason="文档".equals(kind)?"文档在这里不能直接渲染，可用其他应用打开或下载保存。"
                :"压缩包".equals(kind)?"压缩包不能直接预览，下载后用文件管理器解压。"
                :"链接在这里不直接打开，可用浏览器打开或下载。";
            TextView hint=tv(reason,13,TEXT,false);hint.setPadding(0,dp(10),0,0);box.addView(hint);
        }
        Button copyBtn=btn("复制链接",INPUT,TEXT);
        copyBtn.setOnClickListener(v->{
            try{android.content.ClipboardManager cm=(android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("link",url));
                toast("链接已复制");}catch(Exception e){toast("复制失败");}});
        LinearLayout.LayoutParams copyLp=new LinearLayout.LayoutParams(-1,dp(48));
        copyLp.topMargin=dp(8);box.addView(copyBtn,copyLp);
        AlertDialog dlg=new AlertDialog.Builder(this,dlgTheme())
            .setTitle(mediaIcon(kind)+" "+kind+"预览").setView(box)
            .setPositiveButton("下载",null)
            .setNeutralButton("外部打开",null)
            .setNegativeButton("关闭",null).create();
        dlg.setOnDismissListener(d->{if(player[0]!=null){try{player[0].release();}catch(Exception ignored){}}});
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->downloadMedia(url));
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->openExternalMedia(url));
    }
    void loadThumb(ImageView iv,String url){
        new Thread(()->{
            try{java.net.HttpURLConnection c=(java.net.HttpURLConnection)new java.net.URL(url).openConnection();
                c.setConnectTimeout(8000);c.setReadTimeout(12000);
                InputStream is=c.getInputStream();
                Bitmap bmp=BitmapFactory.decodeStream(is);is.close();c.disconnect();
                if(bmp!=null)handler.post(()->iv.setImageBitmap(bmp));
            }catch(Exception ignored){}
        }).start();
    }
    // 原生发送：每格独立槽位进程服务，多账号并行
    Class<?> chatServiceClass(int slot){
        Class<?>[] cls={Slot1ChatService.class,Slot2ChatService.class,Slot3ChatService.class,Slot4ChatService.class,Slot5ChatService.class,
            Slot6ChatService.class,Slot7ChatService.class,Slot8ChatService.class,Slot9ChatService.class,Slot10ChatService.class};
        return cls[slot-1];}
    boolean sendNative(Cell cell,String text){return sendNative(cell,text,false);}
    // 返回是否接受（已派发/已排队/已记失败可重试）；被拒时调用方保留草稿
    boolean sendNative(Cell cell,String text,boolean retry){
        JSONObject acc=accountBySlot(cell.slot);
        if(acc==null){toast("账号卡不存在，草稿已保留");return false;}
        if(cellActive(cell)){
            return enqueue(cell,text,acc,
                "◐ 排队中（前面还有 "+(cell.sendQueue.size()+1)+" 条）");}
        JSONObject pend=pendingOf(cell.slot);
        if(pend!=null&&!pend.optString("reqId").isEmpty()
                &&!pend.optString("reqId").equals(cell.reqId)
                &&!pend.optBoolean("watchdog",false)){
            // 同槽位他页请求进行中：本地排队，不并发派发覆盖单文件终态
            return enqueue(cell,text,acc,"◐ 排队等待该账号上一条完成…");}
        if(pend!=null&&pend.optBoolean("watchdog",false)
                &&!pend.optString("reqId").equals(cell.reqId))
            toast(accName(cell.slot)+" 上一条已超时明示，新请求可能覆盖其迟到回复");
        cell.lastPrompt=text;cell.expandedText=false;cell.watchdogFired=false;
        if(!retry)addHistory(cell.slot,"user",text,"我","@"+accName(cell.slot),"");
        cell.reqId=UUID.randomUUID().toString();cell.state="connecting";cell.streamText="";
        cell.reqStartedAt=System.currentTimeMillis();cell.lastProgressAt=cell.reqStartedAt;
        cell.lastNativeSig="";cell.lastSeenNativeSig=nativeSig(cell.slot);
        cell.lastNativeCheckAt=0;cell.lastNativeMtime=0;clearStreamRefs(cell);
        cell.lastHistoryMtime=fileMtime("quad_history_slot"+cell.slot+".json");
        cell.lastHistorySig=historySig(cell.slot);
        if(cell.status!=null)setCellStatus(cell,"◐ 发送中…",false);
        if(cell.retryBtn!=null)cell.retryBtn.setVisibility(View.GONE);
        if(!retry)appendUserBubble(cell,text);
        pendingPutCell(cell); // 先登记再派发，离开/被杀后仍有人接管
        Intent it=new Intent(this,chatServiceClass(cell.slot));
        it.putExtra("reqId",cell.reqId);it.putExtra("prompt",text);
        it.putExtra("proxy",acc.optString("proxy"));
        it.putExtra("ua",acc.optString("fp_ua"));it.putExtra("lang",acc.optString("fp_lang"));
        try{startService(it);return true;}
        catch(Exception e){
            pendingClear(cell.slot,cell.reqId);
            cell.state="failed";
            addHistory(cell.slot,"failed","原生服务启动失败："+e.getMessage()+"\n[prompt]"+text,
                accName(cell.slot),"我",text);
            cell.lastHistorySig=historySig(cell.slot);
            if(cell.status!=null)setCellStatus(cell,
                "✕ 原生服务启动失败："+e.getMessage()+"，可点重试或隔离页回退",true);
            if(cell.retryBtn!=null)cell.retryBtn.setVisibility(View.VISIBLE);
            // 草稿回填格内输入（统一发送时也留一份），不丢失
            if(cell.cellInput!=null&&cell.cellInput.getText().toString().trim().isEmpty())
                cell.cellInput.setText(text);
            toast(accName(cell.slot)+" 发送启动失败，已保留草稿可重试");
            return true;}
    }
    boolean enqueue(Cell cell,String text,JSONObject acc,String statusMsg){
        if(cell.sendQueue.size()>=5){
            toast(acc.optString("name")+" 队列已满（5条），草稿已保留稍后再发");
            return false;}
        cell.sendQueue.add(text);
        addHistory(cell.slot,"user",text,"我","@"+accName(cell.slot),"");
        cell.lastHistoryMtime=fileMtime("quad_history_slot"+cell.slot+".json");
        cell.lastHistorySig=historySig(cell.slot);
        appendUserBubble(cell,text);
        if(cell.status!=null)setCellStatus(cell,statusMsg,false);
        pendingSyncQueue(cell);
        toast(acc.optString("name")+" 已排队");
        return true;
    }
    // 终态/看门狗后同步派发下一条，不用延迟（延迟窗口内新发送会插队并重复记历史）
    void maybeDispatchNext(Cell cell){
        if(cell.sendQueue.isEmpty()||cellActive(cell))return;
        JSONObject pend=pendingOf(cell.slot);
        if(pend!=null&&!pend.optString("reqId").isEmpty()
                &&!pend.optString("reqId").equals(cell.reqId)
                &&!pend.optBoolean("watchdog",false))return; // 等他页收尾
        if(accountBySlot(cell.slot)==null){
            // 账号卡已删：排队消息逐条明示失败，不静默丢失
            while(!cell.sendQueue.isEmpty()){
                String t=cell.sendQueue.poll();
                addHistory(cell.slot,"failed","账号卡已删除，排队消息未发送\n[prompt]"+t,
                    accName(cell.slot),"我",t);}
            if(cell.status!=null)setCellStatus(cell,"✕ 账号卡已删除，排队消息未发送",true);
            return;
        }
        String next=cell.sendQueue.poll();
        cell.state="idle";
        if(!sendNative(cell,next,true)){
            // 被拒（如队列判定变化）放回队首等下轮，不丢
            java.util.ArrayDeque<String> q=new java.util.ArrayDeque<>();
            q.add(next);q.addAll(cell.sendQueue);cell.sendQueue=q;
        }
    }
    String historySig(int slot){
        File f=new File(getFilesDir(),"quad_history_slot"+slot+".json");
        return f.exists()?f.lastModified()+":"+f.length():"";}
    // 他页已收尾写过历史时去重：同 prompt、开始时间之后已有同类终态记录
    boolean alreadyRecorded(Cell cell,String state,String text){
        JSONArray a=history(cell.slot);
        String wantRole="done".equals(state)?"assistant":"failed";
        for(int i=a.length()-1;i>=0;i--){JSONObject o=a.optJSONObject(i);if(o==null)continue;
            if(o.optLong("ts",0)<cell.reqStartedAt-1000)break;
            if(!wantRole.equals(o.optString("role")))continue;
            if(!cell.lastPrompt.equals(o.optString("prompt")))continue;
            if("done".equals(state)&&!text.equals(o.optString("text")))continue;
            return true;}
        return false;
    }
    int sendNativeAll(String text){
        int sent=0;List<String> rejected=new ArrayList<>();
        for(Cell cell:cells){if(cell.slot>0&&accountBySlot(cell.slot)!=null){
            if(sendNative(cell,text))sent++;
            else{rejected.add(accName(cell.slot));
                if(cell.cellInput!=null&&cell.cellInput.getText().toString().trim().isEmpty())
                    cell.cellInput.setText(text);}}}
        if(sent==0)toast("没有可发的账号，先选账号（草稿已保留）");
        else setStatus("已并行发往 "+sent+" 个账号，流式回复同时显示。"
            +(rejected.isEmpty()?"":" 未接受："+String.join("、",rejected)+"（队列满，稍后重发）"));
        return sent;
    }
    Runnable nativePoll;
    void startNativePoll(){
        if(nativePoll==null){
            nativePoll=new Runnable(){public void run(){
                if(foreground){pollNative();
                    // 流式回复250ms跟手，空闲1秒查历史/迟到终态，不每120ms扫文件抢主线程
                    boolean anyActive=false;
                    for(Cell c:cells)if(cellActive(c)){anyActive=true;break;}
                    if(!anyActive)for(Cell c:detached.values())if(cellActive(c)){anyActive=true;break;}
                    handler.postDelayed(this,PerfLogic.quadPollMs(anyActive));}}};
        }
        handler.removeCallbacks(nativePoll);
        if(foreground)handler.postDelayed(nativePoll,250);
    }
    void setCellStatus(Cell cell,String text,boolean failed){
        if(cell.status==null||text.equals(cell.lastStatusText))return;
        cell.lastStatusText=text;cell.status.setText(text);
        cell.status.setTextColor(failed?UiTokens.DANGER:SUB);
    }
    void pollNative(){
        adoptPending();
        List<Cell> all=new ArrayList<>(cells);
        for(Cell c:detached.values())if(!all.contains(c))all.add(c);
        long now=System.currentTimeMillis();
        for(Cell cell:all){
            if(cell.slot<=0)continue;
            boolean inGrid=cells.contains(cell);
            if(!cellActive(cell)){
                // 排队等待他页收尾的，pending 清掉后立刻派发
                if(!cell.sendQueue.isEmpty())maybeDispatchNext(cell);
                if(cellActive(cell))continue;
                checkLateTerminal(cell,inGrid,now);
                if(inGrid&&cell.msgBox!=null&&cell.streamWrap==null){
                    // 历史被其他入口更新时增量刷新并滚到底（renderHistory 内处理）
                    String hs=historySig(cell.slot);
                    if(!hs.equals(cell.lastHistorySig))renderHistory(cell);
                }
                continue;
            }
            String sig=nativeSig(cell.slot);
            boolean changed=!sig.equals(cell.lastSeenNativeSig);
            cell.lastSeenNativeSig=sig;
            if(changed)cell.lastProgressAt=now;
            if(!changed&&now-cell.lastNativeCheckAt<2000){
                checkWatchdog(cell,inGrid,now);
                continue;
            }
            cell.lastNativeCheckAt=now;
            String t=readFile("quad_native_slot"+cell.slot+".json");
            if(t==null){checkWatchdog(cell,inGrid,now);continue;}
            JSONObject o;try{o=new JSONObject(t);}
            catch(Exception e){checkWatchdog(cell,inGrid,now);continue;}
            // reqId 不符/解析失败不消费签名：终态不会因同 mtime、半截文件被漏掉，定时复读
            if(!cell.reqId.equals(o.optString("reqId"))){
                checkWatchdog(cell,inGrid,now);continue;}
            cell.lastNativeSig=sig;
            String state=o.optString("state"),text=o.optString("text"),note=o.optString("note");
            JSONArray media=o.optJSONArray("media");
            if("done".equals(state)||"failed".equals(state)){
                finishNative(cell,inGrid,state,text,note,media);
            }else{
                cell.state=state;
                String label="connecting".equals(state)?"发送中…":"thinking".equals(state)?"思考中…":"回复中…";
                if(inGrid)setCellStatus(cell,"◐ "+label
                    +(note.isEmpty()||note.equals(label)?"":" · "+note),false);
                if(inGrid&&cell.msgBox!=null
                        &&(!text.isEmpty()||(media!=null&&media.length()>0)
                        ||note.contains("生成")||note.contains("等待文件")))
                    updateStream(cell,text,media,note,false);
                else if(!inGrid)cell.streamText=text;
                checkWatchdog(cell,inGrid,now);
            }
        }
    }
    // 看门狗：300 秒原生文件无任何变化（原生层流式空闲超时 180 秒）明示失败，
    // 不无限转圈；排队下一条继续派发，无排队时保留迟到监听（终态迟到仍保存）。
    boolean checkWatchdog(Cell cell,boolean inGrid,long now){
        if(!cellActive(cell))return false;
        if(now-cell.lastProgressAt<=300_000L||now-cell.reqStartedAt<=300_000L)return false;
        cell.state="failed";cell.watchdogFired=true;
        String msg="等待超时：300 秒无任何进展，服务可能已退出。可点重试。";
        if(terminalRecorded.add(cell.reqId+":watchdog")
                &&!alreadyRecorded(cell,"failed",""))
            addHistory(cell.slot,"failed",msg+"\n[prompt]"+cell.lastPrompt,
                accName(cell.slot),"我",cell.lastPrompt);
        if(inGrid){
            setCellStatus(cell,"✕ "+msg,true);
            if(cell.retryBtn!=null)cell.retryBtn.setVisibility(View.VISIBLE);
            if(cell.streamWrap!=null){
                updateStream(cell,cell.streamText.isEmpty()?"⚠ "+msg:cell.streamText,
                    null,msg,true);
                if(cell.streamHead!=null)cell.streamHead.setText("失败");
                clearStreamRefs(cell);
                cell.lastHistorySig=historySig(cell.slot);
            }else if(cell.msgBox!=null)renderHistory(cell);
        }else{cell.lastHistorySig=historySig(cell.slot);
            toast(accName(cell.slot)+" "+msg+"（已记入回复汇总）");}
        if(cell.sendQueue.isEmpty())pendingMarkWatchdog(cell);
        else{pendingClear(cell.slot,cell.reqId);maybeDispatchNext(cell);}
        return true;
    }
    void finishNative(Cell cell,boolean inGrid,String state,String text,String note,JSONArray media){
        cell.state=state;
        boolean first=terminalRecorded.add(cell.reqId+":"+state);
        boolean emptyDone="done".equals(state)&&text.trim().isEmpty()
            &&(media==null||media.length()==0);
        if(first&&!alreadyRecorded(cell,state,text)){
            if("done".equals(state)&&!emptyDone)
                addHistory(cell.slot,"assistant",text,accName(cell.slot),"我",cell.lastPrompt,media);
            else if(emptyDone)
                addHistory(cell.slot,"failed","对方返回空回复\n[prompt]"+cell.lastPrompt,
                    accName(cell.slot),"我",cell.lastPrompt);
            else
                addHistory(cell.slot,"failed",
                    (note.isEmpty()?"发送失败":note)+"\n[prompt]"+cell.lastPrompt,
                    accName(cell.slot),"我",cell.lastPrompt);
        }
        cell.lastHistoryMtime=fileMtime("quad_history_slot"+cell.slot+".json");
        pendingClear(cell.slot,cell.reqId);
        if(inGrid){
            String label="done".equals(state)?(emptyDone?"✕ 对方返回空回复":"● 完成")
                :"✕ 失败"+(note.isEmpty()?"":" · "+note);
            setCellStatus(cell,label,"failed".equals(state)||emptyDone);
            if(cell.retryBtn!=null)cell.retryBtn.setVisibility(
                "failed".equals(state)||emptyDone?View.VISIBLE:View.GONE);
            if(cell.streamWrap!=null){
                updateStream(cell,emptyDone?"⚠ 对方返回空回复"
                    :"failed".equals(state)&&text.isEmpty()
                        ?"⚠ "+(note.isEmpty()?"发送失败":note):text,media,note,true);
                if("failed".equals(state)||emptyDone){
                    if(cell.streamHead!=null)cell.streamHead.setText("失败");}
                clearStreamRefs(cell);
                cell.lastHistorySig=historySig(cell.slot);
            }else if(cell.msgBox!=null)renderHistory(cell);
        }else if(first){
            cell.lastHistorySig=historySig(cell.slot);
            toast("done".equals(state)&&!emptyDone
                ?accName(cell.slot)+" 已回复，结果已写入回复汇总"
                :accName(cell.slot)+" 回复失败，已记入回复汇总可重试");
        }
        // 同步派发排队下一条（原 300ms 延迟窗口会插队重复记历史）
        maybeDispatchNext(cell);
        if(!inGrid&&cell.sendQueue.isEmpty()&&!cellActive(cell)&&cell.orphanOnly)
            detached.remove(cell.slot);
    }
    // 迟到终态：看门狗明示失败后服务才写回 done，仍保存回复不丢
    void checkLateTerminal(Cell cell,boolean inGrid,long now){
        if(cell.reqId==null||cell.reqId.isEmpty())return;
        if(!"failed".equals(cell.state)||!cell.watchdogFired)return;
        if(now-cell.reqStartedAt>20*60_000L){
            // 迟到监听到期清理，不无限占 pending
            pendingClear(cell.slot,cell.reqId);
            cell.reqId="";cell.watchdogFired=false;
            if(!inGrid&&cell.orphanOnly)detached.remove(cell.slot);
            return;
        }
        String sig=nativeSig(cell.slot);
        if(sig.equals(cell.lastSeenNativeSig)&&now-cell.lastNativeCheckAt<2000)return;
        cell.lastSeenNativeSig=sig;cell.lastNativeCheckAt=now;
        String t=readFile("quad_native_slot"+cell.slot+".json");if(t==null)return;
        JSONObject o;try{o=new JSONObject(t);}catch(Exception e){return;}
        if(!cell.reqId.equals(o.optString("reqId")))return;
        String state=o.optString("state"),text=o.optString("text");
        JSONArray media=o.optJSONArray("media");
        if("done".equals(state)&&(!text.trim().isEmpty()||(media!=null&&media.length()>0))){
            if(terminalRecorded.add(cell.reqId+":done")&&!alreadyRecorded(cell,"done",text))
                addHistory(cell.slot,"assistant",text,accName(cell.slot),"我",cell.lastPrompt,media);
            if(!inGrid)cell.lastHistorySig=historySig(cell.slot);
            cell.state="done";cell.watchdogFired=false;
            pendingClear(cell.slot,cell.reqId);
            if(inGrid){setCellStatus(cell,"● 迟到回复已保存",false);
                if(cell.retryBtn!=null)cell.retryBtn.setVisibility(View.GONE);
                if(cell.msgBox!=null)renderHistory(cell);}
            toast(accName(cell.slot)+" 迟到回复已保存到回复汇总");
            maybeDispatchNext(cell);
        }else if("failed".equals(state)){
            // 服务最终也失败：看门狗已明示记过，不重复记，只清理监听
            pendingClear(cell.slot,cell.reqId);
            cell.watchdogFired=false;
            if(!inGrid&&cell.orphanOnly&&cell.sendQueue.isEmpty())
                detached.remove(cell.slot);
        }
    }
    String excerptText(int slot){
        String t=readFile("localgroup_slot"+slot+".txt");
        if(t==null||t.trim().isEmpty())return "暂无回复摘录。\n点「对话」聊完返回，或点「读回复」，这里自动显示该账号页面尾部。";
        t=t.trim();if(t.length()>1600)t="…"+t.substring(t.length()-1600);
        return t;}
    String readFile(String name){
        try{File f=new File(getFilesDir(),name);if(!f.exists())return null;
            long len=f.length();if(len>4*1024*1024)len=4*1024*1024;
            byte[] buf=new byte[(int)len];int off=0;
            FileInputStream is=new FileInputStream(f);
            while(off<buf.length){int n=is.read(buf,off,buf.length-off);
                if(n<0)break;off+=n;}
            is.close();
            return new String(buf,0,off,"UTF-8");}catch(Exception e){return null;}}
    // ---- 格内 WebView（支持多档案）：逐格延迟、自动重建、降载 ----
    void buildWebCell(Cell cell,JSONObject acc){
        cell.overlay=new LinearLayout(this);cell.overlay.setOrientation(LinearLayout.VERTICAL);
        cell.overlay.setGravity(Gravity.CENTER);cell.overlay.setPadding(dp(12),dp(12),dp(12),dp(12));
        cell.overlay.setBackground(bg(INPUT,12));
        ProgressBar spin=new ProgressBar(this);spin.setIndeterminate(true);
        spin.getIndeterminateDrawable().setColorFilter(VIOLET,PorterDuff.Mode.SRC_IN);
        cell.overlay.addView(spin,new LinearLayout.LayoutParams(dp(34),dp(34)));
        cell.overlayText=tv("排队加载中…（逐格延迟降内存）",12,SUB,false);
        cell.overlayText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(-1,-2);tp.topMargin=dp(10);
        cell.overlay.addView(cell.overlayText,tp);
        cell.overlayBtn=btn("重试",VIOLET,UiTokens.ON_PRIMARY);cell.overlayBtn.setVisibility(View.GONE);
        cell.overlayBtn.setOnClickListener(v->{cell.rebuilds=0;createWeb(cell,acc,0);});
        LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(dp(120),dp(44));bp.topMargin=dp(10);
        cell.overlay.addView(cell.overlayBtn,bp);
        cell.body.addView(cell.overlay,new FrameLayout.LayoutParams(-1,-1));
        createWeb(cell,acc,cell.idx*800L);
    }
    void createWeb(Cell cell,JSONObject acc,long delayMs){
        if(cell.web!=null){cell.body.removeView(cell.web);try{cell.web.destroy();}catch(Exception ignored){}cell.web=null;}
        cell.pageFinished=false;cell.loadScheduled=true;
        if(cell.overlay!=null){cell.overlay.setVisibility(View.VISIBLE);
            cell.overlayText.setText(delayMs>0?"排队加载中…（逐格延迟降内存）":"加载中…");
            cell.overlayBtn.setVisibility(View.GONE);}
        handler.postDelayed(()->{
            if(isFinishing()||cell.slot<=0)return;
            WebView web=new WebView(this);cell.web=web;
            try{androidx.webkit.WebViewCompat.setProfile(web,"quad_slot"+cell.slot);}catch(Exception ignored){}
            WebSettings s=web.getSettings();
            s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);s.setDatabaseEnabled(true);
            s.setSupportZoom(false);s.setBuiltInZoomControls(false);s.setDisplayZoomControls(false);
            s.setLoadWithOverviewMode(true);s.setUseWideViewPort(true);
            s.setMediaPlaybackRequiresUserGesture(true); // 动画/媒体降载
            s.setJavaScriptCanOpenWindowsAutomatically(true);s.setSupportMultipleWindows(true);
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
            s.setCacheMode(WebSettings.LOAD_DEFAULT);
            String ua=s.getUserAgentString();
            if(ua!=null){String chrome="120.0.0.0";
                Matcher cm=Pattern.compile("Chrome/([0-9.]+)").matcher(ua);if(cm.find())chrome=cm.group(1);
                s.setUserAgentString("Mozilla/5.0 (Linux; Android "+Build.VERSION.RELEASE+"; "+Build.MODEL+") AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"+chrome+" Mobile Safari/537.36");}
            String fpUa=acc.optString("fp_ua");if(!fpUa.trim().isEmpty())s.setUserAgentString(fpUa.trim());
            try{CookieManager cmgr=CookieManager.getInstance();cmgr.setAcceptCookie(true);
                cmgr.setAcceptThirdPartyCookies(web,true);}catch(Exception ignored){}
            web.setWebViewClient(new WebViewClient(){
                @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                    String u=req.getUrl().toString();
                    if(u.startsWith("http://")||u.startsWith("https://"))return false;
                    try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(u)));}catch(Exception ignored){}
                    return true;}
                @Override public void onPageStarted(WebView v,String u,Bitmap f){
                    cell.pageFinished=false;
                    if(cell.overlay!=null){cell.overlay.setVisibility(View.VISIBLE);
                        cell.overlayText.setText("加载中…");cell.overlayBtn.setVisibility(View.GONE);}
                    handler.postDelayed(()->{
                        if(!cell.pageFinished&&cell.web==v)showCellError(cell,"加载超过 25 秒还没打开，检查网络后重试。");
                    },25000);}
                @Override public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError err){
                    if(req!=null&&req.isForMainFrame())
                        showCellError(cell,"页面打不开（"+err.getErrorCode()+"）"+err.getDescription());}
                @Override public void onReceivedHttpError(WebView v,WebResourceRequest req,WebResourceResponse resp){
                    if(req!=null&&req.isForMainFrame()&&resp!=null&&resp.getStatusCode()>=400)
                        showCellError(cell,"服务器返回 "+resp.getStatusCode()+"，页面没打开。");}
                @Override public void onReceivedSslError(WebView v,SslErrorHandler h,android.net.http.SslError e){
                    h.cancel();showCellError(cell,"安全连接验证失败，已停止加载。");}
                @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){
                    // 进程退出自动重建该格，不整页空白
                    cell.web=null;
                    try{cell.body.removeView(v);}catch(Exception ignored){}
                    if(cell.rebuilds<2){cell.rebuilds++;
                        setStatus("这个账号网页进程退出，正在自动重建（第"+cell.rebuilds+"次）…");
                        handler.postDelayed(()->createWeb(cell,acc,600),800);
                    }else showCellError(cell,"网页进程反复退出（内存不够）。点重试，或切 2 个。");
                    return true;}
                @Override public void onPageFinished(WebView v,String u){
                    cell.pageFinished=true;
                    try{CookieManager.getInstance().flush();}catch(Exception ignored){}
                    if(cell.overlay!=null)cell.overlay.setVisibility(View.GONE);
                    // 动画降载：尊重减少动态效果
                    v.evaluateJavascript("(function(){var st=document.createElement('style');"
                        +"st.textContent='*{animation-duration:0.01ms!important;transition-duration:0.01ms!important}';"
                        +"document.head&&document.head.appendChild(st);})()",null);
                                        if(!pendingSend.isEmpty()&&!pendingSent.contains(cell.slot)){
                        pendingSent.add(cell.slot);
                        handler.postDelayed(()->injectSend(v,pendingSend),900);
                        if(pendingSent.size()>=cellSlots.stream().filter(x->x>0).count())pendingSend="";}}
            });
            web.setWebChromeClient(new WebChromeClient(){
                @Override public boolean onCreateWindow(WebView v,boolean d,boolean g,Message m){
                    WebView.HitTestResult hr=v.getHitTestResult();
                    String extra=hr!=null?hr.getExtra():null;
                    if(extra!=null&&(extra.startsWith("http://")||extra.startsWith("https://"))){v.loadUrl(extra);return true;}
                    WebView popup=new WebView(QuadActivity.this);
                    popup.getSettings().setJavaScriptEnabled(true);popup.getSettings().setDomStorageEnabled(true);
                    popup.setWebViewClient(new WebViewClient(){
                        @Override public boolean shouldOverrideUrlLoading(WebView pv,WebResourceRequest req){
                            String u=req.getUrl().toString();
                            if(u.startsWith("http://")||u.startsWith("https://"))v.loadUrl(u);
                            return true;}});
                    WebView.WebViewTransport t=(WebView.WebViewTransport)m.obj;t.setWebView(popup);
                    m.sendToTarget();return true;}
                @Override public boolean onShowFileChooser(WebView v,ValueCallback<Uri[]> cb,FileChooserParams params){
                    if(fileCallback!=null)fileCallback.onReceiveValue(null);
                    fileCallback=cb;
                    Intent it;try{it=params.createIntent();}
                    catch(Exception e){it=new Intent(Intent.ACTION_GET_CONTENT);it.setType("*/*");}
                    it.addCategory(Intent.CATEGORY_OPENABLE);
                    try{startActivityForResult(Intent.createChooser(it,"选择文件"),1001);}
                    catch(Exception e){fileCallback=null;return false;}
                    return true;}
            });
            cell.body.addView(web,0,new FrameLayout.LayoutParams(-1,-1));
            String fpLang=acc.optString("fp_lang");
            if(!fpLang.trim().isEmpty()){Map<String,String> h=new HashMap<>();
                h.put("Accept-Language",fpLang.trim());web.loadUrl("https://muse.ai/",h);}
            else web.loadUrl("https://muse.ai/");
        },delayMs);
    }
    void showCellError(Cell cell,String msg){
        if(cell.overlay==null)return;
        cell.overlay.setVisibility(View.VISIBLE);
        cell.overlayText.setText("⚠ "+msg);
        cell.overlayBtn.setVisibility(View.VISIBLE);
        cell.overlay.bringToFront();}
    void toggleExpand(int idx){expanded=expanded==idx?-1:idx;applyExpand();}
    void applyExpand(){
        int cols=cols();
        for(int r=0;r<gridBox.getChildCount();r++){View row=gridBox.getChildAt(r);
            boolean rowHas=false;
            if(row instanceof LinearLayout){LinearLayout rl=(LinearLayout)row;
                for(int c=0;c<rl.getChildCount();c++){int i=r*cols+c;
                    boolean show=expanded<0||i==expanded;
                    rl.getChildAt(c).setVisibility(show?View.VISIBLE:View.GONE);
                    if(show)rowHas=true;}}
            row.setVisibility(rowHas?View.VISIBLE:View.GONE);}
        for(Cell cell:cells)if(cell.expandBtn!=null)
            cell.expandBtn.setText(expanded==cell.idx?"还原":"⛶");
    }
    // ---- 隔离页打开/队列 ----
    Class<?> slotClass(int slot){
        Class<?>[] cls={Slot1Activity.class,Slot2Activity.class,Slot3Activity.class,Slot4Activity.class,Slot5Activity.class,
            Slot6Activity.class,Slot7Activity.class,Slot8Activity.class,Slot9Activity.class,Slot10Activity.class};
        return cls[slot-1];}
    void openSlot(int slot,String mode,String text){
        JSONObject acc=accountBySlot(slot);if(acc==null){toast("账号卡不存在");return;}
        Intent it=new Intent(this,slotClass(slot));
        it.putExtra("accountId",acc.optLong("id"));it.putExtra("name",acc.optString("name"));
        it.putExtra("proxy",acc.optString("proxy"));
        it.putExtra("fpUa",acc.optString("fp_ua"));it.putExtra("fpLang",acc.optString("fp_lang"));
        it.putExtra("silentQuota",false);
        if("send".equals(mode)){it.putExtra("prefill",text);it.putExtra("autoSend",true);
            it.putExtra("readReply",false);it.putExtra("autoFinish",true);}
        else if("read".equals(mode)){it.putExtra("prefill","");it.putExtra("autoSend",false);
            it.putExtra("readReply",true);it.putExtra("autoFinish",true);}
        else{it.putExtra("prefill","");it.putExtra("autoSend",false);
            it.putExtra("readReply",false);it.putExtra("autoFinish",false);}
        startActivityForResult(it,7001);
    }
    void startQueue(List<Integer> slots,String mode,String text){
        if(queueRunning){toast("正在依次处理，稍等或返回取消");return;}
        queue.clear();for(int s:slots)if(s>=1&&s<=10&&accountBySlot(s)!=null&&!queue.contains(s))queue.add(s);
        if(queue.isEmpty()){toast("没有可处理的账号");return;}
        queueMode=mode;queueText=text;queueRunning=true;nextQueue();
    }
    void nextQueue(){
        if(queue.isEmpty()){queueRunning=false;
            setStatus("处理完成，回复已自动刷新。");return;}
        int slot=queue.remove(0);JSONObject acc=accountBySlot(slot);
        setStatus(("send".equals(queueMode)?"正在发送到「":"正在读「")
            +(acc!=null?acc.optString("name"):"槽位"+slot)+"」，完成后自动返回…（还剩 "+queue.size()+" 个）");
        handler.postDelayed(()->openSlot(slot,queueMode,queueText),350);
    }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req==1001){if(fileCallback!=null){
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res,data));
            fileCallback=null;}return;}
        if(req==7001){
            if(queueRunning)nextQueue();
        }
    }
    // ---- 增删改 ----
    void switchDialog(int idx){
        JSONArray a=accounts();List<String> names=new ArrayList<>();List<Integer> slots=new ArrayList<>();
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;int s=x.optInt("slot",0);
            if(s>=1&&s<=10){names.add(x.optString("name")+" · 槽位"+s);slots.add(s);}}
        names.add("＋ 新增账号…");slots.add(-1);
        names.add("清空此格");slots.add(0);
        new AlertDialog.Builder(this,dlgTheme()).setTitle("换账号")
            .setItems(names.toArray(new String[0]),(d,w)->{int s=slots.get(w);
                if(s==-1){addAccountDialog(idx);return;}
                if(s==cellSlots.get(idx))return;
                int other=s>0?cellSlots.indexOf(s):-1;
                if(other>=0&&other!=idx){
                    // 同账号不能占两格（会重复收终态重复记历史）：与那格交换位置
                    cellSlots.set(other,cellSlots.get(idx));
                    toast("该账号已在第"+(other+1)+"格，已交换位置");}
                Cell cur=idx<cells.size()?cells.get(idx):null;
                boolean wasActive=cur!=null&&(cellActive(cur)||!cur.sendQueue.isEmpty());
                cellSlots.set(idx,s);persistCells();buildGrid();
                if(wasActive&&!cellSlots.contains(cur.slot))
                    toast(accName(cur.slot)+" 进行中回复已转后台接管，结果写入回复汇总");
            }).show();
    }
    void addAccountDialog(int targetIdx){
        EditText nameIn=new EditText(this);nameIn.setHint("账号名称，如 03 · 小号");
        nameIn.setTextColor(TEXT);nameIn.setHintTextColor(SUB);nameIn.setSingleLine(true);
        LinearLayout wrap=new LinearLayout(this);wrap.setPadding(dp(20),dp(8),dp(20),0);
        wrap.addView(nameIn,new LinearLayout.LayoutParams(-1,dp(52)));
        new AlertDialog.Builder(this,dlgTheme()).setTitle("新增账号卡")
            .setMessage("只在本机新增账号卡并分配隔离槽位，不动服务器成员。")
            .setView(wrap)
            .setPositiveButton("新增",(d,w)->{String nm=nameIn.getText().toString().trim();
                if(nm.isEmpty()){toast("名称不能为空");return;}
                int slot=freeSlot();if(slot==0){toast("10 个槽位已满，先删一个账号卡");return;}
                JSONArray a=accounts();JSONObject x=new JSONObject();
                try{x.put("id",System.currentTimeMillis());x.put("name",nm);x.put("plan","免费版");
                    x.put("online",false);x.put("slot",slot);x.put("pinned",false);x.put("history",new JSONArray());}
                catch(Exception ignored){}
                boolean reuse=SlotOwnership.isReuse(SlotLedger.everUsed(this),slot);
                if(reuse)SlotLedger.archiveLocalSlotFiles(this,slot);
                SlotLedger.allocate(this,slot,x.optLong("id"),reuse);
                a.put(x);saveAccounts(a);
                int idx=targetIdx>=0?targetIdx:cellSlots.indexOf(0);
                if(idx>=0){cellSlots.set(idx,slot);persistCells();}
                toast("已新增「"+nm+"」槽位"+slot);buildGrid();})
            .setNegativeButton("取消",null).show();
    }
    void editDialog(int idx){
        int slot=cellSlots.get(idx);JSONObject acc=slot>0?accountBySlot(slot):null;
        if(acc==null){toast("空位先选账号");return;}
        ScrollView sv=new ScrollView(this);
        LinearLayout form=new LinearLayout(this);form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20),dp(8),dp(20),dp(8));
        EditText nameIn=field(form,"名称",acc.optString("name"));
        EditText proxyIn=field(form,"代理（隔离页每号生效）",acc.optString("proxy"));
        EditText uaIn=field(form,"指纹 UA（留空默认）",acc.optString("fp_ua"));
        EditText langIn=field(form,"指纹语言，如 zh-CN",acc.optString("fp_lang"));
        sv.addView(form);
        new AlertDialog.Builder(this,dlgTheme()).setTitle("修改账号 · 槽位"+slot)
            .setView(sv)
            .setPositiveButton("保存",(d,w)->{JSONArray a=accounts();
                for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
                    if(x.optInt("slot",0)==slot){try{x.put("name",nameIn.getText().toString().trim());
                        x.put("proxy",proxyIn.getText().toString().trim());
                        x.put("fp_ua",uaIn.getText().toString().trim());
                        x.put("fp_lang",langIn.getText().toString().trim());}catch(Exception ignored){}}}
                saveAccounts(a);toast("已保存");buildGrid();})
            .setNeutralButton("删除账号卡",(d,w)->deleteAccountDialog(slot))
            .setNegativeButton("取消",null).show();
    }
    EditText field(LinearLayout form,String label,String val){
        TextView lb=tv(label,12,SUB,false);lb.setPadding(0,dp(8),0,dp(2));form.addView(lb);
        EditText e=new EditText(this);e.setText(val);e.setTextColor(TEXT);e.setHintTextColor(SUB);
        e.setSingleLine(true);e.setBackground(bg(INPUT,12,LINE));e.setPadding(dp(10),0,dp(10),0);
        form.addView(e,new LinearLayout.LayoutParams(-1,dp(48)));return e;}
    void deleteCellDialog(int idx){
        int slot=cellSlots.get(idx);JSONObject acc=slot>0?accountBySlot(slot):null;
        String nm=acc!=null?acc.optString("name"):"空位";
        Cell cur=idx<cells.size()?cells.get(idx):null;
        boolean active=cur!=null&&(cellActive(cur)||!cur.sendQueue.isEmpty());
        new AlertDialog.Builder(this,dlgTheme()).setTitle("删除这个位置？")
            .setMessage("只把「"+nm+"」从叠话移走，不删账号卡、不删服务器成员数据。"
                +(active?"\n该账号有进行中/排队请求：移走后后台接管收尾，结果写入回复汇总，不会丢。":""))
            .setPositiveButton("删除",(d,w)->{cellSlots.set(idx,0);persistCells();buildGrid();
                if(active)toast(nm+" 进行中回复已转后台接管");})
            .setNegativeButton("取消",null).show();
    }
    void deleteAccountDialog(int slot){
        JSONObject acc=accountBySlot(slot);String nm=acc!=null?acc.optString("name"):"";
        Cell cur=null;
        for(Cell c:cells)if(c.slot==slot)cur=c;
        if(cur==null)cur=detached.get(slot);
        final Cell curF=cur;
        boolean active=cur!=null&&(cellActive(cur)||!cur.sendQueue.isEmpty());
        new AlertDialog.Builder(this,dlgTheme()).setTitle("删除账号卡？")
            .setMessage("删除本机账号卡「"+nm+"」和它的额度记录，槽位释放。只删本地账号卡，不删服务器成员数据；已登录网页会话不会被清除，槽位复用时可能看到旧登录，需在页面内退出。"
                +(active?"\n该账号有进行中请求：当前回复后台接管写入回复汇总；排队消息因账号卡已删会明示未发送。":""))
            .setPositiveButton("确认删除",(d,w)->{JSONArray a=accounts();JSONArray out=new JSONArray();
                for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);
                    if(x!=null&&x.optInt("slot",0)!=slot)out.put(x);}
                saveAccounts(out);
                for(int i=0;i<cellSlots.size();i++)if(cellSlots.get(i)==slot)cellSlots.set(i,0);
                // 孤儿只接管收尾，不再被新账号复用槽位时误恢复；草稿清除
                if(curF!=null){curF.orphanOnly=true;curF.savedDraft="";}
                Cell det=detached.get(slot);
                if(det!=null){det.orphanOnly=true;det.savedDraft="";}
                saveDraft(slot,"");
                persistCells();toast("已删除账号卡"+(active?"，进行中回复后台接管":""));buildGrid();})
            .setNegativeButton("取消",null).show();
    }
    // ---- 统一发送 ----
    void sendAll(){
        String text=unifiedInput.getText().toString().trim();
        if(text.isEmpty()){toast("先输入要发的话");return;}
        // 全部被拒/无账号时保留统一草稿；至少一个接受才清空
        if(sendNativeAll(text)>0)unifiedInput.setText("");
    }
    void injectSend(WebView web,String text){
        String js="(function(){var txt="+JSONObject.quote(text)+";"
            +"var el=document.querySelector('textarea')||document.querySelector('[contenteditable=\"true\"]');"
            +"if(!el)return 'no-input';el.focus();"
            +"if(el.tagName==='TEXTAREA'||el.tagName==='INPUT'){var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el),'value');"
            +"if(d&&d.set)d.set.call(el,txt);else el.value=txt;}"
            +"else{document.execCommand('selectAll',false,null);document.execCommand('insertText',false,txt);}"
            +"el.dispatchEvent(new Event('input',{bubbles:true}));"
            +"var btns=document.querySelectorAll('button');for(var i=btns.length-1;i>=0;i--){var b=btns[i];"
            +"var lab=(b.getAttribute('aria-label')||b.textContent||'').toLowerCase();"
            +"if(!b.disabled&&(lab.indexOf('send')>=0||lab.indexOf('发送')>=0)){b.click();return 'sent';}}"
            +"return 'filled-no-send-btn';})()";
        web.evaluateJavascript(js,v->{});
    }
    // 额度已移出叠话：首页成员卡显示，额度管理手动读取统一管理。
    void startTick(){
        if(tick==null){
            tick=new Runnable(){public void run(){
                if(!foreground)return;
                tickCount++;tickSeconds++;
                if(multiProfile&&cellCount>2&&lowMemory()&&!queueRunning){
                    cellCount=2;while(cellSlots.size()>2)cellSlots.remove(cellSlots.size()-1);
                    persistCells();refreshSeg();buildGrid();
                    setStatus("可用内存约 "+availMb()+"MB，已自动降为 2 个防进程退出。");}
                handler.postDelayed(this,1000);}};
        }
        handler.removeCallbacks(tick);
        if(foreground)handler.postDelayed(tick,1000);
    }
    void refreshCells(){ /* 叠话无额度格头/汇总，无需刷新额度 */ }
    // ---- 生命周期/内存 ----
    void destroyWebs(){
        for(Cell cell:cells)if(cell.web!=null){
            try{cell.web.stopLoading();cell.web.destroy();}catch(Exception ignored){}
            cell.web=null;}}
    @Override protected void onPause(){super.onPause();
        foreground=false;
        if(unifiedInput!=null)
            prefs().edit().putString("quad_unified_draft",
                unifiedInput.getText().toString()).apply();
        for(Cell cell:cells)if(cell.cellInput!=null&&cell.slot>0&&!cell.orphanOnly)
            saveDraft(cell.slot,cell.cellInput.getText().toString());
        if(tick!=null)handler.removeCallbacks(tick);
        if(nativePoll!=null)handler.removeCallbacks(nativePoll);
        try{CookieManager.getInstance().flush();}catch(Exception ignored){}
        for(Cell cell:cells)if(cell.web!=null)cell.web.onPause();}
    @Override protected void onResume(){super.onResume();
        foreground=true;
        boolean d=prefs().getBoolean("dark",false);
        if(d!=dark){dark=d;palette();String draft=unifiedInput!=null?unifiedInput.getText().toString():"";buildRoot();buildGrid();unifiedInput.setText(draft);}
        // 回到叠话立刻同步：回复流、历史、额度都不等下一轮；每格停在最新一条
        pollNative();
        for(Cell c:cells)scrollBottom(c);
        startTick();startNativePoll();
        for(Cell cell:cells)if(cell.web!=null)cell.web.onResume();}
    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);
        if(level>=TRIM_MEMORY_RUNNING_LOW&&multiProfile){
            // 释放非放大格 WebView，保留一格，其余点重试恢复
            for(Cell cell:cells){
                if(cell.web!=null&&expanded>=0&&cell.idx!=expanded){
                    try{cell.web.destroy();}catch(Exception ignored){}
                    cell.web=null;showCellError(cell,"内存紧张已释放这个账号网页，点重试恢复。");}}
            setStatus("内存紧张，已释放部分格子网页；可用内存约 "+availMb()+"MB。");
        }
    }
    @Override public void onConfigurationChanged(Configuration cfg){
        super.onConfigurationChanged(cfg);
        expanded=-1;buildGrid(); // 横竖屏重排格数列数
    }
    @Override protected void onDestroy(){
        if(tick!=null)handler.removeCallbacks(tick);
        if(nativePoll!=null)handler.removeCallbacks(nativePoll);
        handler.removeCallbacksAndMessages(null);
        destroyWebs();
        for(Cell cell:cells){if(cell.mediaViews!=null)cell.mediaViews.release();
            for(MediaViews mv:cell.historyMediaViews)mv.release();}
        for(Cell cell:detached.values()){if(cell.mediaViews!=null)cell.mediaViews.release();
            for(MediaViews mv:cell.historyMediaViews)mv.release();}
        super.onDestroy();}
    @Override public void onBackPressed(){
        if(queueRunning){queue.clear();queueRunning=false;
            setStatus("已取消依次处理。");toast("已取消");return;}
        if(expanded>=0){toggleExpand(expanded);return;}
        for(Cell cell:cells)if(cell.web!=null&&cell.web.canGoBack()&&cell.web.hasFocus()){
            cell.web.goBack();return;}
        super.onBackPressed();}
}
