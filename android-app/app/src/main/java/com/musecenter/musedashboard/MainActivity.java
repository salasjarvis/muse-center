package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.text.SimpleDateFormat;
import java.util.*;

public class MainActivity extends Activity {
    // palette
    boolean dark;
    int dlgTheme(){return dark?R.style.DialogDark:R.style.DialogLight;}
    int BG(){return UiTokens.surface(dark);}
    int CARD(){return UiTokens.surfaceContainerLow(dark);}
    int TEXT(){return UiTokens.onSurface(dark);}
    int SUB(){return UiTokens.onSurfaceVariant(dark);}
    int LINE(){return UiTokens.outlineVariant(dark);}
    int INPUT(){return UiTokens.surfaceContainerHigh(dark);}
    static final int VIOLET=UiTokens.PRIMARY, INDIGO=UiTokens.PRIMARY_DARK;
    static final int[] PALETTE=UiTokens.ACCENTS;
    static final String[] PLANS={"免费版","Power","Maximum"};
    JSONArray accounts=new JSONArray();
    String page="board", query="", sort="推荐优先", filter="全部"; boolean pageFx=false;
    LinearLayout root, body, nav, cardsBox;
    List<Long> updateQueue=new ArrayList<>();
    Handler handler=new Handler(Looper.getMainLooper());
    Runnable searchDebounce;
    Runnable ticker;
    boolean foreground=false, tickerRunning=false, suppressCardAnim=false;
    String lastPendingSig="";
    // 60秒定时只更新随时间变的文字（重置倒计时），不整页重建：保滚动、搜索焦点与输入
    interface TimeText{String get();}
    static class TimeBinding{TextView view;TimeText supplier;String scope;
        TimeBinding(TextView v,TimeText t,String sc){view=v;supplier=t;scope=sc;}}
    List<TimeBinding> timeBindings=new ArrayList<>();
    void bindTimeText(TextView v,TimeText t,String scope){
        timeBindings.add(new TimeBinding(v,t,scope));
    }
    void updateTimeTexts(){
        for(TimeBinding b:timeBindings){
            String now=b.supplier.get();
            if(now!=null&&!now.equals(b.view.getText().toString()))b.view.setText(now);
        }
        // 「待更新」筛选成员随时间变化时，只重填卡片区（搜索框不动、焦点不丢）
        if("board".equals(page)&&"待更新".equals(filter)){
            StringBuilder sb=new StringBuilder();
            for(JSONObject a:sorted())if(match(a))sb.append(a.optLong("id")).append(',');
            if(!sb.toString().equals(lastPendingSig)){
                lastPendingSig=sb.toString();
                suppressCardAnim=true;fillCards();suppressCardAnim=false;
            }
        }
    }
    void startTicker(){
        if(tickerRunning)return;tickerRunning=true;
        handler.postDelayed(ticker,60000);
    }
    void stopTicker(){
        tickerRunning=false;
        if(ticker!=null)handler.removeCallbacks(ticker);
    }

    int dp(float v){return Math.round(v*0.82f*getResources().getDisplayMetrics().density);}
    SharedPreferences prefs(){return getSharedPreferences("dashboard",MODE_PRIVATE);}

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        dark=prefs().getBoolean("dark",false);
        load();
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},7);
        String pg=getIntent()!=null?getIntent().getStringExtra("page"):null;
        if("stats".equals(pg)||"help".equals(pg)||"board".equals(pg))page=pg;
        buildShell();
        handleAction(getIntent());
        scheduleAlarms();
        ticker=new Runnable(){public void run(){
            if(!foreground){tickerRunning=false;return;}
            updateTimeTexts();
            handler.postDelayed(this,60000);} };
    }
    @Override protected void onNewIntent(Intent it){super.onNewIntent(it);setIntent(it);
        String pg=it!=null?it.getStringExtra("page"):null;
        if("stats".equals(pg)||"help".equals(pg)||"board".equals(pg)){page=pg;pageFx=true;render();}
        handleAction(it);}
    // 唯一「更多」在中心页整页；导出/导入账号从那里跳回本页调用原逻辑
    void handleAction(Intent it){
        String act=it!=null?it.getStringExtra("action"):null;
        if(act==null)return;
        it.removeExtra("action");
        if("export".equals(act))handler.post(()->exportJson());
        else if("import".equals(act))handler.post(()->importJson());
    }
    @Override protected void onResume(){super.onResume();
        foreground=true;
        boolean d=prefs().getBoolean("dark",false);
        if(d!=dark){dark=d;buildShell();}
        updateTimeTexts();startTicker();UpdateChecker.maybeCheck(this);}
    @Override protected void onPause(){foreground=false;stopTicker();super.onPause();}
    void openCenter(String section){Intent it=new Intent(this,CenterActivity.class);
        it.putExtra("section",section);
        it.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_SINGLE_TOP);startActivity(it);}
    @Override protected void onDestroy(){ stopTicker(); super.onDestroy(); }

    // ---------- data ----------
    void load(){
        String s=prefs().getString("accounts",null);
        if(s==null){
            accounts=new JSONArray();
            JSONObject a=new JSONObject();
            try{
                a.put("id",System.currentTimeMillis()); a.put("name","01 · 主号"); a.put("plan","免费版");
                a.put("used",0); a.put("reset",0L); a.put("extra",0); a.put("status","点卡片进入对话 · 点编辑填入你的额度");
                a.put("online",true); a.put("slot",1); a.put("pinned",true); a.put("history",new JSONArray());
            }catch(Exception e){}
            accounts.put(a); save(false);
        } else {
            try{accounts=new JSONArray(s);}catch(Exception e){accounts=new JSONArray();}
        }
        for(int i=0;i<accounts.length();i++){JSONObject a=accounts.optJSONObject(i);
            if(a!=null&&"Jarvis · 总指挥".equals(a.optString("name"))){
                try{a.put("name","Jarvis · 助理");
                    if(a.optString("status").contains("总指挥"))a.put("status","助理：验收项目、汇总结果并督促整改");
                }catch(Exception ignored){}}}
        // preset Jarvis 助理 card once (existing installs too)
        if(!prefs().getBoolean("jarvis_preset_done",false)){
            boolean has=false;
            for(int i=0;i<accounts.length();i++){JSONObject a=accounts.optJSONObject(i);if(a!=null&&a.optString("name").contains("Jarvis"))has=true;}
            if(!has){
                JSONObject j=new JSONObject();
                try{
                    j.put("id",System.currentTimeMillis()+1); j.put("name","Jarvis · 助理"); j.put("plan","免费版");
                    j.put("used",0); j.put("reset",0L); j.put("extra",0); j.put("status","助理：验收项目、汇总结果并督促整改");
                    j.put("online",false); j.put("slot",allocateSlot(j.optLong("id"))); j.put("pinned",true); j.put("history",new JSONArray());
                }catch(Exception e){}
                accounts.put(j);
            }
            prefs().edit().putBoolean("jarvis_preset_done",true).apply();
            save(false);
        }
        // 槽位账本迁移：现有卡片槽位按现状登记归属，之后删卡复用能被识别
        for(int i=0;i<accounts.length();i++){JSONObject a=accounts.optJSONObject(i);
            if(a!=null)SlotLedger.seedIfAbsent(this,a.optInt("slot",0),a.optLong("id"));}
    }
    void save(boolean alarms){
        prefs().edit().putString("accounts",accounts.toString()).apply();
        if(alarms) scheduleAlarms();
    }
    JSONObject byId(long id){ for(int i=0;i<accounts.length();i++){JSONObject a=accounts.optJSONObject(i); if(a!=null&&a.optLong("id")==id)return a;} return null; }
    int freeSlot(){
        // 优先从没用过的槽位，防新账号复用旧槽位继承旧登录（串号修复）
        Set<Integer> occupied=new HashSet<>();
        for(int i=0;i<accounts.length();i++){int s=accounts.optJSONObject(i).optInt("slot",0); if(s>=1&&s<=10)occupied.add(s);}
        return SlotOwnership.chooseSlot(occupied,SlotLedger.everUsed(this));
    }
    /** 给新账号分配槽位并记账本：复用旧槽位时归档旧本地记录，打开前弹确认清除。 */
    int allocateSlot(long accountId){
        int slot=freeSlot();
        if(slot>0){
            boolean reuse=SlotOwnership.isReuse(SlotLedger.everUsed(this),slot);
            if(reuse)SlotLedger.archiveLocalSlotFiles(this,slot);
            SlotLedger.allocate(this,slot,accountId,reuse);
        }
        return slot;
    }
    void addHistory(JSONObject a){
        try{
            JSONArray h=a.optJSONArray("history"); if(h==null)h=new JSONArray();
            JSONObject r=new JSONObject(); r.put("t",System.currentTimeMillis()); r.put("used",a.optInt("used")); r.put("extra",a.optDouble("extra"));
            h.put(r); while(h.length()>60)h.remove(0); a.put("history",h);
        }catch(Exception e){}
    }

    // ---------- shell ----------
    void buildShell(){
        root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setClipChildren(false); root.setClipToPadding(false);
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            UiTokens.pageGradient(dark));
        root.setBackground(g);
        root.addView(header());
        ScrollView sv=new ScrollView(this); sv.setFillViewport(true);
        body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16),dp(6),dp(16),dp(24));
        sv.addView(body);
        root.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        FrameLayout navWrap=new FrameLayout(this);
        navWrap.setPadding(dp(10),dp(4),dp(10),dp(10)); navWrap.setClipChildren(false); navWrap.setClipToPadding(false);
        nav=new LinearLayout(this); nav.setOrientation(LinearLayout.HORIZONTAL); nav.setBaselineAligned(false);
        // 苹果毛玻璃底栏：半透明主题底 + 细边 + 大圆角，与中心页一致
        nav.setBackground(bg(dark?UiTokens.NAV_SURFACE_DARK:UiTokens.NAV_SURFACE_LIGHT,26,UiTokens.chartGrid(dark))); nav.setElevation(dp(10));
        nav.setPadding(dp(6),dp(5),dp(6),dp(5)); nav.setGravity(Gravity.CENTER); nav.setClipChildren(false);
        navWrap.addView(nav,new FrameLayout.LayoutParams(-1,-2));
        root.addView(navWrap);
        setContentView(root);
        render();
    }
    View header(){
        LinearLayout h=new LinearLayout(this); h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(dp(18),dp(20),dp(18),dp(16));
        GradientDrawable hg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            UiTokens.headerGradient(dark));
        hg.setCornerRadii(new float[]{0,0,0,0,dp(26),dp(26),dp(26),dp(26)}); h.setBackground(hg); h.setElevation(dp(6));
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setBaselineAligned(false); row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles=new LinearLayout(this); titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(tv("Muse 中心",26,UiTokens.ON_PRIMARY,true));
        TextView sub=tv("老板点名优先 · 凤雏拆分安排 · 助理验收汇总",13,UiTokens.ON_HEADER_SUB,false); sub.setSingleLine(true); sub.setPadding(0,dp(4),0,0); titles.addView(sub);
        row.addView(titles,new LinearLayout.LayoutParams(0,-2,1));
        // 顶部不再放规则/深色重复入口：全 App 只有一个「更多」（底部），规则与深浅色都在更多整页里
        h.addView(row);
        return h;
    }
    void render(){ renderNav(); renderBody(); }
    void renderNav(){
        nav.removeAllViews();
        String[][] items={{"center","中心"},{"chat","聊天"},{"report","汇报"},{"quad","叠话"},{"replies","回复"},{"more","更多"}};
        for(String[] it:items){
            boolean sel="more".equals(it[0]); // 看板/统计/说明都归「更多」，底部高亮更多
            LinearLayout tile=new LinearLayout(this); tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER); tile.setPadding(0,dp(5),0,dp(5));
            NavIconView ic=new NavIconView(this,it[0]); ic.setIconColor(sel?VIOLET:SUB());
            TextView lb=tv(it[1],11,sel?VIOLET:SUB(),true); lb.setGravity(Gravity.CENTER); lb.setSingleLine(true);
            tile.addView(ic,new LinearLayout.LayoutParams(dp(40),dp(34))); tile.addView(lb); pressFx(tile);
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.RIPPLE_PRIMARY),
                bg(sel?(UiTokens.selectedContainer(dark)):UiTokens.TRANSPARENT,18,0),bg(UiTokens.MASK,18,0)));
            tile.setElevation(0);
            tile.setOnClickListener(v->{
                if("quad".equals(it[0])){ startActivity(new Intent(this,QuadActivity.class)); return; }
                if("replies".equals(it[0])){ startActivity(new Intent(this,RepliesActivity.class)); return; }
                openCenter(it[0]);
            });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(60),1);
            lp.setMargins(dp(3),0,dp(3),0); nav.addView(tile,lp);
        }
    }
    void renderBody(){
        timeBindings.clear();lastPendingSig="";
        body.removeAllViews();
        if(pageFx){pageFx=false; body.setAlpha(0f); body.setTranslationY(dp(14));
            body.animate().alpha(1f).translationY(0).setDuration(260).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();}
        else {body.setAlpha(1f); body.setTranslationY(0);}
        if("stats".equals(page)) renderStats();
        else if("help".equals(page)) renderHelp();
        else renderBoard();
    }

    // ---------- helpers ----------
    TextView tv(String s,float size,int color,boolean bold){
        TextView t=new TextView(this); t.setText(s); t.setTextSize(UiTokens.textSize(size)); t.setTextColor(color);
        t.setLineSpacing(0,1.12f); t.setIncludeFontPadding(false); if(bold)t.setTypeface(Typeface.DEFAULT_BOLD); return t;
    }
    GradientDrawable bg(int color,int radius,int stroke){
        GradientDrawable g=new GradientDrawable(); g.setColor(color); g.setCornerRadius(dp(UiTokens.radius(radius)));
        if(stroke!=0)g.setStroke(dp(1),stroke); return g;
    }
    Button pill(String s,int color,int tc){
        Button b=new Button(this); b.setText(s); b.setTextColor(tc); b.setTextSize(UiTokens.textSize(14f)); b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false); b.setSingleLine(true); b.setEllipsize(TextUtils.TruncateAt.END);
        b.setIncludeFontPadding(false); b.setGravity(Gravity.CENTER);
        GradientDrawable shape=bg(color,999,0);
        GradientDrawable mask=bg(UiTokens.ON_PRIMARY,999,0);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),shape,mask));
        b.setPadding(dp(12),0,dp(12),0); b.setMinWidth(0); b.setMinimumWidth(0);
        b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48)); b.setStateListAnimator(null); b.setElevation(0); pressFx(b); return b;
    }
    void pressFx(View v){
        v.setOnTouchListener((view,ev)->{
            if(ev.getAction()==MotionEvent.ACTION_DOWN)view.animate().scaleX(0.965f).scaleY(0.965f).setDuration(90).start();
            else if(ev.getAction()==MotionEvent.ACTION_UP||ev.getAction()==MotionEvent.ACTION_CANCEL)
                view.animate().scaleX(1f).scaleY(1f).setDuration(160).setInterpolator(new android.view.animation.OvershootInterpolator(1.6f)).start();
            return false;
        });
    }
    LinearLayout cardBox(){
        LinearLayout c=new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18),dp(16),dp(18),dp(16)); c.setBackground(bg(CARD(),24,LINE()));
        c.setElevation(dp(2)); if(Build.VERSION.SDK_INT>=28){c.setOutlineSpotShadowColor(dark?UiTokens.SHADOW:UiTokens.PRIMARY); c.setOutlineAmbientShadowColor(dark?UiTokens.SHADOW:UiTokens.PRIMARY_SOFT);}
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.bottomMargin=dp(12); c.setLayoutParams(lp);
        return c;
    }
    int levelColor(int used){ return used>=90?UiTokens.DANGER:used>=80?UiTokens.WARNING:used>=50?UiTokens.PRIMARY:UiTokens.TEAL; }
    String fmtExtra(double v){ if(v==Math.floor(v))return String.valueOf((long)v); return String.valueOf(Math.round(v*10)/10.0); }
    String countdown(long reset){
        if(reset<=0)return "未设置重置时间";
        long diff=reset-System.currentTimeMillis();
        if(diff<=0)return "已到重置时间 · 待更新";
        long m=diff/60000, h=m/60, d=h/24;
        if(d>0)return "剩 "+d+" 天 "+(h%24)+" 时";
        if(h>0)return "剩 "+h+" 时 "+(m%60)+" 分";
        return "剩 "+Math.max(1,m)+" 分钟";
    }
    String fmtReset(long reset){
        if(reset<=0)return "重置时间未设置";
        return "重置 "+new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA).format(new Date(reset))+" · "+countdown(reset);
    }

    List<JSONObject> sorted(){
        List<JSONObject> list=new ArrayList<>();
        for(int i=0;i<accounts.length();i++)list.add(accounts.optJSONObject(i));
        if("手动顺序".equals(sort))return list;
        Collections.sort(list,(a,b)->{
            boolean pa=a.optBoolean("pinned"), pb=b.optBoolean("pinned");
            if(pa!=pb)return pa?-1:1;
            if("重置最近".equals(sort)){
                long ra=a.optLong("reset"), rb=b.optLong("reset");
                if(ra<=0&&rb<=0)return 0; if(ra<=0)return 1; if(rb<=0)return -1;
                return Long.compare(ra,rb);
            }
            if("名称".equals(sort))return a.optString("name").compareTo(b.optString("name"));
            return Integer.compare(a.optInt("used"),b.optInt("used"));
        });
        return list;
    }
    boolean match(JSONObject a){
        if(!query.isEmpty()){
            String hay=(a.optString("name")+" "+a.optString("status")+" "+a.optString("plan")).toLowerCase();
            if(!hay.contains(query.toLowerCase()))return false;
        }
        int used=a.optInt("used");
        if("可用".equals(filter))return used<80;
        if("快满".equals(filter))return used>=80;
        if("待更新".equals(filter))return a.optLong("reset")>0&&a.optLong("reset")<=System.currentTimeMillis();
        return true;
    }

    // ---------- board ----------
    void renderBoard(){
        body.addView(summaryCard());
        Button addAcc=pill("＋ 添加账号",VIOLET,UiTokens.ON_PRIMARY); addAcc.setOnClickListener(v->showForm(null));
        LinearLayout.LayoutParams aalp=new LinearLayout.LayoutParams(-1,dp(54)); aalp.bottomMargin=dp(12); body.addView(addAcc,aalp);
        // search
        EditText search=new EditText(this);
        search.setHint("搜索账号、备注或套餐…"); search.setText(query);
        search.setTextColor(TEXT()); search.setHintTextColor(SUB()); search.setTextSize(UiTokens.textSize(15));
        search.setSingleLine(true); search.setPadding(dp(16),0,dp(16),0);
        search.setBackground(bg(INPUT(),16,LINE())); search.setGravity(Gravity.CENTER_VERTICAL);
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){
                String q=s.toString().trim();
                if(!q.equals(query)){query=q;
                    if(searchDebounce!=null)handler.removeCallbacks(searchDebounce);
                    searchDebounce=()->{ if("board".equals(page))renderBoardKeepSearch(); };
                    handler.postDelayed(searchDebounce,200);}
            }
            public void afterTextChanged(Editable s){}
        });
        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(-1,dp(54)); slp.bottomMargin=dp(10);
        body.addView(search,slp);
        // sort + filter chips
        body.addView(chipRow(new String[]{"推荐优先","重置最近","名称","手动顺序"},sort,v->{sort=v;renderBody();}));
        body.addView(chipRow(new String[]{"全部","可用","快满","待更新"},filter,v->{filter=v;renderBody();}));
        cardsBox=new LinearLayout(this); cardsBox.setOrientation(LinearLayout.VERTICAL);
        body.addView(cardsBox);
        fillCards();
        // export / import
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setBaselineAligned(false);
        Button exp=pill("导出账号列表",CARD(),TEXT()); exp.setOnClickListener(v->exportJson());
        Button imp=pill("导入账号列表",CARD(),TEXT()); imp.setOnClickListener(v->importJson());
        row.addView(exp,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams ilp=new LinearLayout.LayoutParams(0,dp(54),1); ilp.leftMargin=dp(8); row.addView(imp,ilp);
        body.addView(row);
        TextView note=tv("导出不含密码和登录态，只含卡片信息。最多 10 个账号可独立登录（10 个隔离槽位），第 11 个起只能记额度、不能在 App 内打开。",12.5f,SUB(),false);
        note.setPadding(dp(4),dp(10),dp(4),0); body.addView(note);
    }
    void renderBoardKeepSearch(){ suppressCardAnim=true;fillCards();suppressCardAnim=false; }
    JSONObject bestAccount(){
        JSONObject best=null;
        for(int i=0;i<accounts.length();i++){JSONObject a=accounts.optJSONObject(i);
            if(best==null||a.optInt("used")<best.optInt("used"))best=a;}
        return best;
    }
    void fillCards(){
        if(cardsBox==null)return;
        for(int i=timeBindings.size()-1;i>=0;i--)
            if("cards".equals(timeBindings.get(i).scope))timeBindings.remove(i);
        if("待更新".equals(filter)){
            StringBuilder sb=new StringBuilder();
            for(JSONObject a:sorted())if(match(a))sb.append(a.optLong("id")).append(',');
            lastPendingSig=sb.toString();
        }
        cardsBox.removeAllViews();
        JSONObject best=bestAccount();
        List<JSONObject> list=sorted(); int idx=0;
        for(JSONObject a:list){ if(match(a)) cardsBox.addView(accountCard(a,idx++,best!=null&&a.optLong("id")==best.optLong("id"))); }
        if(idx==0){
            LinearLayout e=cardBox(); e.setGravity(Gravity.CENTER_HORIZONTAL);
            TextView icon=tv("◔",44,VIOLET,true); icon.setGravity(Gravity.CENTER); e.addView(icon);
            e.addView(tv(accounts.length()==0?"还没有账号":"没有符合条件的账号",17,TEXT(),true));
            e.addView(tv(accounts.length()==0?"给每个 Muse 号建一张卡，点卡片就能进对应账号对话。":"换个关键词，或清除筛选看看。",14,SUB(),false));
            Button add=pill("＋ 添加账号",VIOLET,UiTokens.ON_PRIMARY);
            add.setOnClickListener(v->showForm(null));
            LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(-2,dp(54)); alp.topMargin=dp(10); e.addView(add,alp);
            cardsBox.addView(e);
        }
    }
    void updateAllGuidance(){
        List<JSONObject> list=new ArrayList<>();
        for(int i=0;i<accounts.length();i++){JSONObject a=accounts.optJSONObject(i);
            if(a.optInt("slot",0)>=1&&a.optInt("slot",0)<=10)list.add(a);}
        if(list.isEmpty()){toast("没有可独立登录的账号卡");return;}
        StringBuilder sb=new StringBuilder("逐个打开每个账号并自动读取额度：\n");
        for(int i=0;i<list.size();i++)sb.append(i+1).append(". ").append(list.get(i).optString("name")).append("\n");
        sb.append("\n每个账号打开后，请先进入「设置 → 使用情况」页面，App 会自动读取；保存后返回看板，会提示继续下一个。");
        new AlertDialog.Builder(this,dlgTheme()).setTitle("更新全部额度").setMessage(sb.toString())
            .setPositiveButton("开始第一个",(d,w)->{
                updateQueue.clear();
                for(int i=1;i<list.size();i++)updateQueue.add(list.get(i).optLong("id"));
                openAccount(list.get(0),true);
            }).setNegativeButton("取消",null).show();
    }
    interface ChipPick{void pick(String v);}
    View chipRow(String[] opts,String sel,ChipPick pick){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setBaselineAligned(false); row.setPadding(0,0,0,dp(10));
        for(int i=0;i<opts.length;i++){String o=opts[i];
            boolean s=o.equals(sel);
            Button b=pill(o,s?VIOLET:CARD(),s?UiTokens.ON_PRIMARY:SUB()); b.setTextSize(UiTokens.textSize(12));
            b.setOnClickListener(v->pick.pick(o));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(48),1); if(i>0)lp.leftMargin=dp(8); row.addView(b,lp);
        }
        return row;
    }
    View summaryCard(){
        LinearLayout c=new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16),dp(14),dp(16),dp(14));
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{UiTokens.HEADER_START,UiTokens.PRIMARY,UiTokens.PRIMARY_LIGHT});
        g.setCornerRadius(dp(20)); c.setBackground(g); c.setElevation(dp(7));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.bottomMargin=dp(12); c.setLayoutParams(lp);
        int n=accounts.length(); double sumUsedYi=0,sumTotalYi=0,extra=0; JSONObject best=null; long nearest=0;
        for(int i=0;i<n;i++){JSONObject a=accounts.optJSONObject(i); extra+=a.optDouble("extra");
            if(a.optInt("used",-1)>=0&&a.optDouble("weekly_yi",0)>0){
                sumUsedYi+=QuotaMath.usedYi(a.optInt("used"),a.optDouble("weekly_yi",0));
                sumTotalYi+=QuotaMath.totalYi(a.optDouble("weekly_yi",0),a.optDouble("extra",0));}
            if(best==null||QuotaMath.remainingYi(a.optInt("used",100),a.optDouble("weekly_yi",0),a.optDouble("extra",0))
                >QuotaMath.remainingYi(best.optInt("used",100),best.optDouble("weekly_yi",0),best.optDouble("extra",0)))best=a;
            long r=a.optLong("reset"); if(r>System.currentTimeMillis()&&(nearest==0||r<nearest))nearest=r;}
        c.addView(tv("账号总览",15,UiTokens.ON_HEADER_SUB,true));
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setBaselineAligned(false); row.setPadding(0,dp(8),0,0);
        row.addView(statCell(String.valueOf(n),"个账号"),new LinearLayout.LayoutParams(0,-2,1));
        row.addView(statCell(sumTotalYi>0?QuotaMath.num(sumUsedYi/sumTotalYi*100)+"%":"—","总额已用"),new LinearLayout.LayoutParams(0,-2,1));
        row.addView(statCell(fmtExtra(extra)+" 亿","额外词元"),new LinearLayout.LayoutParams(0,-2,1));
        c.addView(row);
        String rec=best==null?"先添加一个账号":"推荐先用："+best.optString("name")+"（"+QuotaMath.line(best.optInt("used",-1),best.optDouble("weekly_yi",0),best.optDouble("extra",0))+"）";
        TextView r=tv(rec,15,UiTokens.ON_PRIMARY,true); r.setPadding(0,dp(12),0,0); c.addView(r);
        TextView nearestTv=tv(nearest>0?"最近重置："+fmtReset(nearest):"最近重置：未设置",13.5f,UiTokens.ON_HEADER_SUB,false);
        c.addView(nearestTv);
        bindTimeText(nearestTv,()->{
            long nr=0;
            for(int i=0;i<accounts.length();i++){long rr=accounts.optJSONObject(i).optLong("reset");
                if(rr>System.currentTimeMillis()&&(nr==0||rr<nr))nr=rr;}
            return nr>0?"最近重置："+fmtReset(nr):"最近重置：未设置";
        },"body");
        if(best!=null){
            final JSONObject b=best;
            Button open=pill("打开推荐账号对话  →",UiTokens.HEADER_BUTTON_BG,INDIGO);
            open.setOnClickListener(v->openAccount(b,false));
            LinearLayout.LayoutParams olp=new LinearLayout.LayoutParams(-1,dp(54)); olp.topMargin=dp(12); c.addView(open,olp);
            Button updAll=pill("逐个更新全部额度",UiTokens.PRIMARY_DARK,UiTokens.ON_PRIMARY);
            updAll.setOnClickListener(v->updateAllGuidance());
            LinearLayout.LayoutParams ulp=new LinearLayout.LayoutParams(-1,dp(54)); ulp.topMargin=dp(8); c.addView(updAll,ulp);
        }
        return c;
    }
    View statCell(String v,String label){
        LinearLayout c=new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
        c.addView(tv(v,24,UiTokens.ON_PRIMARY,true)); c.addView(tv(label,12.5f,UiTokens.ON_HEADER_SUB,false)); return c;
    }

    View accountCard(JSONObject a,int animIdx){return accountCard(a,animIdx,false);}
    View accountCard(JSONObject a,int animIdx,boolean isBest){
        final long id=a.optLong("id");
        int used=Math.max(0,Math.min(100,a.optInt("used")));
        int totalPct=a.optDouble("weekly_yi",0)>0?(int)Math.round(QuotaMath.pct(used,a.optDouble("weekly_yi",0),a.optDouble("extra",0))):-1;
        int slot=a.optInt("slot",0);
        int accent=PALETTE[Math.abs((int)(id%PALETTE.length))];
        LinearLayout c=cardBox();
        if(isBest)c.setBackground(bg(CARD(),20,UiTokens.TEAL));
        // top row: badge + name/status + %
        LinearLayout top=new LinearLayout(this); top.setOrientation(LinearLayout.HORIZONTAL); top.setBaselineAligned(false); top.setGravity(Gravity.CENTER_VERTICAL);
        TextView badge=new TextView(this);
        badge.setText(slot>0?String.valueOf(slot):"·"); badge.setTextColor(UiTokens.ON_PRIMARY); badge.setTextSize(UiTokens.textSize(19));
        badge.setTypeface(Typeface.DEFAULT_BOLD); badge.setGravity(Gravity.CENTER);
        GradientDrawable bd=new GradientDrawable(); bd.setShape(GradientDrawable.OVAL); bd.setColor(accent);
        badge.setBackground(bd);
        badge.setIncludeFontPadding(false); top.addView(badge,new LinearLayout.LayoutParams(dp(54),dp(54)));
        LinearLayout mid=new LinearLayout(this); mid.setOrientation(LinearLayout.VERTICAL); mid.setPadding(dp(12),0,dp(8),0);
        String name=a.optString("name")+(a.optBoolean("pinned")?"  ★":"");
        mid.addView(tv(name,17.5f,TEXT(),true));
        String st=a.optString("status");
        mid.addView(tv(st.isEmpty()?"点卡片进入这个账号对话":st,13,SUB(),false));
        top.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
        TextView pct=tv(totalPct>=0?totalPct+"%":"—",30,levelColor(Math.max(0,totalPct)),true); top.addView(pct);
        c.addView(top);
        // chips row
        LinearLayout chips=new LinearLayout(this); chips.setOrientation(LinearLayout.HORIZONTAL); chips.setBaselineAligned(false); chips.setPadding(0,dp(10),0,0);
        if(isBest)chips.addView(miniChip("★ 推荐先用",UiTokens.successChip(dark),UiTokens.onSuccessChip(dark)));
        chips.addView(miniChip(a.optString("plan","免费版"),UiTokens.planChip(dark),UiTokens.onPlanChip(dark)));
        chips.addView(miniChip(slot>0?"独立会话槽位 "+slot:"无槽位 · 仅记额度",UiTokens.tealChip(dark),UiTokens.onTealChip(dark)));
        if(totalPct>=90)chips.addView(miniChip("⚠ 快满",UiTokens.dangerContainer(dark),UiTokens.onDangerContainer(dark)));
        else if(totalPct>=80)chips.addView(miniChip("接近上限",UiTokens.warningContainer(dark),UiTokens.onWarningContainer(dark)));
        c.addView(chips);
        // progress
        ProgressBarView bar=new ProgressBarView(this,Math.max(0,totalPct),levelColor(Math.max(0,totalPct)),UiTokens.progressTrack(dark));
        LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,dp(12)); blp.topMargin=dp(12); c.addView(bar,blp);
        // meta row
        LinearLayout meta=new LinearLayout(this); meta.setOrientation(LinearLayout.HORIZONTAL); meta.setBaselineAligned(false); meta.setPadding(0,dp(10),0,0);
        TextView left=tv(fmtReset(a.optLong("reset")),13,SUB(),false);
        bindTimeText(left,()->fmtReset(a.optLong("reset")),"cards");
        meta.addView(left,new LinearLayout.LayoutParams(0,-2,1));
        meta.addView(tv(QuotaMath.line(used,a.optDouble("weekly_yi",0),a.optDouble("extra")),12.5f,SUB(),true));
        c.addView(meta);
        String proxy=a.optString("proxy");
        c.addView(tv(proxy.isEmpty()?"代理：未设置（编辑里可填每号代理）":"代理："+proxy+"（打开账号时本槽位进程生效）",12,SUB(),false));
        String fp=a.optString("fp_lang")+" "+a.optString("fp_tz")+" "+a.optString("fp_screen");
        c.addView(tv("指纹档案："+(fp.trim().isEmpty()?"默认（编辑里可设 UA/语言/时区/屏幕）":fp.trim()),12,SUB(),false));
        c.addView(tv("额度：打开账号页读取或手动更新，不后台自动抓",11.5f,SUB(),false));
        // online toggle row
        LinearLayout onRow=new LinearLayout(this); onRow.setOrientation(LinearLayout.HORIZONTAL); onRow.setBaselineAligned(false); onRow.setGravity(Gravity.CENTER_VERTICAL); onRow.setPadding(0,dp(6),0,0);
        View dot=new View(this); GradientDrawable dd=new GradientDrawable(); dd.setShape(GradientDrawable.OVAL);
        dd.setColor(a.optBoolean("online",true)?UiTokens.SUCCESS:UiTokens.STATE_UNKNOWN); dot.setBackground(dd);
        onRow.addView(dot,new LinearLayout.LayoutParams(dp(12),dp(12)));
        if(a.optBoolean("online",true)){android.animation.ObjectAnimator pulse=android.animation.ObjectAnimator.ofPropertyValuesHolder(dot,
            android.animation.PropertyValuesHolder.ofFloat("scaleX",1f,1.45f),android.animation.PropertyValuesHolder.ofFloat("scaleY",1f,1.45f),
            android.animation.PropertyValuesHolder.ofFloat("alpha",1f,0.55f));
            pulse.setDuration(850); pulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE); pulse.start();}
        TextView onTxt=tv(a.optBoolean("online",true)?"  已登录（点此切换标记）":"  未登录（点此切换标记）",12.5f,SUB(),false);
        onRow.addView(onTxt);
        onRow.setOnClickListener(v->{ try{a.put("online",!a.optBoolean("online",true));}catch(Exception e){} save(false); renderBody(); });
        c.addView(onRow);
        // actions
        Button open=pill("打开对话  →",accent,UiTokens.ON_PRIMARY); open.setTextSize(UiTokens.textSize(16));
        open.setOnClickListener(v->openAccount(a,false));
        LinearLayout.LayoutParams olp=new LinearLayout.LayoutParams(-1,dp(54)); olp.topMargin=dp(12); c.addView(open,olp);
        LinearLayout acts=new LinearLayout(this); acts.setOrientation(LinearLayout.HORIZONTAL); acts.setBaselineAligned(false); acts.setPadding(0,dp(10),0,0);
        Button read=pill("读取额度",INPUT(),TEXT()); read.setOnClickListener(v->openAccount(a,true));
        Button upd=pill("更新",INPUT(),TEXT()); upd.setOnClickListener(v->quickUpdate(a));
        Button edit=pill("编辑",INPUT(),TEXT()); edit.setOnClickListener(v->showForm(a));
        acts.addView(read,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams a2=new LinearLayout.LayoutParams(0,dp(54),1); a2.leftMargin=dp(8); acts.addView(upd,a2);
        LinearLayout.LayoutParams a3=new LinearLayout.LayoutParams(0,dp(54),1); a3.leftMargin=dp(8); acts.addView(edit,a3);
        c.addView(acts);
        pressFx(c); c.setOnClickListener(v->openAccount(a,false));
        c.setOnLongClickListener(v->{cardMenu(a);return true;});
        // entrance animation（搜索/定时重填时抑制，避免闪烁跳动）
        if(!suppressCardAnim){
            c.setAlpha(0f); c.setTranslationY(dp(24));
            c.animate().alpha(1f).translationY(0).setDuration(380).setStartDelay(Math.min(animIdx,6)*70L).start();
        }
        return c;
    }
    TextView miniChip(String s,int bgc,int tc){
        TextView t=tv(s,12,tc,true); t.setGravity(Gravity.CENTER); t.setPadding(dp(10),0,dp(10),0); t.setBackground(bg(bgc,12,0));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(34)); lp.rightMargin=dp(8); t.setLayoutParams(lp); return t;
    }
    static class ProgressBarView extends View{
        final int used,color,track; float anim=0;
        ProgressBarView(Context ctx,int used,int color,int track){super(ctx);this.used=used;this.color=color;this.track=track;
            ValueAnimatorHolder.start(this);}
        protected void onDraw(Canvas cv){
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            float h=getHeight(), w=getWidth(), r=h/2;
            p.setColor(track); cv.drawRoundRect(0,0,w,h,r,r,p);
            float fw=Math.max(h,w*used/100f*anim);
            if(used>0){p.setColor(color); cv.drawRoundRect(0,0,Math.min(w,fw),h,r,r,p);
                if(anim<1f){p.setColor(UiTokens.OVERLAY_WHITE_40); float hx=Math.min(w,fw)-h*0.7f;
                    cv.drawRoundRect(Math.max(0,hx),h*0.18f,Math.min(w,fw),h*0.82f,r,r,p);}}
        }
    }
    static class ValueAnimatorHolder{
        static void start(final ProgressBarView v){
            android.animation.ValueAnimator va=android.animation.ValueAnimator.ofFloat(0f,1f);
            va.setDuration(650); va.setInterpolator(new android.view.animation.DecelerateInterpolator());
            va.addUpdateListener(an->{v.anim=(Float)an.getAnimatedValue(); v.invalidate();});
            va.start();
        }
    }

    void cardMenu(JSONObject a){
        String[] items={"打开对话","读取额度","更新额度","编辑","历史记录","复制卡片","上移","下移",a.optBoolean("pinned")?"取消置顶":"设为常用（置顶）","删除"};
        new AlertDialog.Builder(this,dlgTheme()).setTitle(a.optString("name")).setItems(items,(d,w)->{
            switch(w){
                case 0: openAccount(a,false); break;
                case 1: openAccount(a,true); break;
                case 2: quickUpdate(a); break;
                case 3: showForm(a); break;
                case 4: showHistory(a); break;
                case 5: copyCard(a); break;
                case 6: moveCard(a,-1); break;
                case 7: moveCard(a,1); break;
                case 8: try{a.put("pinned",!a.optBoolean("pinned"));}catch(Exception e){} save(false); renderBody(); break;
                case 9: confirmDelete(a); break;
            }
        }).show();
    }
    void moveCard(JSONObject a,int dir){
        int idx=-1;
        for(int i=0;i<accounts.length();i++)if(accounts.optJSONObject(i).optLong("id")==a.optLong("id"))idx=i;
        int to=idx+dir;
        if(idx<0||to<0||to>=accounts.length()){toast(dir<0?"已经是第一张":"已经是最后一张");return;}
        try{
            JSONObject other=accounts.optJSONObject(to);
            accounts.put(to,a); accounts.put(idx,other);
        }catch(Exception e){}
        sort="手动顺序"; save(false); renderBody(); toast("已"+(dir<0?"上移":"下移")+"，排序切到手动顺序");
    }
    void copyCard(JSONObject a){
        try{
            JSONObject c=new JSONObject(a.toString());
            c.put("id",System.currentTimeMillis()+new Random().nextInt(1000));
            c.put("name",a.optString("name")+" 副本"); c.put("slot",allocateSlot(c.optLong("id"))); c.put("pinned",false);
            c.put("history",new JSONArray());
            c.remove("used");c.remove("extra");c.remove("reset");
            c.remove("quota_run_ok");c.remove("quota_source");c.remove("quota_error");
            c.remove("quota_ts");c.remove("quota_topup_raw");
            accounts.put(c); save(true); renderBody();
            toast(c.optInt("slot")>0?"已复制，分配槽位 "+c.optInt("slot"):"已复制（槽位已满，仅记额度）");
        }catch(Exception e){toast("复制失败");}
    }
    void confirmDelete(JSONObject a){
        new AlertDialog.Builder(this,dlgTheme()).setTitle("删除账号卡？")
            .setMessage("删除「"+a.optString("name")+"」的卡片和历史记录。槽位网页登录先保留在账本里；以后新账号复用这个槽位时，打开前会先弹确认清除旧登录，不会直接串号。")
            .setPositiveButton("删除",(d,w)->{
                JSONArray n=new JSONArray();
                for(int i=0;i<accounts.length();i++){JSONObject x=accounts.optJSONObject(i); if(x!=null&&x.optLong("id")!=a.optLong("id"))n.put(x);}
                accounts=n; save(true); renderBody();
            }).setNegativeButton("取消",null).show();
    }
    void showHistory(JSONObject a){
        JSONArray h=a.optJSONArray("history");
        StringBuilder sb=new StringBuilder();
        if(h==null||h.length()==0)sb.append("还没有记录。每次保存额度（编辑/更新/读取保存）都会记一条。");
        else{
            long weekAgo=System.currentTimeMillis()-7L*24*3600*1000;
            Integer first=null,last=null;
            for(int i=0;i<h.length();i++){JSONObject r=h.optJSONObject(i);
                if(r.optLong("t")>=weekAgo){ if(first==null)first=r.optInt("used"); last=r.optInt("used"); } }
            if(first!=null&&last!=null)sb.append("近 7 天已用变化：").append(first).append("% → ").append(last).append("%\n\n");
            SimpleDateFormat f=new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA);
            for(int i=h.length()-1;i>=0&&i>=h.length()-20;i--){JSONObject r=h.optJSONObject(i);
                sb.append(f.format(new Date(r.optLong("t")))).append("  已用 ").append(r.optInt("used"))
                  .append("% · 词元 ").append(fmtExtra(r.optDouble("extra"))).append(" 亿\n");}
        }
        new AlertDialog.Builder(this,dlgTheme()).setTitle(a.optString("name")+" · 历史").setMessage(sb.toString())
            .setPositiveButton("知道了",null).show();
    }

    // ---------- open account ----------
    long lastOpenMs=0; int lastOpenSlot=0;
    void openAccount(JSONObject a,boolean autoRead){
        int slot=a.optInt("slot",0);
        if(!OpenGuard.validSlot(slot)){
            new AlertDialog.Builder(this,dlgTheme()).setTitle("没有可用槽位")
                .setMessage("独立登录槽位最多 10 个，已经用满。这张卡可以继续记额度；要在这个 App 里打开它，需要先删除一张占槽位的卡，或在浏览器里打开 muse.ai。")
                .setPositiveButton("知道了",null)
                .setNeutralButton("浏览器打开 muse.ai",(d,w)->{try{startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse("https://muse.ai/")));}catch(Exception ignored){}}).show();
            return;
        }
        // v2.9.39：点开必须立刻有可见反应，失败必须明说原因，绝不静默无反应。
        // 同槽位连点防抖（防叠两个槽位页）；组件名直拼 manifest 声明，不依赖类引用。
        long now=System.currentTimeMillis();
        if(!OpenGuard.shouldOpen(lastOpenMs,lastOpenSlot,now,slot))return;
        lastOpenMs=now; lastOpenSlot=slot;
        toast("正在打开「"+a.optString("name")+"」（槽位"+slot+"）…");
        Intent it=new Intent();
        it.setClassName(getPackageName(),OpenGuard.classNameForSlot(slot));
        it.putExtra("accountId",a.optLong("id")); it.putExtra("name",a.optString("name"));
        it.putExtra("autoRead",autoRead); it.putExtra("proxy",a.optString("proxy"));
        it.putExtra("fpUa",a.optString("fp_ua")); it.putExtra("fpLang",a.optString("fp_lang"));
        try{
            startActivityForResult(it,42);
        }catch(Throwable e){
            lastOpenMs=0; lastOpenSlot=0;
            new AlertDialog.Builder(this,dlgTheme()).setTitle("打开对话失败")
                .setMessage("「"+a.optString("name")+"」（槽位"+slot+"）没打开成功："
                    +e.getClass().getSimpleName()+" "+String.valueOf(e.getMessage())
                    +"\n\n账号数据和登录态都保留着，不用卸载。点重试再开一次，或先用浏览器打开。")
                .setPositiveButton("重试",(d,w)->openAccount(a,autoRead))
                .setNeutralButton("浏览器打开 muse.ai",(d,w)->{try{startActivity(new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://muse.ai/")));}catch(Exception ignored){}})
                .setNegativeButton("取消",null).show();
        }
    }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req==42&&data!=null){
            JSONObject a=byId(data.getLongExtra("accountId",-1));
            if(a!=null&&(data.hasExtra("used")||data.hasExtra("extra")||data.hasExtra("reset"))){
                try{
                    if(data.hasExtra("used"))a.put("used",data.getIntExtra("used",a.optInt("used")));
                    if(data.hasExtra("extra"))a.put("extra",data.getDoubleExtra("extra",a.optDouble("extra")));
                    if(data.hasExtra("weeklyYi"))a.put("weekly_yi",data.getDoubleExtra("weeklyYi",0));
                    a.put("quota_source",data.getStringExtra("quotaSource")==null?"page":data.getStringExtra("quotaSource"));
                    a.put("quota_run_ok",true);a.put("quota_ts",System.currentTimeMillis());
                    if(data.hasExtra("reset")&&data.getLongExtra("reset",0)>0)a.put("reset",data.getLongExtra("reset",0));
                    a.put("online",true); addHistory(a); QuotaStore.record(this,a.optLong("id"),a.optString("name"),a.optInt("used",-1),a.has("extra")?a.optDouble("extra",-1):-1,false);
                }catch(Exception e){}
                save(true); toast("额度已保存到「"+a.optString("name")+"」");
            } else if(a!=null){
                try{a.put("online",true);}catch(Exception e){} save(false);
            }
            renderBody();
            if(!updateQueue.isEmpty()){
                long nextId=updateQueue.remove(0);
                JSONObject next=byId(nextId);
                if(next!=null){
                    new AlertDialog.Builder(this,dlgTheme()).setTitle("继续更新下一个？")
                        .setMessage("下一个：「"+next.optString("name")+"」（还剩 "+(updateQueue.size()+1)+" 个）")
                        .setPositiveButton("打开并读取",(d,w)->openAccount(next,true))
                        .setNegativeButton("停下",(d,w)->updateQueue.clear()).show();
                }
            }
        }
    }

    // ---------- forms ----------
    EditText field(String hint,String val,int inputType){
        EditText e=new EditText(this); e.setHint(hint); e.setText(val);
        e.setTextColor(TEXT()); e.setHintTextColor(SUB()); e.setTextSize(UiTokens.textSize(15.5f));
        e.setPadding(dp(14),dp(10),dp(14),dp(10)); e.setBackground(bg(INPUT(),16,LINE())); e.setMinHeight(dp(54)); e.setGravity(Gravity.CENTER_VERTICAL); e.setIncludeFontPadding(false);
        e.setInputType(inputType);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2); lp.bottomMargin=dp(10); e.setLayoutParams(lp);
        return e;
    }
    TextView label(String s){TextView t=tv(s,13.5f,SUB(),true); t.setPadding(dp(2),dp(6),0,dp(4)); return t;}
    long parseReset(String s){
        s=s.trim(); if(s.isEmpty())return 0;
        SimpleDateFormat f=new SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.CHINA); f.setLenient(false);
        try{return f.parse(s).getTime();}catch(Exception e){return -1;}
    }
    String resetText(long r){ return r>0?new SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.CHINA).format(new Date(r)):""; }

    void showForm(JSONObject existing){
        final boolean isNew=existing==null;
        LinearLayout form=new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(20),dp(8),dp(20),dp(4));
        form.addView(label("账号名称"));
        EditText name=field("如 01 · 主号",isNew?"":existing.optString("name"),InputType.TYPE_CLASS_TEXT); form.addView(name);
        form.addView(label("套餐"));
        Spinner plan=new Spinner(this);
        ArrayAdapter<String> ad=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,PLANS);
        plan.setAdapter(ad);
        if(!isNew){int i=Arrays.asList(PLANS).indexOf(existing.optString("plan","免费版")); plan.setSelection(Math.max(0,i));}
        plan.setBackground(bg(INPUT(),16,LINE())); plan.setPadding(dp(10),0,dp(10),0);
        LinearLayout.LayoutParams plp=new LinearLayout.LayoutParams(-1,dp(54)); plp.bottomMargin=dp(6); form.addView(plan,plp);
        final int[] usedVal={isNew?0:existing.optInt("used")};
        TextView usedLabel=label("已用额度："+usedVal[0]+"%"); form.addView(usedLabel);
        SeekBar seek=new SeekBar(this); seek.setMax(100); seek.setProgress(usedVal[0]);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean u){usedVal[0]=p;usedLabel.setText("已用额度："+p+"%");}
            public void onStartTrackingTouch(SeekBar s){} public void onStopTrackingTouch(SeekBar s){}
        });
        form.addView(seek);
        form.addView(label("重置时间（yyyy-MM-dd HH:mm，可空）"));
        EditText reset=field("如 2026-12-24 22:01",isNew?"":resetText(existing.optLong("reset")),InputType.TYPE_CLASS_TEXT); form.addView(reset);
        form.addView(label("额外词元（亿）"));
        EditText extra=field("如 40",isNew?"0":fmtExtra(existing.optDouble("extra")),
            InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL); form.addView(extra);
        form.addView(label("每号代理（可空，如 http://127.0.0.1:7890）"));
        EditText proxy=field("仅本机记录，WebView 代理待验证",isNew?"":existing.optString("proxy"),InputType.TYPE_CLASS_TEXT); form.addView(proxy);
        form.addView(tv("每槽位独立进程，打开账号时用 ProxyController 按进程设置代理，互不影响；支持 http:// 与 socks5://。系统不支持时标题下明示未生效。",12,SUB(),false));
        form.addView(label("指纹档案 · UA 预设（可空=默认；填完整 UA 字符串）"));
        EditText fpUa=field("如 Mozilla/5.0 (Linux; Android 14; Pixel 8) ...",isNew?"":existing.optString("fp_ua"),InputType.TYPE_CLASS_TEXT); form.addView(fpUa);
        form.addView(label("指纹档案 · 语言（如 zh-CN / en-US，打开时应用）"));
        EditText fpLang=field("zh-CN",isNew?"":existing.optString("fp_lang"),InputType.TYPE_CLASS_TEXT); form.addView(fpLang);
        form.addView(label("指纹档案 · 时区 / 屏幕预设（仅记录，系统限制不能真改）"));
        EditText fpTz=field("时区如 Asia/Shanghai",isNew?"":existing.optString("fp_tz"),InputType.TYPE_CLASS_TEXT); form.addView(fpTz);
        EditText fpScreen=field("屏幕如 1080x2400",isNew?"":existing.optString("fp_screen"),InputType.TYPE_CLASS_TEXT); form.addView(fpScreen);
        form.addView(tv("UA 与语言打开账号时真应用；时区/屏幕安卓 WebView 不能按账号真改，只记录档案不假装。不做 canvas 噪声等深度伪装，避免触发风控。",12,SUB(),false));
        form.addView(label("状态备注"));
        EditText status=field("如 监听中 · 自检对齐",isNew?"":existing.optString("status"),InputType.TYPE_CLASS_TEXT); form.addView(status);
        CheckBox online=new CheckBox(this); online.setText("标记为已登录"); online.setTextColor(TEXT());
        online.setChecked(!isNew&&existing.optBoolean("online",true)); online.setMinHeight(dp(54)); online.setGravity(Gravity.CENTER_VERTICAL); form.addView(online);
        if(!isNew)form.addView(tv("独立会话槽位："+(existing.optInt("slot",0)>0?existing.optInt("slot",0):"无（槽位已满）"),13,SUB(),false));
        if(!isNew&&existing.optInt("slot",0)>0){
            Button clearSlot=pill("清除此槽位登录（打开时确认清除）",INPUT(),TEXT());
            clearSlot.setOnClickListener(v->{
                SlotLedger.requestClear(this,existing.optInt("slot",0),existing.optLong("id"));
                toast("已标记：下次打开这个账号时先确认清除旧登录");
            });
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-1,dp(54));clp.topMargin=dp(8);
            form.addView(clearSlot,clp);
        }
        ScrollView sv=new ScrollView(this); sv.addView(form);
        AlertDialog.Builder b=new AlertDialog.Builder(this,dlgTheme())
            .setTitle(isNew?"添加账号":"编辑账号").setView(sv)
            .setPositiveButton("保存",null).setNegativeButton("取消",null);
        if(!isNew)b.setNeutralButton("删除",(d,w)->confirmDelete(existing));
        AlertDialog dlg=b.create(); dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String nm=name.getText().toString().trim();
            if(nm.isEmpty()){toast("请填账号名称");return;}
            long rs=parseReset(reset.getText().toString());
            if(rs<0){toast("重置时间格式不对，要 yyyy-MM-dd HH:mm");return;}
            double ex; try{ex=Double.parseDouble(extra.getText().toString().trim());}catch(Exception e){toast("额外词元要填数字");return;}
            if(ex<0){toast("额外词元不能为负");return;}
            try{
                JSONObject a=isNew?new JSONObject():existing;
                if(isNew){a.put("id",System.currentTimeMillis()); a.put("slot",allocateSlot(a.optLong("id"))); a.put("pinned",false); a.put("history",new JSONArray());}
                a.put("name",nm); a.put("plan",PLANS[plan.getSelectedItemPosition()]);
                a.put("used",usedVal[0]); a.put("reset",rs); a.put("extra",ex);
                a.put("proxy",proxy.getText().toString().trim());
                a.put("fp_ua",fpUa.getText().toString().trim()); a.put("fp_lang",fpLang.getText().toString().trim());
                a.put("fp_tz",fpTz.getText().toString().trim()); a.put("fp_screen",fpScreen.getText().toString().trim()); a.put("status",status.getText().toString().trim()); a.put("online",online.isChecked());
                addHistory(a);
                if(isNew)accounts.put(a);
            }catch(Exception e){}
            save(true); dlg.dismiss(); page="board"; render();
            if(usedVal[0]>=90)toast("已保存。注意：这个账号已用 "+usedVal[0]+"%，快满了");
        });
    }
    void quickUpdate(JSONObject a){
        LinearLayout form=new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(20),dp(8),dp(20),dp(4));
        final int[] usedVal={a.optInt("used")};
        TextView usedLabel=label("已用额度："+usedVal[0]+"%"); form.addView(usedLabel);
        SeekBar seek=new SeekBar(this); seek.setMax(100); seek.setProgress(usedVal[0]);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar s,int p,boolean u){usedVal[0]=p;usedLabel.setText("已用额度："+p+"%");}
            public void onStartTrackingTouch(SeekBar s){} public void onStopTrackingTouch(SeekBar s){}
        });
        form.addView(seek);
        form.addView(label("额外词元（亿）"));
        EditText extra=field("如 40",fmtExtra(a.optDouble("extra")),InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL); form.addView(extra);
        form.addView(label("重置时间（yyyy-MM-dd HH:mm，可空）"));
        EditText reset=field("如 2026-12-24 22:01",resetText(a.optLong("reset")),InputType.TYPE_CLASS_TEXT); form.addView(reset);
        AlertDialog dlg=new AlertDialog.Builder(this,dlgTheme()).setTitle("更新 · "+a.optString("name")).setView(form)
            .setPositiveButton("保存",null).setNegativeButton("取消",null).create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            long rs=parseReset(reset.getText().toString());
            if(rs<0){toast("重置时间格式不对");return;}
            double ex; try{ex=Double.parseDouble(extra.getText().toString().trim());}catch(Exception e){toast("额外词元要填数字");return;}
            try{a.put("used",usedVal[0]); a.put("extra",ex); a.put("reset",rs); addHistory(a);}catch(Exception e){}
            save(true); dlg.dismiss(); renderBody();
        });
    }

    // ---------- stats ----------
    void renderStats(){
        body.addView(summaryCard());
        LinearLayout c=cardBox();
        {TextView _t=tv("各账号已用额度",17,TEXT(),true);_t.setPadding(0,0,0,dp(8));c.addView(_t);}
        List<JSONObject> list=sorted();
        if(list.isEmpty())c.addView(tv("还没有账号。",14,SUB(),false));
        for(JSONObject a:list){
            int used=a.optInt("used");
            int totalPct=a.optDouble("weekly_yi",0)>0?(int)Math.round(QuotaMath.pct(used,a.optDouble("weekly_yi",0),a.optDouble("extra",0))):-1;
            LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL); row.setBaselineAligned(false); row.setPadding(0,dp(12),0,0);
            row.addView(tv(a.optString("name"),14.5f,TEXT(),true),new LinearLayout.LayoutParams(0,-2,1));
            row.addView(tv(totalPct>=0?totalPct+"%":"—",15,levelColor(Math.max(0,totalPct)),true));
            c.addView(row);
            ProgressBarView bar=new ProgressBarView(this,Math.max(0,totalPct),levelColor(Math.max(0,totalPct)),UiTokens.progressTrack(dark));
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,dp(10)); blp.topMargin=dp(6); c.addView(bar,blp);
            TextView resetTv=tv(fmtReset(a.optLong("reset"))+" · 词元 "+fmtExtra(a.optDouble("extra"))+" 亿",12.5f,SUB(),false);
            bindTimeText(resetTv,()->fmtReset(a.optLong("reset"))+" · 词元 "+fmtExtra(a.optDouble("extra"))+" 亿","body");
            c.addView(resetTv);
        }
        body.addView(c);
        LinearLayout c2=cardBox();
        {TextView _t=tv("怎么选账号",17,TEXT(),true);_t.setPadding(0,0,0,dp(8));c2.addView(_t);}
        c2.addView(tv("百分比按总额（周额度+赠送额度）算，优先用剩余具体额度最多的；快到重置时间的账号可以先放着等重置。",14.5f,SUB(),false));
        body.addView(c2);
    }

    // ---------- help ----------
    void renderHelp(){
        String[][] secs={
            {"怎么用","点任意卡片或「打开对话」，进入这个账号自己的 Muse 会话，可以直接聊天、发图片、发语音。返回看板后换一张卡，就是另一个账号，不会把前一个挤下线。"},
            {"独立登录是怎么实现的","App 内置 10 个隔离槽位，每个槽位是独立进程 + 独立网页数据目录，Cookie 和本地存储互不共享。所以最多 10 个账号能在 App 内同时保持登录；第 11 个起的卡只能记录额度，打开时会明确提示没有槽位。删除卡片会释放槽位，新账号复用该槽位时可能看到旧登录，在页面里退出即可。"},
            {"读取额度","在账号页面里打开「设置 → 使用情况」，再点顶部「读取额度」，App 会读取当前页面文字，解析已用百分比、重置日期和额外词元，确认后保存到卡片。页面改版或不在用量页时可能解析不到，那时会明确提示，手动点卡片「更新」填写即可。"},
            {"提醒","填了重置时间后，到点会发一条本地通知提醒你额度已重置。已用达到 90% 的卡片会显示红色「快满」标记。"},
            {"数据与隐私","账号卡片、额度、历史记录只存在这台手机上。App 不保存你的密码，登录是在 muse.ai 页面里完成的。导出列表不含密码和登录态。"},
            {"中心与底部导航","底部是中心/聊天/汇报/叠话/回复/更多，全 App 只有一个「更多」。项目需求在更多→项目拆分交凤雏安排；老板直接点名优先。助理只验收汇总，潘凤测试检验。"+DecisionChain.ASSISTANT_ACTIVE_REPLY+""},
            {"项目任务模式","更多→项目任务（中心页也有入口）：项目内任务逐级流转拆分→执行→测试→整改→复测→助理验收→批准完成，驳回退回整改并写原因，每阶段负责人、状态、汇报对象都写在卡片上。分工链：老板拍板、凤雏拆分盯节点、卧龙定方案、颜良/文丑执行、潘凤测试复测、助理验收批准/驳回。逐级汇报技术组→卧龙→凤雏→助理→老板，不能越级；潘凤直属凤雏和助理、结论直报凤雏/助理，老板点名优先。软件不能跳过潘凤：技术执行完成→潘凤测试验证→问题清单退技术部整改→潘凤复测通过→助理验收批准/驳回。潘凤职责：验证测试绝对认真、不作假、实事求是，真测真验、证据说话，未验证明说未验证，问题清单具体可复现，不放水、不冒充通过。项目内代码、文件、输出结果对项目成员共享可见，可查看、引用、论证、改进；只限项目成员，不外泄令牌、密码和隐私；重要成果整理进汇报结果。批准/驳回先发群通知下一负责人，发送成功才流转并记记录。拍板链：颜良/文丑→卧龙拍板、卧龙→凤雏拍板、凤雏→助理拍板、助理→老板拍板；潘凤不归技术部管，直属凤雏（项目经理）和助理；测试结论报凤雏和助理，问题清单发技术部整改，复测结论报凤雏/助理，助理验收批准/驳回；技术部不能干预潘凤结论。潘凤复测结论先报凤雏+助理，两人同时同意才进入汇报结果报老板；任一不同意退回整改/复测并写原因。潘凤是验证技术组产出问题的最关键一环节，严防死守：技术组产出未经潘凤验证不得进入验收/汇报；潘凤严查功能、逻辑、边界、真机/模拟区别、未验证项，问题不过关一律退回，不放水。每一级上级有权拍板自己下级事项，但必须严格审核证据/风险/结果，不能敷衍放行；超出权限或重大事项继续向上；老板只负责拍板助理提交的事项（重大/最终）。项目任务卡与汇报待拍板卡都显示拍板层级、当前拍板人和审核要求，批准/驳回记录保留拍板人。"},
            {"版本","Muse中心 "+BuildVersion.LABEL+"：中心页 Muse大厦改3D立体剖面大楼（侧立面/屋顶面/楼板厚度/室内地面透视/3D办公桌/玻璃反光，管理层/项目层/技术组/测试组/总群大厅分层工位，成员忙碌暖光打字、在线绿点、官方青色链路、离线暗屋Zzz实时联动，点工位看状态任务；名牌最后绘制宽度封顶字号自适应、楼层名写楼板横带，名字组名互不遮挡）；分组群聊成员显示（总聊天/技术组/测试组置顶隔离、每组人数与成员名字角色、聊天页成员条点开看在线状态、@只选本组、分组不可删）；总分工入口修复（服务器字段为准清本地误记、不进空普通项目、总分工分区按钮、空项目默认落总聊天、总聊天新消息分类条红标+角标）；滑动流畅优化（轮询分频错峰、隐藏页不渲染、聊天/汇报/文件限窗、汇报后台组装、媒体进屏才加载、签名哈希化）；总分工会话与模式强绑定不串普通、回复头按服务器字段真实挂钩任务；中心/聊天/讨论/汇报/叠话/更多。总聊天置顶、项目聊天分离；汇报层层上报（颜良/文丑→卧龙→凤雏→助理→老板，红字只助理提交老板，下层待确认/待补理由不堆老板，批准记录标已批准（本层），结构化上报待上级处理、10分钟未批升级助理，我的待处理队列只助理提交）；文件/链接逐类预览播放打开下载复制；项目任务阶段拆分→执行→潘凤测试→整改→复测→助理验收→批准完成，带进度/节点/负责人/超时红标/绩效入口。只用电脑服务器（已删 Cloudflare 线路选择/限额看板/令牌入口；下载直链除外先保留、仍走二号直链，不影响运行线路；语音走电脑服务器队列待迁移）。最新消息在最下面。"},
            {"网页版区别","配套网页版界面和数据模型一致，数据存在浏览器本地；但网页无法隔离多个 Muse 登录，点「打开」只会打开浏览器当前登录的那个账号。"},
        };
        for(String[] s:secs){
            LinearLayout c=cardBox();
            {TextView _t=tv(s[0],17,TEXT(),true);_t.setPadding(0,0,0,dp(8));c.addView(_t);}
            TextView t=tv(s[1],14.5f,SUB(),false); t.setPadding(0,dp(6),0,0); c.addView(t);
            body.addView(c);
        }
    }

    // ---------- export / import ----------
    void exportJson(){
        try{
            JSONArray out=new JSONArray();
            for(int i=0;i<accounts.length();i++){JSONObject a=accounts.optJSONObject(i); JSONObject o=new JSONObject();
                o.put("name",a.optString("name")); o.put("plan",a.optString("plan")); o.put("used",a.optInt("used"));
                o.put("reset",a.optLong("reset")); o.put("extra",a.optDouble("extra")); o.put("status",a.optString("status"));
                o.put("pinned",a.optBoolean("pinned")); out.put(o);}
            final String json=out.toString(2);
            new AlertDialog.Builder(this,dlgTheme()).setTitle("导出账号列表")
                .setMessage("共 "+out.length()+" 张卡，不含密码和登录态。")
                .setPositiveButton("复制到剪贴板",(d,w)->{
                    android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText("muse-dashboard",json)); toast("已复制");
                })
                .setNeutralButton("分享",(d,w)->{
                    Intent it=new Intent(Intent.ACTION_SEND); it.setType("text/plain"); it.putExtra(Intent.EXTRA_TEXT,json);
                    startActivity(Intent.createChooser(it,"分享账号列表"));
                })
                .setNegativeButton("取消",null).show();
        }catch(Exception e){toast("导出失败");}
    }
    void importJson(){
        EditText e=field("把导出的 JSON 粘贴到这里","",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        e.setMinLines(6);
        LinearLayout wrap=new LinearLayout(this); wrap.setPadding(dp(20),dp(8),dp(20),0); wrap.addView(e);
        AlertDialog dlg=new AlertDialog.Builder(this,dlgTheme()).setTitle("导入账号列表").setView(wrap)
            .setMessage("导入的卡会追加到看板，并自动分配空闲槽位。")
            .setPositiveButton("导入",null).setNegativeButton("取消",null).create();
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try{
                JSONArray in=new JSONArray(e.getText().toString().trim());
                int added=0;
                for(int i=0;i<in.length();i++){JSONObject o=in.optJSONObject(i); if(o==null)continue;
                    JSONObject a=new JSONObject();
                    a.put("id",System.currentTimeMillis()+i*17+new Random().nextInt(10000)); a.put("name",o.optString("name","未命名账号"));
                    a.put("plan",o.optString("plan","免费版")); a.put("used",Math.max(0,Math.min(100,o.optInt("used"))));
                    a.put("reset",o.optLong("reset")); a.put("extra",o.optDouble("extra"));
                    a.put("status",o.optString("status")); a.put("online",false);
                    a.put("pinned",o.optBoolean("pinned")); a.put("slot",allocateSlot(a.optLong("id"))); a.put("history",new JSONArray());
                    accounts.put(a); added++;
                }
                save(true); dlg.dismiss(); renderBody(); toast("已导入 "+added+" 张卡");
            }catch(Exception ex){toast("导入失败：JSON 格式不对");}
        });
    }

    // ---------- alarms ----------
    void scheduleAlarms(){
        AlarmManager am=(AlarmManager)getSystemService(ALARM_SERVICE);
        if(am==null)return;
        for(int i=0;i<accounts.length();i++){
            JSONObject a=accounts.optJSONObject(i); long r=a.optLong("reset");
            Intent it=new Intent(this,ResetReceiver.class);
            it.putExtra("name",a.optString("name"));
            PendingIntent pi=PendingIntent.getBroadcast(this,(int)(a.optLong("id")&UiTokens.OVERLAY_WHITE_40),it,
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
            am.cancel(pi);
            if(r>System.currentTimeMillis()){
                try{ am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,r,pi); }
                catch(Exception e){ try{am.set(AlarmManager.RTC_WAKEUP,r,pi);}catch(Exception ignored){} }
            }
        }
    }

    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}
}
