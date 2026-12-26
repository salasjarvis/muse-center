package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import java.util.*;
import java.util.regex.*;

// 每个子类运行在独立进程，onCreate 里先设 WebView 数据目录后缀，
// 这样每个账号/服务器的 Cookie、localStorage 完全隔离，切换不掉线。
public abstract class BrowserActivity extends Activity {
    abstract String suffix();       // 数据目录后缀，如 slot1 / server1
    abstract boolean quotaMode();   // true=Muse 账号（带读取额度），false=服务器页面
    WebView web; ProgressBar progress; ProgressBar spinner; TextView titleView; TextView statusView;
    long accountId=-1; String accountName=""; boolean autoRead=false, autoReadDone=false;
    ValueCallback<Uri[]> fileCallback;
    String homeUrl="https://muse.ai/", currentUrl="";
    String proxyNote="", proxyStatus="", prefillText="", fpUa="", fpLang=""; boolean autoSend=false, prefillDone=false, readReply=false, autoFinish=false, silentQuota=false, silentDone=false;
    LinearLayout errorPanel; TextView errorText; Handler handler=new Handler(Looper.getMainLooper());
    Runnable loadTimeout; boolean pageFinished=false;
    PermissionRequest pendingPermission;
    Intent resultData=new Intent();
    boolean quotaApiMode=false; boolean quotaPageMode=false; int quotaPageTries=0; boolean quotaPageDone=false; volatile boolean quotaFinished=false; Runnable quotaWatchdog; TextView quotaSubView;
    QuotaApi.Handle quotaHandle=null; long quotaStartAt=0;

    boolean dark; // 与其他页面共用同一深色偏好，底色/文字成对取令牌，防白底白字
    boolean darkPref(){return getSharedPreferences("dashboard",MODE_PRIVATE).getBoolean("dark",false);}
    int dlgTheme(){return darkPref()?R.style.DialogDark:R.style.DialogLight;}
    int dp(float v){return Math.round(v*0.86f*getResources().getDisplayMetrics().density);}
    GradientDrawable bg(int color,int radius){GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;}

    @Override protected void onCreate(Bundle b){
        // v2.9.39：槽位进程初始化任何异常都不能崩了闪回看板装「无反应」，
        // 必须停在本页明说原因并给返回/重试；账号数据与登录态不清除。
        try{ onCreateInner(b); }
        catch(Throwable e){ showFatal(e); }
    }
    static String causeChain(Throwable e){ return OpenGuard.causeChain(e); }
    void showFatal(Throwable e){
        try{
            dark=darkPref();
            LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER); root.setPadding(dp(28),dp(28),dp(28),dp(28));
            root.setBackgroundColor(UiTokens.browserSurface(dark));
            TextView t=new TextView(this); t.setText("这个账号页没打开成功");
            t.setTextSize(UiTokens.textSize(19)); t.setTypeface(Typeface.DEFAULT_BOLD);
            t.setTextColor(UiTokens.primaryText(dark)); t.setGravity(Gravity.CENTER);
            root.addView(t);
            TextView m=new TextView(this);
            m.setText("原因："+causeChain(e)
                +"\n\n账号数据和登录态都保留着，不用卸载、不用清数据。返回看板再点一次，或完全退出 App 后重试。");
            m.setTextSize(UiTokens.textSize(14)); m.setTextColor(UiTokens.onSurfaceVariant(dark));
            m.setGravity(Gravity.CENTER); m.setPadding(0,dp(14),0,dp(20));
            root.addView(m);
            Button back=barBtn("← 返回看板"); back.setOnClickListener(v->finishWithResult());
            root.addView(back,new LinearLayout.LayoutParams(-1,dp(54)));
            Button retry=barBtn("重试打开"); retry.setOnClickListener(v->recreate());
            LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,dp(54)); rlp.topMargin=dp(10);
            root.addView(retry,rlp);
            setContentView(root);
        }catch(Throwable ignored){ finish(); }
    }
    @Override protected void onNewIntent(Intent it){
        super.onNewIntent(it); setIntent(it);
        // singleTop 复用时刷新标题并重新加载，避免停在旧账号页像点了没反应
        String n=it.getStringExtra("name");
        if(n!=null&&!n.isEmpty()){accountName=n; if(titleView!=null)titleView.setText(n);}
        accountId=it.getLongExtra("accountId",accountId);
        resultData.putExtra("accountId",accountId);
        if(web!=null)loadWithLang(homeUrl);
    }
    void onCreateInner(Bundle b){
        super.onCreate(b); dark=darkPref();
        // 数据目录后缀设置失败就不能加载：否则会落到共享默认目录串号。重复打开同进程抛异常属正常。
        try{ WebView.setDataDirectorySuffix(suffix()); SlotLedger.markSuffixOk(); }
        catch(Exception e){
            if(OpenGuard.suffixAlreadySet(e.getMessage()))SlotLedger.markSuffixOk();
            if(!SlotLedger.suffixOk()){
            new AlertDialog.Builder(this,dlgTheme()).setTitle("账号隔离初始化失败")
                .setMessage("槽位数据目录没设置成功，为防串号已停止打开。请完全退出 App 后重试。")
                .setPositiveButton("知道了",(d,w)->finish()).setCancelable(false).show();
            return;
        } }
        accountId=getIntent().getLongExtra("accountId",-1);
        accountName=getIntent().getStringExtra("name");
        if(accountName==null)accountName=quotaMode()?"Muse 账号":"服务器";
        autoRead=getIntent().getBooleanExtra("autoRead",false);
        proxyNote=getIntent().getStringExtra("proxy"); if(proxyNote==null)proxyNote="";
        prefillText=getIntent().getStringExtra("prefill"); if(prefillText==null)prefillText="";
        autoSend=getIntent().getBooleanExtra("autoSend",false);
        readReply=getIntent().getBooleanExtra("readReply",false);
        autoFinish=getIntent().getBooleanExtra("autoFinish",false);
        silentQuota=getIntent().getBooleanExtra("silentQuota",false);
        fpUa=getIntent().getStringExtra("fpUa"); if(fpUa==null)fpUa="";
        fpLang=getIntent().getStringExtra("fpLang"); if(fpLang==null)fpLang="";
        quotaPageMode=getIntent().getBooleanExtra("quotaPage",false);
        if(getIntent().getBooleanExtra("quotaApi",false)){resultData.putExtra("accountId",accountId);runQuotaApi();return;}
        applySlotProxy(proxyNote);
        String url=getIntent().getStringExtra("url");
        if(url==null||url.trim().isEmpty())url="https://muse.ai/";
        url=url.trim(); if(!url.startsWith("http://")&&!url.startsWith("https://"))url="https://"+url;
        homeUrl=url; currentUrl=url;
        resultData.putExtra("accountId",accountId);

        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiTokens.browserSurface(dark));
        // top bar
        LinearLayout bar=new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL); bar.setBaselineAligned(false);
        bar.setGravity(Gravity.CENTER_VERTICAL); bar.setPadding(dp(12),dp(12),dp(12),dp(12));
        GradientDrawable hg=new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,new int[]{UiTokens.HEADER_START,UiTokens.PRIMARY});
        bar.setBackground(hg);
        Button back=barBtn("← 看板"); back.setOnClickListener(v->finishWithResult());
        bar.addView(back,new LinearLayout.LayoutParams(-2,dp(54)));
        titleView=new TextView(this); titleView.setText(accountName);
        titleView.setTextColor(UiTokens.ON_PRIMARY); titleView.setTextSize(UiTokens.textSize(16)); titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setSingleLine(true); titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setPadding(dp(10),0,dp(6),0);
        LinearLayout titles=new LinearLayout(this); titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(titleView);
        statusView=new TextView(this); statusView.setText("正在打开…");
        statusView.setTextColor(UiTokens.ON_HEADER_SUB); statusView.setTextSize(UiTokens.textSize(11.5f));
        statusView.setSingleLine(true); statusView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        statusView.setPadding(dp(10),0,dp(6),0);
        titles.addView(statusView);
        bar.addView(titles,new LinearLayout.LayoutParams(0,-2,1));
        spinner=new ProgressBar(this); spinner.setIndeterminate(true);
        if(spinner.getIndeterminateDrawable()!=null)spinner.getIndeterminateDrawable().setColorFilter(UiTokens.ON_PRIMARY,PorterDuff.Mode.SRC_IN);
        bar.addView(spinner,new LinearLayout.LayoutParams(dp(26),dp(26)));
        Button refresh=barBtn("刷新"); refresh.setOnClickListener(v->retryLoad());
        LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-2,dp(54)); rlp.leftMargin=dp(8); bar.addView(refresh,rlp);
        Button ext=barBtn("浏览器"); ext.setOnClickListener(v->openExternal());
        LinearLayout.LayoutParams elp=new LinearLayout.LayoutParams(-2,dp(54)); elp.leftMargin=dp(8); bar.addView(ext,elp);
        if(quotaMode()){
            Button read=barBtn("读取额度"); read.setOnClickListener(v->readQuota());
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(54)); lp.leftMargin=dp(8); bar.addView(read,lp);
        }
        root.addView(bar);
        progress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100); progress.setProgress(0);
        if(progress.getProgressDrawable()!=null)progress.getProgressDrawable().setColorFilter(UiTokens.AMBER,PorterDuff.Mode.SRC_IN);
        root.addView(progress,new LinearLayout.LayoutParams(-1,dp(4)));
        setContentView(root); // 冷启动先把页面亮出来，WebView 初始化慢也不能像点了没反应

        web=new WebView(this);
        WebSettings s=web.getSettings();
        s.setJavaScriptEnabled(true); s.setDomStorageEnabled(true); s.setDatabaseEnabled(true);
        s.setSupportZoom(false); s.setBuiltInZoomControls(false); s.setDisplayZoomControls(false);
        s.setLayoutAlgorithm(WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING);
        s.setLoadWithOverviewMode(true); s.setUseWideViewPort(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true); s.setAllowContentAccess(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setLoadsImagesAutomatically(true);
        s.setGeolocationEnabled(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true); s.setSupportMultipleWindows(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setSafeBrowsingEnabled(true);
        String ua=s.getUserAgentString();
        if(ua!=null){
            // muse.ai 登录页会识别 WebView 标识；换成同机 Chrome 移动版 UA（保留真实 Chrome 版本号）
            String chrome="120.0.0.0";
            java.util.regex.Matcher cm2=java.util.regex.Pattern.compile("Chrome/([0-9.]+)").matcher(ua);
            if(cm2.find())chrome=cm2.group(1);
            s.setUserAgentString("Mozilla/5.0 (Linux; Android "+android.os.Build.VERSION.RELEASE+"; "+android.os.Build.MODEL+") AppleWebKit/537.36 (KHTML, like Gecko) Chrome/"+chrome+" Mobile Safari/537.36");
        }
        if(!fpUa.trim().isEmpty())s.setUserAgentString(fpUa.trim());
        CookieManager cm=CookieManager.getInstance();
        cm.setAcceptCookie(true); cm.setAcceptThirdPartyCookies(web,true);

        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest req){
                String u=req.getUrl().toString();
                if(u.startsWith("http://")||u.startsWith("https://"))return false;
                try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(u)));}catch(Exception ignored){}
                return true;
            }
            @Override public void onPageStarted(WebView v,String u,Bitmap fav){
                currentUrl=u; pageFinished=false;
                spinner.setVisibility(View.VISIBLE);
                statusView.setText("加载中… "+hostOf(u));
                armLoadTimeout();
            }
            @Override public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError err){
                if(req!=null&&req.isForMainFrame())
                    showError("页面打不开（"+err.getErrorCode()+"）\n"+err.getDescription()+"\n请检查网络后重试，或用外部浏览器打开。");
            }
            @Override public void onReceivedHttpError(WebView v,WebResourceRequest req,WebResourceResponse resp){
                if(req!=null&&req.isForMainFrame()&&resp!=null&&resp.getStatusCode()>=400)
                    showError("服务器返回 "+resp.getStatusCode()+"，页面没打开。\n可以重试，或用外部浏览器打开登录。");
            }
            @Override public void onReceivedSslError(WebView v,android.webkit.SslErrorHandler h,android.net.http.SslError e){
                h.cancel(); showError("安全连接验证失败，页面已停止加载。\n请重试，或用外部浏览器打开。");
            }
            @Override public boolean onRenderProcessGone(WebView v,RenderProcessGoneDetail d){
                showError("网页进程已退出。\n点重试重新打开，或用外部浏览器打开。"); return true;
            }
            @Override public void onPageFinished(WebView v,String u){
                currentUrl=u; pageFinished=true; disarmLoadTimeout(); hideError();
                CookieManager.getInstance().flush();
                progress.setVisibility(View.GONE);
                spinner.setVisibility(View.GONE);
                statusView.setText(hostOf(u)+(proxyStatus.isEmpty()?"":" · "+proxyStatus));
                if((!prefillText.isEmpty()||readReply)&&!prefillDone){prefillDone=true;
                    new Handler(Looper.getMainLooper()).postDelayed(()->injectLocalGroup(),1400);}
                if(autoRead&&!autoReadDone){autoReadDone=true;
                    new Handler(Looper.getMainLooper()).postDelayed(()->readQuota(),900);}
                if(silentQuota&&!silentDone){silentDone=true;
                    new Handler(Looper.getMainLooper()).postDelayed(()->readQuotaSilent(),1600);}
                if(quotaPageMode&&!quotaPageDone){
                    statusView.setText("一键更新：正在打开通用设置/使用情况读取额度…");
                    handler.postDelayed(()->quotaPageStep(),1200);}
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            @Override public boolean onCreateWindow(WebView v,boolean isDialog,boolean isUserGesture,Message resultMsg){
                // 登录弹窗（OAuth 等）在本页打开，避免点了没反应/白屏
                WebView.HitTestResult hr=v.getHitTestResult();
                String extra=hr!=null?hr.getExtra():null;
                if(extra!=null&&(extra.startsWith("http://")||extra.startsWith("https://"))){v.loadUrl(extra);return true;}
                WebView popup=new WebView(BrowserActivity.this);
                popup.getSettings().setJavaScriptEnabled(true); popup.getSettings().setDomStorageEnabled(true);
                popup.setWebViewClient(new WebViewClient(){
                    @Override public boolean shouldOverrideUrlLoading(WebView pv,WebResourceRequest req){
                        String u=req.getUrl().toString();
                        if(u.startsWith("http://")||u.startsWith("https://")){web.loadUrl(u);return true;}
                        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(u)));}catch(Exception ignored){}
                        return true;
                    }
                });
                WebView.WebViewTransport t=(WebView.WebViewTransport)resultMsg.obj; t.setWebView(popup);
                resultMsg.sendToTarget(); return true;
            }
            @Override public void onProgressChanged(WebView v,int p){
                progress.setVisibility(p>=100?View.GONE:View.VISIBLE); progress.setProgress(p);
            }
            @Override public boolean onShowFileChooser(WebView v,ValueCallback<Uri[]> cb,FileChooserParams params){
                if(fileCallback!=null)fileCallback.onReceiveValue(null);
                fileCallback=cb;
                Intent it;
                try{ it=params.createIntent(); }
                catch(Exception e){ it=new Intent(Intent.ACTION_GET_CONTENT); it.setType("*/*"); }
                it.addCategory(Intent.CATEGORY_OPENABLE);
                try{ startActivityForResult(Intent.createChooser(it,"选择文件"),1001); }
                catch(Exception e){ fileCallback=null; return false; }
                return true;
            }
            @Override public void onPermissionRequest(final PermissionRequest req){
                runOnUiThread(()->{
                    List<String> want=new ArrayList<>();
                    for(String r:req.getResources()){
                        if(PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r))want.add(r);
                        if(PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r))want.add(r);
                    }
                    if(want.isEmpty()){req.deny();return;}
                    boolean micOk=checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        ==android.content.pm.PackageManager.PERMISSION_GRANTED;
                    if(micOk){ req.grant(want.toArray(new String[0])); }
                    else{
                        pendingPermission=req;
                        requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},1002);
                    }
                });
            }
        });
        FrameLayout frame=new FrameLayout(this);
        frame.addView(web,new FrameLayout.LayoutParams(-1,-1));
        errorPanel=new LinearLayout(this); errorPanel.setOrientation(LinearLayout.VERTICAL);
        errorPanel.setGravity(Gravity.CENTER); errorPanel.setPadding(dp(24),dp(24),dp(24),dp(24));
        errorPanel.setBackgroundColor(UiTokens.surfaceContainerLow(dark)); errorPanel.setVisibility(View.GONE);
        TextView et=new TextView(this); et.setText("⚠ 打不开 muse.ai"); et.setTextSize(UiTokens.textSize(19));
        et.setTypeface(Typeface.DEFAULT_BOLD); et.setTextColor(UiTokens.primaryText(dark)); et.setGravity(Gravity.CENTER);
        errorPanel.addView(et);
        errorText=new TextView(this); errorText.setTextSize(UiTokens.textSize(14)); errorText.setTextColor(UiTokens.onSurfaceVariant(dark));
        errorText.setGravity(Gravity.CENTER); errorText.setPadding(0,dp(12),0,dp(18));
        errorPanel.addView(errorText);
        Button retry=barBtn("↻ 重新加载"); retry.setOnClickListener(v->retryLoad());
        errorPanel.addView(retry,new LinearLayout.LayoutParams(dp(220),dp(48)));
        Button ext2=barBtn("用外部浏览器打开"); ext2.setOnClickListener(v->openExternal());
        LinearLayout.LayoutParams e2=new LinearLayout.LayoutParams(dp(220),dp(48)); e2.topMargin=dp(10);
        errorPanel.addView(ext2,e2);
        Button copy=barBtn("复制链接"); copy.setOnClickListener(v->{
            ClipboardManager cb=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            cb.setPrimaryClip(ClipData.newPlainText("url",currentUrl==null||currentUrl.isEmpty()?homeUrl:currentUrl));
            Toast.makeText(this,"链接已复制",Toast.LENGTH_SHORT).show();});
        LinearLayout.LayoutParams e3=new LinearLayout.LayoutParams(dp(220),dp(48)); e3.topMargin=dp(10);
        errorPanel.addView(copy,e3);
        frame.addView(errorPanel,new FrameLayout.LayoutParams(-1,-1));
        root.addView(frame,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        // 串号防护：复用旧槽位/归属不一致时，先确认清除旧登录再加载，不直接进旧账号
        int slotNo=slotNumber();
        boolean needPrompt=quotaMode()&&slotNo>0&&accountId>0&&
            (SlotOwnership.needsClearPrompt(SlotLedger.pendingClearFor(this,slotNo),accountId)
             ||SlotOwnership.ownerMismatch(SlotLedger.ownerOf(this,slotNo),accountId));
        if(needPrompt&&b==null){
            final String loadUrl=url;
            statusView.setText("检测到槽位旧登录，等待确认…");
            new AlertDialog.Builder(this,dlgTheme()).setTitle("这个槽位以前用过")
                .setMessage("「"+accountName+"」分配的是槽位"+slotNo+"，这个槽位以前登录过别的账号，"
                    +"直接打开会看到旧账号和它的聊天记录。\n\n清除旧登录后打开，就是干净的新账号；"
                    +"保留旧登录打开，看到的还是旧账号。")
                .setPositiveButton("清除旧登录并打开",(d,w)->{
                    clearSlotLogin();
                    SlotLedger.resolve(this,slotNo,accountId);
                    loadWithLang(loadUrl);
                })
                .setNeutralButton("保留旧登录打开",(d,w)->{
                    SlotLedger.resolve(this,slotNo,accountId);
                    loadWithLang(loadUrl);
                })
                .setNegativeButton("取消",(d,w)->finishWithResult())
                .setCancelable(false).show();
            return;
        }
        if(b==null)loadWithLang(url);
        else if(web.restoreState(b)==null||web.getUrl()==null)loadWithLang(url);
    }
    int slotNumber(){
        String s=suffix();
        if(s!=null&&s.startsWith("slot")){
            try{return Integer.parseInt(s.substring(4));}catch(Exception ignored){}
        }
        return 0;
    }
    /** 只清本槽位进程的网页登录（Cookie/站点数据/缓存），不动其他账号。 */
    void clearSlotLogin(){
        try{WebStorage.getInstance().deleteAllData();}catch(Exception ignored){}
        try{if(web!=null){web.clearCache(true);web.clearHistory();web.clearFormData();}}catch(Exception ignored){}
        try{
            CookieManager cm=CookieManager.getInstance();
            cm.removeAllCookies(v->cm.flush());
            cm.removeSessionCookies(null);
        }catch(Exception ignored){}
    }
    // 额度接口直读：本槽位进程内取 Cookie 查询，不加载页面；Cookie 不落盘不外发
    void runQuotaApi(){
        quotaApiMode=true; quotaStartAt=System.currentTimeMillis();
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);root.setBackgroundColor(UiTokens.browserSurface(dark));root.setPadding(dp(28),dp(28),dp(28),dp(28));
        TextView t=new TextView(this);t.setText("正在读取「"+accountName+"」额度…");
        t.setTextSize(UiTokens.textSize(17));t.setTypeface(Typeface.DEFAULT_BOLD);t.setTextColor(UiTokens.primaryText(dark));t.setGravity(Gravity.CENTER);
        root.addView(t);
        ProgressBar pb=new ProgressBar(this);pb.setIndeterminate(true);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(44),dp(44));lp.topMargin=dp(18);lp.gravity=Gravity.CENTER_HORIZONTAL;
        root.addView(pb,lp);
        quotaSubView=new TextView(this);
        quotaSubView.setText("接口直读：先等登录状态加载，再鉴权查额度；网络/服务器异常自动重试，读不到明示原因");
        quotaSubView.setTextSize(UiTokens.textSize(13));quotaSubView.setTextColor(UiTokens.onSurfaceVariant(dark));quotaSubView.setGravity(Gravity.CENTER);
        quotaSubView.setPadding(0,dp(14),0,0);
        root.addView(quotaSubView);
        Button cancel=new Button(this);cancel.setText("取消读取（停止全部）");
        cancel.setTextColor(UiTokens.ON_PRIMARY);cancel.setTextSize(UiTokens.textSize(15));cancel.setAllCaps(false);
        cancel.setBackground(bg(UiTokens.DANGER,16));cancel.setMinHeight(0);cancel.setMinimumHeight(0);
        cancel.setOnClickListener(v->finishQuota("已取消读取",true));
        LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(-1,dp(52));cl.topMargin=dp(22);
        root.addView(cancel,cl);
        setContentView(root);
        // 槽位进程内看门狗：55秒没读完强制断开并明示失败返回，不卡死在本页
        quotaWatchdog=()->finishQuota("读取超时（55秒没获取到信息），已跳过",false);
        handler.postDelayed(quotaWatchdog,55000);
        quotaHandle=new QuotaApi.Handle();
        final QuotaApi.Handle handle=quotaHandle;
        // 槽位进程可能是冷启动：没建过 WebView 时 CookieManager 读不到已存 Cookie，
        // 且 Chromium Cookie 库是异步加载的，建完 WebView 立刻读常为空（旧版全失败
        // 根因之一）。先在主线程建隐藏 WebView 初始化本槽位数据目录，线程里轮询等
        // Cookie 出现（最多5秒）再发请求。
        try{web=new WebView(this);CookieManager.getInstance().setAcceptCookie(true);}catch(Exception ignored){}
        new Thread(()->{
            String cookie=""; long waitEnd=System.currentTimeMillis()+5000;
            while(true){
                try{String cc=CookieManager.getInstance().getCookie("https://muse.ai/");
                    if(cc!=null&&!cc.trim().isEmpty()){cookie=cc;break;}}catch(Exception ignored){}
                if(handle.isCancelled()){cookie="";break;}
                if(System.currentTimeMillis()>=waitEnd)break;
                runOnUiThread(()->{if(!quotaFinished&&quotaSubView!=null)
                    quotaSubView.setText("正在等本槽位登录状态加载…（冷启动最多等5秒）");});
                try{Thread.sleep(300);}catch(Exception ignored){}
            }
            if(handle.isCancelled())return; // 取消出口已返回结果
            if(cookie.trim().isEmpty()){
                runOnUiThread(()->finishQuota("该槽位未登录：等了5秒仍无登录 Cookie，请打开这个账号登录后再读",false));
                return;
            }
            final long deadline=System.currentTimeMillis()+45000;
            org.json.JSONObject r=QuotaApi.fetch(handle,cookie,proxyNote,"",fpLang,deadline,
                st->runOnUiThread(()->{if(!quotaFinished&&quotaSubView!=null){
                    long sec=(System.currentTimeMillis()-quotaStartAt)/1000;
                    quotaSubView.setText(st+"（已等 "+sec+" 秒，网络/服务器异常会自动重试）");}}),
                sc->{try{CookieManager.getInstance().setCookie("https://muse.ai/",sc,
                    v->CookieManager.getInstance().flush());}catch(Exception ignored){}});
            runOnUiThread(()->{
                if(quotaFinished)return; // 已取消/超时返回，迟到结果丢弃
                quotaFinished=true;
                if(quotaWatchdog!=null)handler.removeCallbacks(quotaWatchdog);
                boolean hasData=r.optBoolean("ok")&&(r.has("used")||r.has("extra")||r.has("reset")
                    ||r.has("topupBalance")||r.optBoolean("unlimited",false));
                if(hasData){
                    if(r.has("used"))resultData.putExtra("used",r.optInt("used"));
                    if(r.optBoolean("unlimited",false))resultData.putExtra("unlimited",true);
                    if(r.has("extra"))resultData.putExtra("extra",r.optDouble("extra"));
                    if(r.has("reset"))resultData.putExtra("reset",r.optLong("reset"));
                    if(r.has("plan"))resultData.putExtra("plan",r.optString("plan"));
                    if(r.has("topupBalance"))resultData.putExtra("topupRaw",r.optDouble("topupBalance"));
                }else{
                    resultData.putExtra("quotaError",r.optBoolean("ok")
                        ?"额度接口返回了但没有用量数据（网站可能改版）"
                        :r.optString("error","额度接口读取失败"));
                    resultData.putExtra("quotaSource","api-failed");
                }
                writeQuotaFile(r,hasData);
                finishWithResult();
            });
        }).start();
    }
    // 结果写 quota_<suffix>.txt 供叠话汇总：成功失败都写（失败明示，不留旧数冒充），原子替换
    void writeQuotaFile(org.json.JSONObject r,boolean ok){
        try{org.json.JSONObject q=new org.json.JSONObject();
            if(ok){
                if(r.has("used"))q.put("used",r.optInt("used"));
                if(r.optBoolean("unlimited",false))q.put("unlimited",true);
                if(r.has("extra"))q.put("extra",r.optDouble("extra"));
                if(r.has("reset"))q.put("reset",r.optLong("reset"));
                if(r.has("plan"))q.put("plan",r.optString("plan"));
                q.put("source","api");
            }else{
                q.put("source","api-failed");
                q.put("error",resultData.getStringExtra("quotaError"));
            }
            q.put("ts",System.currentTimeMillis());
            java.io.File f=new java.io.File(getFilesDir(),"quota_"+suffix()+".txt");
            java.io.File tmp=new java.io.File(getFilesDir(),"quota_"+suffix()+".tmp."+System.nanoTime());
            java.io.FileOutputStream os=new java.io.FileOutputStream(tmp);
            os.write(q.toString().getBytes("UTF-8"));os.close();
            if(!tmp.renameTo(f)){f.delete();tmp.renameTo(f);}
        }catch(Exception ignored){}
    }
    // 取消/超时统一出口：只取消自己这次读取，带失败原因返回，只执行一次。
    // userCancel=true 时额度页停止整个队列（旧版取消一个还会继续读下一个，用户被困住）。
    void finishQuota(String error,boolean userCancel){
        if(quotaFinished)return; quotaFinished=true;
        if(quotaWatchdog!=null)handler.removeCallbacks(quotaWatchdog);
        if(quotaHandle!=null)quotaHandle.cancel();
        resultData.putExtra("quotaError",error); resultData.putExtra("quotaSource","api-failed");
        if(userCancel)resultData.putExtra("quotaCancelled",true);
        try{org.json.JSONObject q=new org.json.JSONObject();
            q.put("source","api-failed");q.put("error",error);q.put("ts",System.currentTimeMillis());
            java.io.File f=new java.io.File(getFilesDir(),"quota_"+suffix()+".txt");
            java.io.File tmp=new java.io.File(getFilesDir(),"quota_"+suffix()+".tmp."+System.nanoTime());
            java.io.FileOutputStream os=new java.io.FileOutputStream(tmp);
            os.write(q.toString().getBytes("UTF-8"));os.close();
            if(!tmp.renameTo(f)){f.delete();tmp.renameTo(f);}
        }catch(Exception ignored){}
        finishWithResult();
    }
    void loadWithLang(String u){
        if(fpLang!=null&&!fpLang.trim().isEmpty()){
            java.util.Map<String,String> h=new java.util.HashMap<>();
            h.put("Accept-Language",fpLang.trim());
            web.loadUrl(u,h);
        }else web.loadUrl(u);
    }
    void armLoadTimeout(){
        disarmLoadTimeout();
        loadTimeout=()->{ if(!pageFinished)showError("加载超过 20 秒还没打开。\n网络可能不通或登录页被拦截，请重试，或用外部浏览器打开。"); };
        handler.postDelayed(loadTimeout,20000);
    }
    void disarmLoadTimeout(){ if(loadTimeout!=null)handler.removeCallbacks(loadTimeout); }
    void showError(String msg){
        runOnUiThread(()->{ disarmLoadTimeout(); spinner.setVisibility(View.GONE); progress.setVisibility(View.GONE);
            statusView.setText("打不开 · 可重试或用浏览器打开");
            if(errorText!=null)errorText.setText(msg);
            if(errorPanel!=null)errorPanel.setVisibility(View.VISIBLE); });
    }
    void hideError(){ if(errorPanel!=null)errorPanel.setVisibility(View.GONE); }
    void retryLoad(){
        hideError(); pageFinished=false; spinner.setVisibility(View.VISIBLE);
        statusView.setText("重新加载中…");
        String u=web.getUrl();
        if(u==null||u.isEmpty()||"about:blank".equals(u))web.loadUrl(homeUrl); else web.reload();
        armLoadTimeout();
    }
    void openExternal(){
        String u=currentUrl==null||currentUrl.isEmpty()||"about:blank".equals(currentUrl)?homeUrl:currentUrl;
        try{ startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(u))); }
        catch(Exception e){ Toast.makeText(this,"没找到浏览器，请复制链接手动打开",Toast.LENGTH_LONG).show(); }
    }
    @Override protected void onPause(){ super.onPause(); CookieManager.getInstance().flush(); if(web!=null)web.onPause(); }
    @Override protected void onResume(){ super.onResume(); if(web!=null)web.onResume(); }
    @Override protected void onDestroy(){ if(quotaWatchdog!=null)handler.removeCallbacks(quotaWatchdog);
        if(quotaApiMode&&!quotaFinished&&quotaHandle!=null)quotaHandle.cancel();
        if(web!=null){try{web.stopLoading();web.destroy();}catch(Exception ignored){} web=null;} super.onDestroy(); }
    String hostOf(String u){
        try{String h=Uri.parse(u).getHost(); return h==null?u:h;}catch(Exception e){return u;}
    }
    Button barBtn(String t){
        Button b=new Button(this); b.setText(t); b.setTextColor(UiTokens.primaryText(dark)); b.setTextSize(UiTokens.textSize(14));
        b.setAllCaps(false); b.setSingleLine(true); b.setIncludeFontPadding(false); b.setGravity(Gravity.CENTER); b.setBackground(bg(UiTokens.surfaceContainerLowest(dark),16)); b.setPadding(dp(14),0,dp(14),0);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(0); b.setMinimumHeight(0); b.setStateListAnimator(null); b.setElevation(0); return b;
    }
    @Override protected void onSaveInstanceState(Bundle out){ super.onSaveInstanceState(out); if(web!=null)web.saveState(out); }
    @Override protected void onActivityResult(int req,int res,Intent data){
        super.onActivityResult(req,res,data);
        if(req==1001){
            if(fileCallback!=null){
                fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res,data));
                fileCallback=null;
            }
        }
    }
    @Override public void onRequestPermissionsResult(int req,String[] perms,int[] grants){
        super.onRequestPermissionsResult(req,perms,grants);
        if(req==1002&&pendingPermission!=null){
            boolean ok=grants.length>0&&grants[0]==android.content.pm.PackageManager.PERMISSION_GRANTED;
            if(ok){
                List<String> want=new ArrayList<>();
                for(String r:pendingPermission.getResources())
                    if(PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(r)||PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r))want.add(r);
                pendingPermission.grant(want.toArray(new String[0]));
            } else pendingPermission.deny();
            pendingPermission=null;
        }
    }
    @Override public void onBackPressed(){
        if(quotaApiMode){finishQuota("已取消读取",true);return;}
        if(web!=null&&web.canGoBack())web.goBack(); else finishWithResult();
    }
    void finishWithResult(){ setResult(RESULT_OK,resultData); finish(); }

    // 一键更新走与手动相同的成功路径：打开账号页→自动进通用设置/使用情况→页面文字解析。
    // 旧版走 QuotaApi server action 直读，从未成功；手动进设置页能刷新，故一键改走页面。
    void quotaPageStep(){
        if(quotaPageDone||web==null)return;
        quotaPageTries++;
        String js="(function(){"
            +"function txt(e){return ((e.innerText||e.textContent||'')+'').trim();}"
            +"function clickText(words){var els=document.querySelectorAll('button,a,[role=button],[role=menuitem],[role=tab],li,div,span');"
            +"for(var i=0;i<els.length;i++){var t=txt(els[i]);if(t.length>24)continue;"
            +"for(var j=0;j<words.length;j++){if(t===words[j]||t.indexOf(words[j])===0){els[i].click();return words[j];}}}return '';}"
            +"var body=document.body?document.body.innerText:'';"
            +"var clicked='';"
            +"if(body.indexOf('使用情况')<0&&body.indexOf('Usage')<0){clicked=clickText(['设置','Settings','通用设置','General settings','通用','General']);}"
            +"else{clicked=clickText(['使用情况','Usage','通用','General']);}"
            +"return JSON.stringify({clicked:clicked,url:location.href,text:body.slice(0,12000)});})()";
        web.evaluateJavascript(js,value->{
            if(quotaPageDone)return;
            String raw=unquote(value); String text=raw; String clicked="";
            try{org.json.JSONObject o=new org.json.JSONObject(raw);text=o.optString("text","");clicked=o.optString("clicked","");}catch(Exception ignored){}
            StringBuilder found=new StringBuilder();
            Integer used=parseUsed(text,found); Double extra=parseExtra(text,found);
            Long reset=parseResetDate(text,found); double weekly=QuotaMath.parseWeeklyYi(text);
            boolean hasQuota=(used!=null&&(extra!=null||weekly>0||text.contains("使用情况")||text.contains("Usage")))
                ||(extra!=null&&weekly>0);
            if(hasQuota){
                quotaPageDone=true;
                if(used!=null)resultData.putExtra("used",used.intValue());
                if(extra!=null)resultData.putExtra("extra",extra.doubleValue());
                if(reset!=null)resultData.putExtra("reset",reset.longValue());
                if(weekly>0)resultData.putExtra("weeklyYi",weekly);
                resultData.putExtra("quotaSource","page");
                // 同步写 quota 文件供叠话汇总（与手动页面读取同一解析）
                try{org.json.JSONObject q=new org.json.JSONObject();
                    if(used!=null)q.put("used",used.intValue());
                    if(extra!=null)q.put("extra",extra.doubleValue());
                    if(reset!=null)q.put("reset",reset.longValue());
                    if(weekly>0)q.put("weeklyYi",weekly);
                    q.put("ts",System.currentTimeMillis());q.put("source","page");
                    java.io.File f=new java.io.File(getFilesDir(),"quota_"+suffix()+".txt");
                    java.io.File tmp=new java.io.File(getFilesDir(),"quota_"+suffix()+".tmp."+System.nanoTime());
                    java.io.FileOutputStream os=new java.io.FileOutputStream(tmp);
                    os.write(q.toString().getBytes("UTF-8"));os.close();
                    if(!tmp.renameTo(f)){f.delete();tmp.renameTo(f);}
                }catch(Exception ignored){}
                Toast.makeText(this,"额度已读取，正在返回…",Toast.LENGTH_SHORT).show();
                handler.postDelayed(()->finishWithResult(),400);
                return;
            }
            if(quotaPageTries>=28){ // 约55秒
                quotaPageDone=true;
                String reason;
                String low=text.toLowerCase(Locale.ROOT);
                if(low.contains("sign in")||low.contains("log in")||text.contains("登录"))
                    reason="账号未登录或登录已过期：页面停在登录处，请打开账号重新登录后再一键更新";
                else if(text.trim().isEmpty())
                    reason="页面没有加载出内容（网络/代理不通），通用设置页打不开";
                else
                    reason="已打开账号页并尝试进入通用设置/使用情况，但页面没显示用量数字（最后点击："
                        +(clicked.isEmpty()?"未找到设置入口":clicked)+"，页面开头："
                        +text.replaceAll("\\s+"," ").substring(0,Math.min(80,text.length()))+"）";
                resultData.putExtra("quotaError",reason);
                resultData.putExtra("quotaSource","page-failed");
                try{org.json.JSONObject q=new org.json.JSONObject();
                    q.put("ok",false);q.put("error",reason);
                    q.put("ts",System.currentTimeMillis());q.put("source","page-failed");
                    java.io.File f=new java.io.File(getFilesDir(),"quota_"+suffix()+".txt");
                    java.io.File tmp=new java.io.File(getFilesDir(),"quota_"+suffix()+".tmp."+System.nanoTime());
                    java.io.FileOutputStream os=new java.io.FileOutputStream(tmp);
                    os.write(q.toString().getBytes("UTF-8"));os.close();
                    if(!tmp.renameTo(f)){f.delete();tmp.renameTo(f);}
                }catch(Exception ignored){}
                finishWithResult();return;
            }
            if(statusView!=null)statusView.setText("一键更新：正在进入通用设置/使用情况…（第"+quotaPageTries+"次）");
            handler.postDelayed(()->quotaPageStep(),2000);
        });
    }
    // ---------- 读取额度 ----------
    void readQuota(){
        Toast.makeText(this,"正在读取当前页面…",Toast.LENGTH_SHORT).show();
        web.evaluateJavascript("(function(){return document.body?document.body.innerText:'';})()",value->{
            String text=unquote(value);
            parseAndShow(text);
        });
    }
    String unquote(String v){
        if(v==null||"null".equals(v))return "";
        try{ return new org.json.JSONArray("["+v+"]").optString(0,""); }
        catch(Exception e){ return v; }
    }
    void parseAndShow(String text){
        Integer used=null; Double extra=null; Long reset=null; double weekly=0;
        StringBuilder found=new StringBuilder();
        if(text!=null&&!text.isEmpty()){
            used=parseUsed(text,found);
            extra=parseExtra(text,found);
            reset=parseResetDate(text,found);
            weekly=QuotaMath.parseWeeklyYi(text);
        }
        if(used==null&&extra==null&&reset==null){
            new AlertDialog.Builder(this,dlgTheme()).setTitle("没读到额度")
                .setMessage("当前页面里没找到百分比/词元/重置日期。请先在页面里打开「设置 → 使用情况」，等用量显示出来，再点顶部「读取额度」。也可以回看板点卡片「更新」手动填写。")
                .setPositiveButton("知道了",null)
                .setNeutralButton("再读一次",(d,w)->readQuota()).show();
            return;
        }
        StringBuilder sb=new StringBuilder("解析预览（保存前请核对）：\n");
        if(used!=null)sb.append("· ").append(QuotaMath.line(used,weekly,extra==null?0:extra)).append("\n");
        if(extra!=null)sb.append("· 赠送额度 ").append(trimNum(extra)).append(" 亿\n");
        if(weekly>0)sb.append("· 周额度 ").append(trimNum(weekly)).append(" 亿\n");
        if(reset!=null)sb.append("· 重置 ").append(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.CHINA).format(new Date(reset))).append("\n");
        if(found.length()>0)sb.append("\n页面原文依据：\n").append(found);
        sb.append("\n保存到「").append(accountName).append("」卡片？");
        final Integer fUsed=used; final Double fExtra=extra; final Long fReset=reset; final double fWeekly=weekly;
        new AlertDialog.Builder(this,dlgTheme()).setTitle("读取额度").setMessage(sb.toString())
            .setPositiveButton("保存到卡片",(d,w)->{
                if(fUsed!=null)resultData.putExtra("used",fUsed.intValue());
                if(fExtra!=null)resultData.putExtra("extra",fExtra.doubleValue());
                if(fReset!=null)resultData.putExtra("reset",fReset.longValue());
                if(fWeekly>0)resultData.putExtra("weeklyYi",fWeekly);
                resultData.putExtra("quotaSource","page");
                Toast.makeText(this,"已暂存，返回看板后生效",Toast.LENGTH_SHORT).show();
                finishWithResult();
            })
            .setNeutralButton("再读一次",(d,w)->readQuota())
            .setNegativeButton("不保存",null).show();
    }
    String snippet(String text,int at){
        int a=Math.max(0,at-18), b=Math.min(text.length(),at+30);
        return text.substring(a,b).replaceAll("\\s+"," ").trim();
    }
    Integer parseUsed(String text,StringBuilder found){
        // 1) 已用/used/usage 附近的 %
        Matcher m=Pattern.compile("(?i)(已用|使用|used|usage)[^%]{0,24}?(\\d{1,3})\\s*%").matcher(text);
        if(m.find()){int p=Integer.parseInt(m.group(2)); if(p<=100){found.append("「").append(snippet(text,m.start())).append("」\n"); return p;}}
        // 2) % 后面跟 used/已用
        m=Pattern.compile("(?i)(\\d{1,3})\\s*%\\s*(used|已用)").matcher(text);
        if(m.find()){int p=Integer.parseInt(m.group(1)); if(p<=100){found.append("「").append(snippet(text,m.start())).append("」\n"); return p;}}
        // 3) 剩余/remaining x% -> 已用 = 100-x
        m=Pattern.compile("(?i)(剩余|还剩|remaining|left)[^%]{0,24}?(\\d{1,3})\\s*%").matcher(text);
        if(m.find()){int p=Integer.parseInt(m.group(2)); if(p<=100){found.append("「").append(snippet(text,m.start())).append("」（按剩余换算）\n"); return 100-p;}}
        // 4) 兜底：第一个 0-100 的 %
        m=Pattern.compile("(\\d{1,3})\\s*%").matcher(text);
        while(m.find()){int p=Integer.parseInt(m.group(1)); if(p<=100){found.append("「").append(snippet(text,m.start())).append("」\n"); return p;}}
        return null;
    }
    Double parseExtra(String text,StringBuilder found){
        // 额外/additional/extra/bonus 附近的数字（亿/billion/B/million/万）
        Matcher m=Pattern.compile("(?i)(额外|additional|extra|bonus|奖励)[^\\d]{0,30}?(\\d+(?:\\.\\d+)?)\\s*(亿|billion|million|万|B)?").matcher(text);
        if(m.find()){
            double v=Double.parseDouble(m.group(2)); String unit=m.group(3);
            double yi=toYi(v,unit);
            if(yi>0){found.append("「").append(snippet(text,m.start())).append("」\n"); return yi;}
        }
        m=Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*亿").matcher(text);
        if(m.find()){found.append("「").append(snippet(text,m.start())).append("」\n"); return Double.parseDouble(m.group(1));}
        m=Pattern.compile("(?i)(\\d+(?:\\.\\d+)?)\\s*(billion|million)\\s*(tokens?|词元|符元)?").matcher(text);
        if(m.find()){found.append("「").append(snippet(text,m.start())).append("」\n"); return toYi(Double.parseDouble(m.group(1)),m.group(2));}
        return null;
    }
    double toYi(double v,String unit){
        if(unit==null)return v>=100?v/100000000.0:v; // 裸数字：大数按个，小数按亿
        String u=unit.toLowerCase();
        if(u.equals("亿"))return v;
        if(u.equals("billion")||u.equals("b"))return v*10;
        if(u.equals("million"))return v/100.0;
        if(u.equals("万"))return v/10000.0;
        return v;
    }
    String trimNum(double v){ return v==Math.floor(v)?String.valueOf((long)v):String.valueOf(Math.round(v*10)/10.0); }
    Long parseResetDate(String text,StringBuilder found){
        // 相对时间：3 天后 / in 3 days / 5 小时后
        Matcher rm=Pattern.compile("(\\d+)\\s*天后").matcher(text);
        if(rm.find()){found.append("「").append(snippet(text,rm.start())).append("」\n");
            return System.currentTimeMillis()+Long.parseLong(rm.group(1))*86400000L;}
        rm=Pattern.compile("(?i)in\\s+(\\d+)\\s*days?").matcher(text);
        if(rm.find()){found.append("「").append(snippet(text,rm.start())).append("」\n");
            return System.currentTimeMillis()+Long.parseLong(rm.group(1))*86400000L;}
        rm=Pattern.compile("(\\d+)\\s*小时后").matcher(text);
        if(rm.find()){found.append("「").append(snippet(text,rm.start())).append("」\n");
            return System.currentTimeMillis()+Long.parseLong(rm.group(1))*3600000L;}
        Calendar now=Calendar.getInstance();
        // yyyy-MM-dd HH:mm / yyyy/MM/dd
        Matcher m=Pattern.compile("(20\\d{2})[-/](\\d{1,2})[-/](\\d{1,2})(?:\\s+(\\d{1,2}):(\\d{2}))?").matcher(text);
        if(m.find())return makeDate(Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)),
            m.group(4)==null?0:Integer.parseInt(m.group(4)),m.group(5)==null?0:Integer.parseInt(m.group(5)));
        // yyyy年M月d日
        m=Pattern.compile("(20\\d{2})年(\\d{1,2})月(\\d{1,2})日(?:\\s*(\\d{1,2}):(\\d{2}))?").matcher(text);
        if(m.find())return makeDate(Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)),
            m.group(4)==null?0:Integer.parseInt(m.group(4)),m.group(5)==null?0:Integer.parseInt(m.group(5)));
        // MM月dd日 HH:mm
        m=Pattern.compile("(\\d{1,2})月(\\d{1,2})日(?:\\s*(\\d{1,2}):(\\d{2}))?").matcher(text);
        if(m.find())return makeDate(now.get(Calendar.YEAR),Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),
            m.group(3)==null?0:Integer.parseInt(m.group(3)),m.group(4)==null?0:Integer.parseInt(m.group(4)));
        // MM/dd HH:mm（重置 12/26 11:20 这种）
        m=Pattern.compile("(\\d{1,2})/(\\d{1,2})(?:\\s+(\\d{1,2}):(\\d{2}))?").matcher(text);
        if(m.find()){
            int mo=Integer.parseInt(m.group(1)), da=Integer.parseInt(m.group(2));
            if(mo>=1&&mo<=12&&da>=1&&da<=31)
                return makeDate(now.get(Calendar.YEAR),mo,da,
                    m.group(3)==null?0:Integer.parseInt(m.group(3)),m.group(4)==null?0:Integer.parseInt(m.group(4)));
        }
        // Dec 24 / December 24
        String[] months={"jan","feb","mar","apr","may","jun","jul","aug","sep","oct","nov","dec"};
        m=Pattern.compile("(?i)(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\s+(\\d{1,2})(?:,?\\s+(20\\d{2}))?(?:[^\\d]{0,12}(\\d{1,2}):(\\d{2})\\s*(am|pm)?)?").matcher(text);
        if(m.find()){
            int mo=Arrays.asList(months).indexOf(m.group(1).toLowerCase())+1;
            int yr=m.group(3)==null?now.get(Calendar.YEAR):Integer.parseInt(m.group(3));
            int hh=m.group(4)==null?0:Integer.parseInt(m.group(4));
            if(m.group(6)!=null&&m.group(6).equalsIgnoreCase("pm")&&hh<12)hh+=12;
            if(m.group(6)!=null&&m.group(6).equalsIgnoreCase("am")&&hh==12)hh=0;
            return makeDate(yr,mo,Integer.parseInt(m.group(2)),hh,m.group(5)==null?0:Integer.parseInt(m.group(5)));
        }
        return null;
    }
    Long makeDate(int y,int mo,int d,int h,int mi){
        Calendar c=Calendar.getInstance(); c.clear();
        c.set(y,mo-1,d,h,mi,0);
        long t=c.getTimeInMillis();
        // 日期已过超过 30 天，多半是明年的重置日
        if(t<System.currentTimeMillis()-30L*24*3600*1000){c.add(Calendar.YEAR,1);t=c.getTimeInMillis();}
        return t;
    }

    // 静默读额度：解析后写 quota_<suffix>.txt 供叠话/本地群自动汇总，不弹窗
    void readQuotaSilent(){
        if(web==null)return;
        web.evaluateJavascript("(function(){return document.body?document.body.innerText:'';})()",value->{
            String text=unquote(value);
            if(text==null||text.isEmpty()){if(autoFinish)handler.postDelayed(()->finishWithResult(),500);return;}
            StringBuilder found=new StringBuilder();
            Integer used=parseUsed(text,found); Double extra=parseExtra(text,found); Long reset=parseResetDate(text,found);
            if(used==null&&extra==null&&reset==null){if(autoFinish)handler.postDelayed(()->finishWithResult(),500);return;}
            try{org.json.JSONObject q=new org.json.JSONObject();
                if(used!=null)q.put("used",used.intValue());
                if(extra!=null)q.put("extra",extra.doubleValue());
                if(reset!=null)q.put("reset",reset.longValue());
                q.put("ts",System.currentTimeMillis()); q.put("source","page");
                java.io.File f=new java.io.File(getFilesDir(),"quota_"+suffix()+".txt");
                java.io.File tmp=new java.io.File(getFilesDir(),"quota_"+suffix()+".tmp."+System.nanoTime());
                java.io.FileOutputStream os=new java.io.FileOutputStream(tmp);
                os.write(q.toString().getBytes("UTF-8"));os.close();
                if(!tmp.renameTo(f)){f.delete();tmp.renameTo(f);}
                if(used!=null)resultData.putExtra("used",used.intValue());
                if(extra!=null)resultData.putExtra("extra",extra.doubleValue());
                if(reset!=null)resultData.putExtra("reset",reset.longValue());
            }catch(Exception ignored){}
            if(autoFinish)handler.postDelayed(()->finishWithResult(),500);
        });
    }
    // 每号代理：每槽位独立进程，ProxyController 按进程生效，互不影响
    void applySlotProxy(String proxy){
        if(proxy==null||proxy.trim().isEmpty()){
            try{if(androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.PROXY_OVERRIDE))
                androidx.webkit.ProxyController.getInstance().clearProxyOverride(r->r.run(),()->{});
            }catch(Throwable ignored){}
            proxyStatus="";return;}
        String rule=proxy.trim();
        if(!rule.contains("://"))rule="http://"+rule;
        try{
            if(!androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.PROXY_OVERRIDE)){
                proxyStatus="代理未生效：本机 WebView 不支持 ProxyController（"+rule+"）";return;}
            androidx.webkit.ProxyConfig cfg=new androidx.webkit.ProxyConfig.Builder()
                .addProxyRule(rule).addDirect().build();
            androidx.webkit.ProxyController.getInstance().setProxyOverride(cfg,
                r->r.run(),()->{});
            proxyStatus="代理已生效（本槽位）："+rule;
        }catch(Throwable e){proxyStatus="代理未生效："+e.getClass().getSimpleName()+" "+e.getMessage()+"（"+rule+"）";}
    }
    String jsQuote(String t){return org.json.JSONObject.quote(t==null?"":t);}
    void writeLocalResult(String text){
        try{java.io.File f=new java.io.File(getFilesDir(),"localgroup_"+suffix()+".txt");
            java.io.FileOutputStream os=new java.io.FileOutputStream(f);
            os.write((accountName+"\n"+text).getBytes("UTF-8"));os.close();}catch(Exception ignored){}
    }
    // 本地群：注入预填/自动发送/读回复，结果写文件回本地群页汇总，不假装
    void injectLocalGroup(){
        if(web==null)return;
        if(readReply){
            web.evaluateJavascript("(function(){var t=document.body?document.body.innerText:'';return t.slice(-3000);})()",
                v->{String txt=v==null?"":v;try{txt=new org.json.JSONArray("["+v+"]").optString(0);}catch(Exception ignored){}
                    writeLocalResult("【页面尾部摘录】\n"+txt);
                    Toast.makeText(this,"已摘录页面尾部，回本地群页看汇总",Toast.LENGTH_LONG).show();
                    if(autoFinish)handler.postDelayed(()->finishWithResult(),500);});
            return;
        }
        String js="(function(){var txt="+jsQuote(prefillText)+";"
            +"var el=document.querySelector('textarea')||document.querySelector('[contenteditable=\"true\"]');"
            +"if(!el)return 'no-input';el.focus();"
            +"if(el.tagName==='TEXTAREA'||el.tagName==='INPUT'){var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el),'value');"
            +"if(d&&d.set)d.set.call(el,txt);else el.value=txt;}"
            +"else{document.execCommand('selectAll',false,null);document.execCommand('insertText',false,txt);}"
            +"el.dispatchEvent(new Event('input',{bubbles:true}));"
            +("autoSend"!=null&&autoSend
              ?"var btns=document.querySelectorAll('button');for(var i=btns.length-1;i>=0;i--){var b=btns[i];"
               +"var lab=(b.getAttribute('aria-label')||b.textContent||'').toLowerCase();"
               +"if(!b.disabled&&(lab.indexOf('send')>=0||lab.indexOf('发送')>=0)){b.click();return 'sent';}}return 'filled-no-send-btn';"
              :"return 'filled';")
            +"})()";
        web.evaluateJavascript(js,v->{
            String r=v==null?"":v.replace("\"","");
            String msg="sent".equals(r)?"已自动发送到「"+accountName+"」"
                :"filled".equals(r)?"已预填到「"+accountName+"」，请确认后手动发送"
                :"filled-no-send-btn".equals(r)?"已预填，但没找到发送按钮，请手动点发送"
                :"没找到输入框，请手动粘贴发送（内容已复制到剪贴板）";
            if("no-input".equals(r)){ClipboardManager cb=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                cb.setPrimaryClip(ClipData.newPlainText("localgroup",prefillText));}
            writeLocalResult(msg);
            Toast.makeText(this,msg,Toast.LENGTH_LONG).show();
            if(autoFinish)handler.postDelayed(()->finishWithResult(),700);
        });
    }
}
