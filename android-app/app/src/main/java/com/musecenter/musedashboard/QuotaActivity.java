package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.text.SimpleDateFormat;
import java.util.*;

// 额度管理：一键读取全部账号额度、总额度汇总、每账号额度卡、自动刷新、每日统计。
// 一键更新走与手动相同的成功路径：打开账号页自动进通用设置/使用情况页面解析（旧接口直读从未成功，已弃用）。
public class QuotaActivity extends Activity {
    boolean dark; LinearLayout body; ScrollView scroll; TextView statusView;
    Handler handler=new Handler(Looper.getMainLooper());
    List<JSONObject> queue=new ArrayList<>(); JSONObject current=null;
    boolean reading=false; int rangeDays=7; String lastMsg="";
    int readTotal=0,readDone=0; Runnable watchdog; boolean cancelled=false;
    int okCnt=0; List<String> failList=new ArrayList<>();
    boolean resumed=false,pendingLaunch=false,launched=false;
    long timedOutId=-1; // 看门狗已判定超时、等槽位页返回后再跳下一个（后台拉不起新页面）
    Runnable autoTask;
    int dp(float v){return Math.round(v*0.86f*getResources().getDisplayMetrics().density);}
    SharedPreferences prefs(){return getSharedPreferences("dashboard",MODE_PRIVATE);}
    int BG(){return UiTokens.surface(dark);} int CARD(){return UiTokens.surfaceContainerLow(dark);}
    int TEXT(){return UiTokens.onSurface(dark);} int SUB(){return UiTokens.onSurfaceVariant(dark);}
    int LINE(){return UiTokens.outlineVariant(dark);} int INPUT(){return UiTokens.surfaceContainerHigh(dark);}
    static final int VIOLET=UiTokens.PRIMARY;
    JSONArray accounts(){try{return new JSONArray(prefs().getString("accounts","[]"));}catch(Exception e){return new JSONArray();}}
    void saveAccounts(JSONArray a){prefs().edit().putString("accounts",a.toString()).apply();}

    @Override protected void onCreate(Bundle b){
        super.onCreate(b); dark=prefs().getBoolean("dark",false);
        // 打开时用已知值建当天基准（当天增量从此刻清零起算）
        JSONArray a=accounts();
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
            QuotaStore.record(this,x.optLong("id"),x.optString("name"),x.optInt("used",-1),
                x.has("extra")?x.optDouble("extra",-1):-1,true);}
        build();
        long rid=getIntent().getLongExtra("readAccountId",-1);
        if(rid>=0){
            for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);
                if(x!=null&&x.optLong("id")==rid&&x.optInt("slot",0)>=1&&x.optInt("slot",0)<=10){
                    final JSONObject fx=x;
                    handler.postDelayed(()->{if(!reading){queue.clear();queue.add(fx);reading=true;cancelled=false;timedOutId=-1;
                        readTotal=1;readDone=0;okCnt=0;failList.clear();clearRunState(fx.optLong("id"));
                        lastMsg="正在手动读取「"+fx.optString("name")+"」…";render();nextInQueue();}},350);
                    break;}}
        }
    }
    @Override protected void onResume(){super.onResume(); resumed=true;
        boolean d=prefs().getBoolean("dark",false); if(d!=dark){dark=d;build();}
        scheduleAuto();
        // 槽位页返回后等本页真正回到前台再拉起下一个，避免后台拉起被系统拦截丢结果
        if(pendingLaunch){pendingLaunch=false;handler.postDelayed(()->launchCurrent(),250);}}
    @Override protected void onPause(){super.onPause(); resumed=false;
        if(autoTask!=null)handler.removeCallbacks(autoTask);}
    @Override protected void onDestroy(){handler.removeCallbacksAndMessages(null);super.onDestroy();}

    GradientDrawable bg(int c,int r,int st){GradientDrawable g=new GradientDrawable();g.setColor(c);
        g.setCornerRadius(dp(UiTokens.radius(r)));if(st!=0)g.setStroke(dp(1),st);return g;}
    TextView tv(String s,float z,int c,boolean bold){TextView t=new TextView(this);t.setText(s);
        t.setTextSize(UiTokens.textSize(z));t.setTextColor(c);t.setLineSpacing(0,1.12f);t.setIncludeFontPadding(false);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);return t;}
    Button pill(String s,int c,int tc){Button b=new Button(this);b.setText(s);b.setTextColor(tc);
        b.setTextSize(UiTokens.textSize(14f));b.setTypeface(Typeface.DEFAULT_BOLD);b.setAllCaps(false);b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);b.setIncludeFontPadding(false);
        b.setGravity(Gravity.CENTER);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),bg(c,999,0),bg(UiTokens.MASK,999,0)));
        b.setPadding(dp(12),0,dp(12),0);b.setMinWidth(0);b.setMinimumWidth(0);
        b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setStateListAnimator(null);b.setElevation(0);
        b.setOnTouchListener((v,ev)->{if(ev.getAction()==MotionEvent.ACTION_DOWN)v.animate().scaleX(0.965f).scaleY(0.965f).setDuration(90).start();
            else if(ev.getAction()==MotionEvent.ACTION_UP||ev.getAction()==MotionEvent.ACTION_CANCEL)
                v.animate().scaleX(1f).scaleY(1f).setDuration(160).start();return false;});
        return b;}
    LinearLayout card(){LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18),dp(16),dp(18),dp(16));c.setBackground(bg(CARD(),24,LINE()));c.setElevation(dp(2));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(12);
        c.setLayoutParams(lp);return c;}
    LinearLayout hbox(){LinearLayout h=new LinearLayout(this);h.setOrientation(LinearLayout.HORIZONTAL);
        h.setBaselineAligned(false);h.setGravity(Gravity.CENTER_VERTICAL);return h;}
    String num(double v){return v==Math.floor(v)?String.valueOf((long)v):String.valueOf(Math.round(v*10)/10.0);}
    int levelColor(int used){return used>=90?UiTokens.DANGER:used>=80?UiTokens.WARNING:used>=50?VIOLET:UiTokens.TEAL;}

    void build(){
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            UiTokens.pageGradient(dark));
        root.setBackground(g);
        LinearLayout bar=hbox();bar.setPadding(dp(12),dp(12),dp(12),dp(8));
        Button back=pill("‹ 返回",CARD(),TEXT());back.setOnClickListener(v->finish());
        bar.addView(back,new LinearLayout.LayoutParams(-2,dp(46)));
        LinearLayout titles=new LinearLayout(this);titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12),0,0,0);
        titles.addView(tv("额度管理",19,TEXT(),true));
        titles.addView(tv("一键读取 · 总汇总 · 每日统计",12,SUB(),false));
        bar.addView(titles,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(bar);
        scroll=new ScrollView(this);scroll.setFillViewport(true);
        body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16),dp(4),dp(16),dp(24));
        scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        render();
    }
    void render(){
        if(body==null)return;
        int sy=scroll==null?0:scroll.getScrollY();
        body.removeAllViews();
        JSONArray a=accounts();
        // ---- 总额度汇总 ----
        int cnt=0,sumUsed=0,failCnt=0,realCnt=0;double sumExtra=0;long nearest=0;int low=0;
        double sumUsedYi=0,sumTotalYi=0,sumRemainYi=0;
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
            // 总额度只算本次接口真实读到的账号，旧数据/页面估算/失败一律不进汇总
            String qsrc=x.optString("quota_source","");
            if(!x.optBoolean("quota_run_ok",false)||!("api".equals(qsrc)||"page".equals(qsrc))){
                if(!x.optString("quota_error","").isEmpty())failCnt++; continue;}
            realCnt++;
            int u=x.optInt("used",-1);
            if(u>=0&&!x.optBoolean("quota_unlimited",false)){cnt++;sumUsed+=u;if(u>=80)low++;}
            sumExtra+=x.optDouble("extra",0);
            if(u>=0&&x.optDouble("weekly_yi",0)>0){
                sumUsedYi+=QuotaMath.usedYi(u,x.optDouble("weekly_yi",0));
                sumTotalYi+=QuotaMath.totalYi(x.optDouble("weekly_yi",0),x.optDouble("extra",0));
                sumRemainYi+=QuotaMath.remainingYi(u,x.optDouble("weekly_yi",0),x.optDouble("extra",0));}
            long r=x.optLong("reset",0);if(r>System.currentTimeMillis()&&(nearest==0||r<nearest))nearest=r;}
        LinearLayout sum=card();
        sum.addView(tv("总额度汇总",16,TEXT(),true));
        LinearLayout row=hbox();row.setPadding(0,dp(10),0,0);
        row.addView(stat(sumTotalYi>0?QuotaMath.num(sumUsedYi/sumTotalYi*100)+"%":cnt>0?(sumUsed/cnt)+"%":"—","已用百分比"),new LinearLayout.LayoutParams(0,-2,1));
        row.addView(stat(sumTotalYi>0?QuotaMath.num(sumRemainYi)+" 亿":num(sumExtra)+" 亿","总共剩余"),new LinearLayout.LayoutParams(0,-2,1));
        row.addView(stat(sumTotalYi>0?QuotaMath.num(sumUsedYi)+"/"+QuotaMath.num(sumTotalYi)+" 亿":num(sumExtra)+" 亿","已用/总额"),new LinearLayout.LayoutParams(0,-2,1));
        row.addView(stat(realCnt+"/"+a.length()+" 个","真实读到"),new LinearLayout.LayoutParams(0,-2,1));
        sum.addView(row);
        String sub=(realCnt==0?"还没有真实读到的数，点一键读取；失败账号不进汇总":("只统计真实读到的 "+realCnt+" 个账号"+(failCnt>0?("，"+failCnt+" 个失败未计入"):"")))
            +" · "+(nearest>0?("最近重置 "+new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date(nearest))):"重置时间未读到")
            +(low>0?(" · "+low+" 个账号已用≥80% 预警"):"");
        TextView st=tv(sub,12.5f,low>0?UiTokens.DANGER:SUB(),false);st.setPadding(0,dp(8),0,0);sum.addView(st);
        Button readAll=pill(reading?("取消读取（第"+Math.min(readDone+1,Math.max(readTotal,1))+"/"+readTotal+" 个）")
            :"↻ 一键读取全部账号额度",reading?UiTokens.DANGER:VIOLET,UiTokens.ON_PRIMARY);
        readAll.setOnClickListener(v->{if(reading)cancelRead();else startReadAll();});
        LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,dp(50));rl.topMargin=dp(12);
        sum.addView(readAll,rl);
        if(reading&&readTotal>0){
            ProgressBar pb=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            pb.setMax(readTotal);pb.setProgress(readDone);
            pb.getProgressDrawable().setColorFilter(VIOLET,PorterDuff.Mode.SRC_IN);
            LinearLayout.LayoutParams pbl=new LinearLayout.LayoutParams(-1,dp(8));pbl.topMargin=dp(10);
            sum.addView(pb,pbl);
            TextView pt=tv("进度 "+readDone+"/"+readTotal+" · 成功 "+okCnt+" · 失败 "+failList.size()
                +(current!=null?(" · 正在读「"+current.optString("name")+"」"):""),12,SUB(),false);
            pt.setPadding(0,dp(6),0,0);sum.addView(pt);
        }
        statusView=tv(lastMsg.isEmpty()?"一键更新自动打开账号页进通用设置/使用情况读取，与手动相同路径；失败明示原因，不拿旧数据冒充。":lastMsg,12,SUB(),false);
        statusView.setPadding(0,dp(8),0,0);sum.addView(statusView);
        body.addView(sum);
        // ---- 自动刷新 ----
        LinearLayout auto=card();
        LinearLayout arow=hbox();
        arow.addView(tv("自动刷新",15,TEXT(),true),new LinearLayout.LayoutParams(0,-2,1));
        boolean on=prefs().getBoolean("quota_auto",false);
        Button sw=pill(on?"开":"关",on?UiTokens.TEAL:INPUT(),on?UiTokens.ON_PRIMARY:TEXT());
        sw.setOnClickListener(v->{prefs().edit().putBoolean("quota_auto",!on).apply();scheduleAuto();render();});
        arow.addView(sw,new LinearLayout.LayoutParams(dp(76),dp(44)));
        auto.addView(arow);
        LinearLayout irow=hbox();irow.setPadding(0,dp(10),0,0);
        int cur=prefs().getInt("quota_auto_min",10);
        for(int m:new int[]{5,10,30}){
            Button b=pill(m+" 分钟",cur==m?VIOLET:INPUT(),cur==m?UiTokens.ON_PRIMARY:TEXT());
            b.setOnClickListener(v->{prefs().edit().putInt("quota_auto_min",m).apply();scheduleAuto();render();});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(44),1);
            if(m!=5)lp.leftMargin=dp(8);irow.addView(b,lp);
        }
        auto.addView(irow);
        TextView an=tv("本页打开时按间隔自动一键读取；关掉页面不后台跑，不耗额度。",12,SUB(),false);
        an.setPadding(0,dp(8),0,0);auto.addView(an);
        body.addView(auto);
        // ---- 每日统计 ----
        LinearLayout daily=card();
        LinearLayout drow=hbox();
        drow.addView(tv("每日使用统计",16,TEXT(),true),new LinearLayout.LayoutParams(0,-2,1));
        for(int d:new int[]{7,30}){
            Button b=pill("近"+d+"天",rangeDays==d?VIOLET:INPUT(),rangeDays==d?UiTokens.ON_PRIMARY:TEXT());
            b.setOnClickListener(v->{rangeDays=d;render();});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(86),dp(44));lp.leftMargin=dp(8);
            drow.addView(b,lp);
        }
        daily.addView(drow);
        List<Object[]> totals=QuotaStore.totals(this,rangeDays);
        ChartView chart=new ChartView(this,totals,dark);
        LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(-1,dp(150));cl.topMargin=dp(10);
        daily.addView(chart,cl);
        double todayU=totals.isEmpty()?0:(Double)totals.get(totals.size()-1)[1];
        double todayX=totals.isEmpty()?0:(Double)totals.get(totals.size()-1)[2];
        double rangeU=0,rangeX=0;for(Object[] t:totals){rangeU+=(Double)t[1];rangeX+=(Double)t[2];}
        TextView dn=tv("今日已用增量合计 "+num(todayU)+" 个百分点"
            +(todayX>0?(" · 额外消耗 "+num(todayX)+" 亿"):"")
            +"；近"+rangeDays+"天合计 "+num(rangeU)+" 个百分点"
            +(rangeX>0?(" · 额外 "+num(rangeX)+" 亿"):"")
            +"。每天自动清零当天基准，读数增量依次累积；周期重置日按新周期已用计入。",12.5f,SUB(),false);
        dn.setPadding(0,dp(8),0,0);daily.addView(dn);
        // 近7/30天明细（只列有数据的天）
        StringBuilder det=new StringBuilder();
        for(int i=totals.size()-1;i>=0;i--){Object[] t=totals.get(i);
            double u=(Double)t[1],x=(Double)t[2];if(u<=0&&x<=0)continue;
            det.append(t[0]).append("  增量 ").append(num(u)).append(" 个百分点");
            if(x>0)det.append(" · 额外 ").append(num(x)).append(" 亿");
            det.append("\n");}
        if(det.length()>0){TextView dv=tv(det.toString().trim(),12.5f,TEXT(),false);
            dv.setPadding(0,dp(8),0,0);daily.addView(dv);}
        Button resetToday=pill("重置今日统计（清掉错误增量）",INPUT(),TEXT());
        resetToday.setOnClickListener(v->{QuotaStore.resetToday(this);
            lastMsg="今日统计已重置，下次真实读数重新建基准，增量从0算。";render();});
        LinearLayout.LayoutParams rtl=new LinearLayout.LayoutParams(-1,dp(46));rtl.topMargin=dp(10);
        daily.addView(resetToday,rtl);
        Button resetAll=pill("清零全部每日统计",INPUT(),UiTokens.DANGER);
        resetAll.setOnClickListener(v->{
            QuotaStore.resetAll(this);
            lastMsg="全部每日统计已清零，下次真实读数重新建基准，增量从0算。";render();});
        LinearLayout.LayoutParams ral=new LinearLayout.LayoutParams(-1,dp(42));
        ral.topMargin=dp(6);daily.addView(resetAll,ral);
        body.addView(daily);
        // ---- 每账号额度卡 ----
        if(a.length()==0){
            LinearLayout e=card();e.addView(tv("还没有账号卡",16,TEXT(),true));
            TextView t=tv("去「更多 → 账号看板」建卡并登录各账号，再回来一键读取。",13,SUB(),false);
            t.setPadding(0,dp(6),0,0);e.addView(t);body.addView(e);
        }
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x!=null)body.addView(accountCard(x));}
        if(scroll!=null)scroll.post(()->scroll.scrollTo(0,sy));
    }
    LinearLayout stat(String v,String label){
        LinearLayout s=new LinearLayout(this);s.setOrientation(LinearLayout.VERTICAL);s.setGravity(Gravity.CENTER);
        TextView tv1=tv(v,19,TEXT(),true);tv1.setGravity(Gravity.CENTER);s.addView(tv1);
        TextView tv2=tv(label,11.5f,SUB(),false);tv2.setGravity(Gravity.CENTER);s.addView(tv2);
        return s;
    }
    View accountCard(JSONObject x){
        LinearLayout c=card();
        LinearLayout top=hbox();
        top.addView(tv(x.optString("name","账号"),16,TEXT(),true),new LinearLayout.LayoutParams(0,-2,1));
        String plan=x.optString("quota_plan",x.optString("plan",""));
        if(!plan.isEmpty())top.addView(tv(plan,12,SUB(),false));
        c.addView(top);
        int used=x.optInt("used",-1);
        boolean unlimited=x.optBoolean("quota_unlimited",false)
            &&x.optBoolean("quota_run_ok",false)&&"api".equals(x.optString("quota_source",""));
        LinearLayout mid=hbox();mid.setPadding(0,dp(8),0,0);
        mid.addView(tv(unlimited?"无限额度":used>=0?QuotaMath.line(used,x.optDouble("weekly_yi",0),x.optDouble("extra",0)):"已用未知",17,
            unlimited?UiTokens.TEAL:used>=0&&x.optDouble("weekly_yi",0)>0?levelColor((int)Math.round(QuotaMath.pct(used,x.optDouble("weekly_yi",0),x.optDouble("extra",0)))):SUB(),true),
            new LinearLayout.LayoutParams(0,-2,1));
        mid.addView(tv(reading&&current!=null&&current.optLong("id")==x.optLong("id")?"读取中…"
            :unlimited?"不计入平均":used>=0?(x.optDouble("weekly_yi",0)>0
                ?("剩 "+QuotaMath.num(QuotaMath.remainingYi(used,x.optDouble("weekly_yi",0),x.optDouble("extra",0)))+"亿")
                :("剩赠送 "+num(x.optDouble("extra",0))+"亿")):"剩余未知",14,TEXT(),true));
        c.addView(mid);
        ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);bar.setProgress(x.optDouble("weekly_yi",0)>0&&used>=0?(int)Math.round(QuotaMath.pct(used,x.optDouble("weekly_yi",0),x.optDouble("extra",0))):0);
        bar.getProgressDrawable().setColorFilter(levelColor(x.optDouble("weekly_yi",0)>0&&used>=0?(int)Math.round(QuotaMath.pct(used,x.optDouble("weekly_yi",0),x.optDouble("extra",0))):0),PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams bl=new LinearLayout.LayoutParams(-1,dp(10));bl.topMargin=dp(8);
        c.addView(bar,bl);
        StringBuilder sb=new StringBuilder();
        double extra=x.optDouble("extra",0);
        if(extra>0)sb.append("赠送 ").append(num(extra)).append(" 亿");
        else if(x.has("quota_topup_raw"))sb.append("额外余额 ").append(num(x.optDouble("quota_topup_raw")));
        else sb.append("赠送未读到");
        long reset=x.optLong("reset",0);
        sb.append(" · ").append(reset>0?("重置 "+new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date(reset))):"重置未读到");
        JSONObject today=QuotaStore.todayEntry(this,x.optLong("id"));
        if(today!=null)sb.append(" · 今日增量 ").append(num(today.optDouble("usedToday",0))).append(" 个百分点");
        long ts=x.optLong("quota_ts",0);
        String src=x.optString("quota_source","");
        sb.append(" · 来源 ").append(x.optBoolean("quota_run_ok",false)&&"page".equals(src)?"通用设置页真实读取"
            :x.optBoolean("quota_run_ok",false)&&"api".equals(src)?"接口真实读取":"旧数据（不进汇总）");
        if(ts>0)sb.append(" · 更新 ").append(new SimpleDateFormat("MM-dd HH:mm",Locale.CHINA).format(new Date(ts)));
        TextView info=tv(sb.toString(),12.5f,SUB(),false);info.setPadding(0,dp(8),0,0);c.addView(info);
        String err=x.optString("quota_error","");
        if(!err.isEmpty()){TextView ev=tv("上次读取："+err,12,UiTokens.DANGER,false);
            ev.setPadding(0,dp(4),0,0);c.addView(ev);}
        int slot=x.optInt("slot",0);
        Button read=pill(slot>=1&&slot<=10?"读取这个账号":"无槽位 · 仅记额度",INPUT(),TEXT());
        read.setEnabled(slot>=1&&slot<=10&&!reading);
        read.setOnClickListener(v->{queue.clear();queue.add(x);reading=true;cancelled=false;timedOutId=-1;
            readTotal=1;readDone=0;okCnt=0;failList.clear();
            clearRunState(x.optLong("id"));
            lastMsg="正在读取「"+x.optString("name")+"」（第1/1 个）…";render();nextInQueue();});
        LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(-1,dp(46));rl.topMargin=dp(10);
        c.addView(read,rl);
        return c;
    }
    void clearRunState(long onlyId){
        JSONArray aa=accounts();
        for(int i=0;i<aa.length();i++){JSONObject t=aa.optJSONObject(i);if(t==null)continue;
            if(onlyId>=0&&t.optLong("id")!=onlyId)continue;
            try{t.put("quota_run_ok",false);t.put("quota_error","");}catch(Exception ignored){}}
        saveAccounts(aa);
    }
    String finishSummary(String head){
        StringBuilder sb=new StringBuilder(head)
            .append("成功 ").append(okCnt).append(" 个，失败 ").append(failList.size()).append(" 个");
        if(!failList.isEmpty()){
            sb.append("。失败原因：");
            for(int i=0;i<failList.size();i++){if(i>0)sb.append("；");sb.append(failList.get(i));}
        }
        sb.append("。总额度只算真实读到的账号。");
        return sb.toString();
    }
    void scheduleAuto(){
        if(autoTask!=null)handler.removeCallbacks(autoTask);
        if(!prefs().getBoolean("quota_auto",false))return;
        int min=prefs().getInt("quota_auto_min",10);
        autoTask=()->{if(!reading)startReadAll();scheduleAuto();};
        handler.postDelayed(autoTask,min*60000L);
    }
    void startReadAll(){
        if(reading)return;
        queue.clear();JSONArray a=accounts();int skipped=0;
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
            int slot=x.optInt("slot",0);
            if(slot>=1&&slot<=10)queue.add(x);else skipped++;}
        if(queue.isEmpty()){
            lastMsg=a.length()==0
                ?"还没有账号，无法读取额度：请先去「更多 → 账号看板」建卡并登录各账号，再回来一键读取。"
                :"没有可读取的账号：现有账号卡都没有独立登录槽位（仅记额度），请在账号看板给账号分配槽位并登录。";
            render();return;}
        // 新一轮读取先清掉上一轮成功标记与旧错误，汇总只算这一轮真实读到的
        clearRunState(-1);
        reading=true;cancelled=false;timedOutId=-1;readTotal=queue.size();readDone=0;
        okCnt=0;failList.clear();
        lastMsg="一键读取中：共 "+queue.size()+" 个账号串行错峰"+(skipped>0?("，"+skipped+" 个无槽位跳过"):"")+"…";
        render();nextInQueue();
    }
    Class<?> slotClass(int slot){
        Class<?>[] cls={Slot1Activity.class,Slot2Activity.class,Slot3Activity.class,Slot4Activity.class,
            Slot5Activity.class,Slot6Activity.class,Slot7Activity.class,Slot8Activity.class,
            Slot9Activity.class,Slot10Activity.class};
        return cls[slot-1];
    }
    Intent slotIntent(JSONObject x){
        Intent it=new Intent(this,slotClass(x.optInt("slot",0)));
        it.putExtra("accountId",x.optLong("id"));it.putExtra("name",x.optString("name"));
        it.putExtra("proxy",x.optString("proxy"));
        it.putExtra("fpUa",x.optString("fp_ua"));it.putExtra("fpLang",x.optString("fp_lang"));
        return it;
    }
    void cancelRead(){
        cancelled=true;pendingLaunch=false;
        int remain=queue.size()+(current!=null&&!launched?1:0);
        queue.clear();
        if(watchdog!=null)handler.removeCallbacks(watchdog);
        if(current!=null&&launched)applyResult(current,null,"已取消读取");
        reading=false;current=null;timedOutId=-1;launched=false;
        lastMsg=finishSummary("已取消读取（已完成 "+readDone+"/"+readTotal+" 个"
            +(remain>0?("，"+remain+" 个未读取"):"")+"）。");
        render();
    }
    void nextInQueue(){
        if(cancelled){reading=false;current=null;launched=false;render();return;}
        if(queue.isEmpty()){reading=false;current=null;launched=false;
            lastMsg=finishSummary("读取完成（"+readDone+"/"+readTotal+" 个）。");render();return;}
        current=queue.remove(0); launched=false;
        lastMsg="正在读取「"+current.optString("name")+"」（第"+(readDone+1)+"/"+readTotal
            +" 个，还剩 "+queue.size()+" 个）…";
        render();
        // 等本页回到前台再拉起槽位页；已在前台则稍延迟直接拉起
        if(resumed)handler.postDelayed(()->launchCurrent(),300);
        else pendingLaunch=true;
        // 单号看门狗（兜底）：槽位页页面读取约55秒强制返回；这里65秒还没回来就判定超时，
        // 明示失败，等槽位页一返回立刻跳下一个。不能在后台直接拉起下一个槽位页，
        // 那样系统会拦截、用户还卡在旧槽位页上（旧版卡死根因）。
        final JSONObject cur=current;
        if(watchdog!=null)handler.removeCallbacks(watchdog);
        watchdog=()->{
            if(cancelled||current!=cur)return;
            timedOutId=cur.optLong("id");
            String e="读取超时（65秒没获取到信息），已跳过";
            applyResult(cur,null,e);
            failList.add(cur.optString("name")+"："+e);
            lastMsg="「"+cur.optString("name")+"」读取超时，已跳过（第"+(readDone+1)+"/"+readTotal+" 个）。";
            render();
        };
        handler.postDelayed(watchdog,65000);
    }
    void launchCurrent(){
        if(cancelled||current==null||launched)return;
        launched=true;
        Intent it=slotIntent(current);it.putExtra("quotaPage",true);it.putExtra("url","https://muse.ai/");
        final JSONObject cur=current;
        try{startActivityForResult(it,9001);}
        catch(Exception e){
            if(watchdog!=null)handler.removeCallbacks(watchdog);
            String err="打开槽位失败："+e.getMessage();
            applyResult(cur,null,err);failList.add(cur.optString("name")+"："+err);
            readDone++;launched=false;current=null;nextInQueue();
        }
    }
    void applyResult(JSONObject x,Intent data,String error){
        JSONArray a=accounts();
        for(int i=0;i<a.length();i++){JSONObject t=a.optJSONObject(i);
            if(t==null||t.optLong("id")!=x.optLong("id"))continue;
            try{
                if(error!=null){t.put("quota_error",error);t.put("quota_run_ok",false);}
                else if(data!=null){
                    t.remove("used");t.remove("extra");t.remove("reset");t.remove("quota_topup_raw");
                    t.remove("quota_unlimited");
                    if(data.getBooleanExtra("unlimited",false))t.put("quota_unlimited",true);
                    if(data.hasExtra("used"))t.put("used",Math.max(0,Math.min(100,data.getIntExtra("used",0))));
                    if(data.hasExtra("extra"))t.put("extra",Math.max(0,data.getDoubleExtra("extra",0)));
                    if(data.hasExtra("reset")&&data.getLongExtra("reset",0)>0)t.put("reset",data.getLongExtra("reset",0));
                    String plan=data.getStringExtra("plan");
                    if(plan!=null&&!plan.isEmpty()){t.put("quota_plan",plan);t.put("plan",plan);}
                    if(data.hasExtra("topupRaw"))t.put("quota_topup_raw",data.getDoubleExtra("topupRaw",0));
                    if(data.hasExtra("weeklyYi"))t.put("weekly_yi",data.getDoubleExtra("weeklyYi",0));
                    else t.remove("weekly_yi");
                    t.put("quota_ts",System.currentTimeMillis());
                    t.put("quota_error","");t.put("quota_source",data.getStringExtra("quotaSource")==null?"page":data.getStringExtra("quotaSource"));t.put("quota_run_ok",true);
                    QuotaStore.record(this,t.optLong("id"),t.optString("name"),
                        t.optInt("used",-1),t.has("extra")?t.optDouble("extra",-1):-1,false);
                }
            }catch(Exception ignored){}
        }
        saveAccounts(a);
    }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(current==null)return;
        JSONObject cur=current;
        if(watchdog!=null)handler.removeCallbacks(watchdog);
        launched=false;
        if(data!=null&&data.hasExtra("accountId")
                &&data.getLongExtra("accountId",-1)!=cur.optLong("id")){
            String e="返回账号不匹配，已跳过";
            applyResult(cur,null,e);failList.add(cur.optString("name")+"："+e);
            readDone++;current=null;render();nextInQueue();return;}
        if(cancelled){current=null;reading=false;render();return;}
        if(timedOutId==cur.optLong("id")){
            // 已判定超时并记过失败，槽位页现在返回了：直接跳下一个，不重复计数
            timedOutId=-1;readDone++;current=null;nextInQueue();return;
        }
        readDone++;
        String err=data==null?"没有返回结果（槽位页被系统回收或进程退出）":data.getStringExtra("quotaError");
        boolean has=data!=null&&(data.hasExtra("used")||data.hasExtra("extra")||data.hasExtra("reset")
            ||data.hasExtra("topupRaw")||data.getBooleanExtra("unlimited",false));
        if(has&&err==null){
            applyResult(cur,data,null);okCnt++;current=null;render();nextInQueue();return;
        }
        // 页面读取失败就明示真实原因，不拿旧数据冒充
        String e=err==null?"接口无数据":err;
        applyResult(cur,null,e);failList.add(cur.optString("name")+"："+e);
        current=null;
        if(data!=null&&data.getBooleanExtra("quotaCancelled",false)){
            // 用户在槽位页点了取消/返回：停止整个队列，不再继续读下一个
            cancelled=true;int remain=queue.size();queue.clear();reading=false;
            lastMsg=finishSummary("已取消读取（已完成 "+readDone+"/"+readTotal+" 个"
                +(remain>0?("，"+remain+" 个未读取"):"")+"）。");
            render();return;
        }
        lastMsg="「"+cur.optString("name")+"」读取失败："+e;
        render();nextInQueue();
    }
    static class ChartView extends View{
        final List<Object[]> data;final boolean dark;
        ChartView(Context c,List<Object[]> d,boolean dark){super(c);data=d;this.dark=dark;}
        @Override protected void onDraw(Canvas cv){
            super.onDraw(cv);
            int w=getWidth(),h=getHeight();float dens=getResources().getDisplayMetrics().density;
            Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
            double max=1;for(Object[] t:data)max=Math.max(max,(Double)t[1]);
            int n=Math.max(1,data.size());float slot=(float)w/n;
            float base=h-18*dens, top=14*dens;
            p.setColor(UiTokens.chartGrid(dark));p.setStrokeWidth(dens);
            cv.drawLine(0,base,w,base,p);
            for(int i=0;i<data.size();i++){
                double v=(Double)data.get(i)[1];
                float bh=(float)((base-top)*v/max);
                float x=i*slot+slot*0.18f, bw=slot*0.64f;
                p.setColor(i==data.size()-1?UiTokens.ORANGE:UiTokens.PRIMARY);
                if(bh<2*dens)bh=2*dens;
                cv.drawRoundRect(new RectF(x,base-bh,x+bw,base),4*dens,4*dens,p);
                if(v>0&&(n<=7||i%5==0||i==data.size()-1)){
                    p.setColor(UiTokens.chartLabel(dark));p.setTextSize(10*dens);p.setTextAlign(Paint.Align.CENTER);
                    cv.drawText(String.valueOf(Math.round(v)),x+bw/2,base-bh-3*dens,p);
                }
                if(n<=7||i%5==0||i==data.size()-1){
                    String dk=(String)data.get(i)[0];
                    p.setColor(UiTokens.chartSubLabel(dark));p.setTextSize(9*dens);p.setTextAlign(Paint.Align.CENTER);
                    cv.drawText(dk.substring(5),x+bw/2,h-4*dens,p);
                }
            }
            if(max<=1){p.setColor(UiTokens.chartSubLabel(dark));p.setTextSize(11*dens);
                p.setTextAlign(Paint.Align.CENTER);
                cv.drawText("暂无每日增量数据，一键读取后开始累积",w/2f,h/2f,p);}
        }
    }
}
