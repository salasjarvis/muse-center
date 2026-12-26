package com.musecenter.cardkeyadmin;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.*;

/** 卡密管理手机版：微信式紧凑界面，深浅模式对比度达标，绝不白底白字。版本号单点注入（manifest），界面只读 PackageManager。 */
public class MainActivity extends Activity {
    // 微信式令牌：浅色 #EDEDED 底/白列表，深色 #111 底/#1E1E1E 列表。
    // 所有底色都走令牌，禁止写死浅色底；且必须清掉系统按钮 backgroundTint，
    // 否则深色模式系统染色把深底按钮染成白底、白字看不见（全App逐页根因）。
    static int BG = 0xFFFFFFFF, CARD = 0xFFFFFFFF, LINE = 0xFFD8E8DE;
    static int FIELD = 0xFFFFFFFF, BTNBG = 0xFFFFFFFF, HINT = 0xFF40534A;
    static int TEXT = 0xFF111111, SUB = 0xFF1F2A24, ACCENT = 0xFF048A4C; static boolean DARK=false;
    // 填充按钮用深一档绿/红，白字对比度达标；文字强调色按模式切换。
    static final int FILL = 0xFF048A4C, FILLRED = 0xFFD93A37;
    static int GREEN = 0xFF048A4C, RED = 0xFFC62F2B; // 文字色按深浅切换，保证对比
    static final int GOLD = 0xFF1F2A24, BLUE = 0xFF1F2A24;
    static final String A_LOGIN = Guard.s(324508763,157,168,217,139,121);
    static final String A_LOGOUT = Guard.s(324508764,191,31,36,157,52,28);
    static final String A_STATS = Guard.s(324508765,253,213,39,139,65);
    static final String A_LIST = Guard.s(324508766,68,245,43,181);
    static final String A_REVEAL = Guard.s(324508767,44,96,35,162,181,248);
    static final String A_GEN = Guard.s(324508768,62,114,32,150,74,69,10,57);
    static final String A_VERIFY = Guard.s(324508769,73,13,57,191,47,8);
    static final String A_TVERIFY = Guard.s(324508770,234,174,46,189,42,80,211,115,142,245,236,94);
    static final String A_DELETE = Guard.s(324508771,98,15,51,64,197,255);
    static final String A_ENABLE = Guard.s(324508772,48,245,56,75,139,148);
    static final String A_DISABLE = Guard.s(324508773,9,38,82,65,242,207,82);
    static final String A_UNBIND = Guard.s(324508774,124,74,64,83,239,48);
    static final String A_EXTEND = Guard.s(324508775,201,105,92,87,28,45);
    static final String A_EXPIRY = Guard.s(324508776,143,56,53,89,199,203,252,250,24,211);
    static final String A_NOTE = Guard.s(324508777,188,136,60,76,190,177,221,147);
    static final String A_AUDIT = Guard.s(324508778,211,243,20,124,182);
    static final String A_REACT = Guard.s(324508779,102,177,20,107,63,94,43,93,221,40);
    static final String K_TOKEN = Guard.s(324508761,62,138,216,128,153,120,33,167,165,104,21);
    static final String K_KEYS = Guard.s(324508762,225,81,209,156,137,200,138,78,92,155);

    String username = "", filterStatus = "", searchQ = "", auditQ = "", curPage = "list";
    int pageNum = 1, pageSize = 20;
    final LinkedHashSet<Integer> selected = new LinkedHashSet<>();
    final List<JSONObject> curCards = new ArrayList<>();
    boolean loggedOut = false, batchOpen = false;

    int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }
    GradientDrawable bg(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radius)); d.setStroke(dp(1), LINE); return d;
    }
    GradientDrawable grad(int a, int b, int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, new int[]{a, b});
        d.setCornerRadius(dp(radius)); return d;
    }
    /** 清系统染色+状态动画：底色以令牌为准，深浅都不被系统改白。 */
    static <T extends View> T noTint(T v) { v.setBackgroundTintList(null); v.setStateListAnimator(null); return v; }
    TextView tv(String s, int size, int color, boolean bold) {
        TextView t = new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD); return t;
    }
    EditText input(String hint, boolean password) {
        EditText e = noTint(new EditText(this)); e.setHint(hint); e.setHintTextColor(HINT);
        e.setTextColor(TEXT); e.setTextSize(14); e.setBackground(bg(FIELD, 8));
        e.setPadding(dp(10), dp(6), dp(10), dp(6)); e.setMinHeight(dp(40));
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(6), 0, dp(6)); e.setLayoutParams(lp); return e;
    }
    Button btn(String s, int color) {
        Button b = noTint(new Button(this)); b.setText(s); b.setTextColor(Color.WHITE); b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD); b.setAllCaps(false); b.setBackground(bg(color, 6));
        b.setMinHeight(dp(42)); b.setMinimumHeight(dp(42)); b.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(5), 0, dp(5)); b.setLayoutParams(lp); return b;
    }
    Button flexBtn(String s) {
        Button b = noTint(new Button(this)); b.setText(s);
        b.setTextColor(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_enabled},{}}, new int[]{TEXT, SUB})); b.setTextSize(13);
        b.setAllCaps(false); b.setBackground(bg(BTNBG, 6)); b.setMinHeight(dp(34)); b.setMinimumHeight(dp(34));
        b.setPadding(dp(4), dp(2), dp(4), dp(2)); b.setSingleLine(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1f);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2)); b.setLayoutParams(lp); return b;
    }
    /** 小胶囊筛选：选中深绿底白字，未选令牌底主文字，深浅都看得清。 */
    Button chipBtn(String s, boolean on) {
        Button b = flexBtn(s);
        b.setTextSize(13); b.setMinHeight(dp(30)); b.setMinimumHeight(dp(30));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(30), 1f);
        lp.setMargins(dp(2), dp(2), dp(2), dp(2)); b.setLayoutParams(lp);
        if (on) { b.setBackground(bg(FILL, 15)); b.setTextColor(Color.WHITE); b.setTypeface(Typeface.DEFAULT_BOLD); }
        else { b.setBackground(bg(BTNBG, 15)); b.setTextColor(TEXT); }
        return b;
    }
    /** 彩色填充小按钮：底色与白字成对设置，禁止只改底不改字。 */
    void fillBtn(Button b, int color) { b.setBackground(bg(color, 6)); b.setTextColor(Color.WHITE); b.setTypeface(Typeface.DEFAULT_BOLD); }
    LinearLayout row(Button... bs) {
        LinearLayout r = new LinearLayout(this); r.setOrientation(LinearLayout.HORIZONTAL);
        for (Button b : bs) r.addView(b); return r;
    }
    LinearLayout cardBox() {
        LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(bg(CARD, 8)); c.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(4), 0, dp(4)); c.setLayoutParams(lp); return c;
    }

    /** JSON null 经 optString 会变成字面量 "null"，显示层统一改无/空。 */
    static String clean(String s) {
        if (s == null) return "";
        s = s.trim();
        return ("null".equalsIgnoreCase(s) || "undefined".equalsIgnoreCase(s)) ? "" : s;
    }
    static String cleanOr(String s, String fallback) { String v = clean(s); return v.isEmpty() ? fallback : v; }

    /** 微信式令牌 + 深色模式自适应（固定微信绿，不跟系统动态色）。 */
    void initPalette() {
        int mode = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        DARK = mode == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        if (DARK) { BG=0xFF000000; CARD=0xFF0D0D0D; LINE=0xFF1E3A2A; FIELD=0xFF0D0D0D;
            BTNBG=0xFF0D0D0D; HINT=0xFFB9D8C6; TEXT=0xFFFFFFFF; SUB=0xFFE8F5EE; ACCENT=0xFF2BD47E;
            GREEN=0xFF2BD47E; RED=0xFFFF7A72; }
        else { BG=0xFFFFFFFF; CARD=0xFFFFFFFF; LINE=0xFFD8E8DE; FIELD=0xFFFFFFFF;
            BTNBG=0xFFFFFFFF; HINT=0xFF40534A; TEXT=0xFF111111; SUB=0xFF1F2A24; ACCENT=0xFF048A4C;
            GREEN=0xFF048A4C; RED=0xFFC62F2B; }
        // 不再跟随系统动态强调色，选中态固定微信绿。
    }
    /** 生物识别解锁：设置里开启后，启动先指纹/面容验证，失败回登录页。 */
    void bioGate(Runnable ok) {
        if (!getSharedPreferences("cfg", MODE_PRIVATE).getBoolean("bio_on", false)) { ok.run(); return; }
        try {
            android.hardware.biometrics.BiometricPrompt prompt = new android.hardware.biometrics.BiometricPrompt.Builder(this)
                .setTitle("卡密管理解锁").setSubtitle("指纹 / 面容验证").setNegativeButton("取消", getMainExecutor(), (d,w)->showLogin()).build();
            prompt.authenticate(new android.os.CancellationSignal(), getMainExecutor(),
                new android.hardware.biometrics.BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(android.hardware.biometrics.BiometricPrompt.AuthenticationResult r) { ok.run(); }
                    @Override public void onAuthenticationError(int code, CharSequence msg) { toast("验证未通过：" + msg); showLogin(); }
                });
        } catch (Exception e) { ok.run(); }
    }
    /** 骨架屏占位卡（加载中显示，数据到后增量替换不跳屏）。 */
    View skeletonCard() {
        LinearLayout c = cardBox();
        for (int i=0;i<3;i++){ View v=new View(this); v.setBackground(bg(LINE,4));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(i==0?-1:dp(160),dp(14)); lp.setMargins(0,dp(5),0,dp(5)); v.setLayoutParams(lp); c.addView(v); }
        return c;
    }
    void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    void copy(String label, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText(label, text)); toast("已复制");
    }
    void confirm(String msg, Runnable ok) {
        new AlertDialog.Builder(this).setMessage(msg)
                .setPositiveButton("确定", (d, w) -> ok.run()).setNegativeButton("取消", null).show();
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved); Guard.check(this);
        // 覆盖升级先清旧缓存/旧界面数据（只留账号登录），再建界面，防旧界面残留
        UpgradeClean.onLaunch(this, UpdateChecker.currentCode(this));
        initPalette();
        android.content.SharedPreferences cfg = getSharedPreferences("cfg", MODE_PRIVATE);
        String defaultUrl = Guard.s(324508760,19,246,228,224,245,128,47,118,146,94,27,147,78,64,167,81,101,185,184,55,84,169,37,164,252,231,185,5,244,174,240,12,196,30,121,63,142,103,80,64,45,194,105,227,142,24,163,245,149);
        String savedUrl = cfg.getString("baseUrl", defaultUrl);
        // 服务器从 Cloudflare 切电脑服务器：旧地址自动迁移到新默认，
        // 令牌同为老板令牌，保留不清除，迁移后直接可用。
        if (!cfg.getBoolean("pc_migrated", false)) {
            if (savedUrl != null && (savedUrl.contains("workers.dev") || savedUrl.contains("yzz.me")))
                savedUrl = defaultUrl;
            cfg.edit().putString("baseUrl", savedUrl).putBoolean("pc_migrated", true).apply();
        }
        Api.baseUrl = savedUrl;
        Api.space = cfg.getString("space", "");
        Api.token = SecureStore.get(this, K_TOKEN);
        username = cfg.getString("username", "");
        LinearLayout p = page(false); header(p, "卡密管理", "正在连接服务器…");
        warmup(() -> { if (Api.token.isEmpty()) showLogin(); else bioGate(this::showHome); });
    }

    void warmup(Runnable done) {
        // 电脑服务器无反机器人验证，不再用 WebView 取 Cookie，直接放行。
        if (Api.userAgent == null || Api.userAgent.isEmpty())
            Api.userAgent = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36";
        done.run();
    }

    @Override protected void onResume() {
        super.onResume();
        UpdateChecker.maybeCheck(this);
    }

    /** 页面壳：顶部标题 + 可滚动内容 + 底部导航（登录页无导航） */
    LinearLayout page(boolean nav) {
        LinearLayout outer = new LinearLayout(this); outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(BG);
        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(10), dp(12), dp(10));
        sv.addView(root);
        final float[] touch = new float[2];
        sv.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) { touch[0]=e.getX(); touch[1]=e.getY(); }
            else if (e.getAction() == android.view.MotionEvent.ACTION_UP) {
                float dx=e.getX()-touch[0], dy=e.getY()-touch[1];
                if (sv.getScrollY()==0 && dy>dp(90) && Math.abs(dy)>Math.abs(dx)*1.5f) { go(curPage); return true; }
                if (Math.abs(dx)>dp(90) && Math.abs(dx)>Math.abs(dy)*1.8f) {
                    String[] tabs={"list","gen","stats","audit","test","tokens","settings"};
                    int i=java.util.Arrays.asList(tabs).indexOf(curPage);
                    int n=i+(dx<0?1:-1); if (n>=0 && n<tabs.length) go(tabs[n]);
                    return true;
                }
            }
            return false;
        });
        outer.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));
        if (nav) {
            View div = new View(this); div.setBackgroundColor(LINE);
            outer.addView(div, new LinearLayout.LayoutParams(-1, dp(1)));
            outer.addView(bottomNav());
        }
        setContentView(outer); return root;
    }
    View bottomNav() {
        LinearLayout bar = new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(CARD); bar.setPadding(dp(2), dp(2), dp(2), dp(4));
        String[][] items = {{"列表","list"},{"生成","gen"},{"统计","stats"},{"记录","audit"},{"测试","test"},{"令牌","tokens"},{"设置","settings"}};
        for (String[] it : items) {
            Button b = noTint(new Button(this)); b.setText(it[0]); b.setAllCaps(false); b.setTextSize(12); b.setPadding(0, dp(2), 0, dp(2));
            boolean on = it[1].equals(curPage);
            b.setTextColor(on ? ACCENT : SUB);
            if (on) b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setBackgroundColor(CARD);
            b.setMinHeight(dp(50)); b.setMinimumHeight(dp(50));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.setMargins(dp(2), 0, dp(2), 0); b.setLayoutParams(lp);
            b.setOnClickListener(v -> go(it[1]));
            bar.addView(b);
        }
        return bar;
    }
    void go(String p) {
        curPage = p;
        if ("list".equals(p)) showHome();
        else if ("gen".equals(p)) showGenerate();
        else if ("stats".equals(p)) showStats();
        else if ("audit".equals(p)) showAudit("");
        else if ("test".equals(p)) showTest();
        else if ("tokens".equals(p)) showTokens();
        else showSettings();
    }
    void header(LinearLayout p, String title, String sub) {
        LinearLayout h = new LinearLayout(this); h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        
        LinearLayout col = new LinearLayout(this); col.setOrientation(LinearLayout.VERTICAL);
        col.addView(tv(title, 19, TEXT, true));
        if (sub != null && !sub.isEmpty()) col.addView(tv(sub, 12, SUB, false));
        h.addView(col); p.addView(h);
        View gap = new View(this); gap.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(6))); p.addView(gap);
    }

    /** 软件空间切换：每个软件的卡分开管，选哪个空间列表/生成就操作哪个空间。 */
    void spaceRow(LinearLayout p) {
        String[][] spaces = {{"主空间",""},{"GitHub管理","GitHub管理"},{"手机语音助手","手机语音助手"},
            {"Muse中心","Muse中心"},{"服务器管理","服务器管理"},{"在线软件下载","在线软件下载管理"}};
        LinearLayout row1 = new LinearLayout(this); row1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout row2 = new LinearLayout(this); row2.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < spaces.length; i++) {
            final String v = spaces[i][1];
            Button b = chipBtn(spaces[i][0], v.equals(Api.space));
            b.setOnClickListener(x -> {
                Api.space = v; pageNum = 1; selected.clear();
                getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("space", v).apply();
                toast(v.isEmpty() ? "已切到主空间" : "已切到「" + v + "」空间");
                go(curPage);
            });
            (i < 3 ? row1 : row2).addView(b);
        }
        p.addView(tv("软件空间（卡按软件分开）", 13, SUB, true));
        p.addView(row1); p.addView(row2);
    }

    // ---------- 登录 ----------
    void showLogin() {
        LinearLayout p = page(false); header(p, "卡密管理", "手机版 v" + UpdateChecker.currentName(this) + " · 电脑服务器");
        LinearLayout card = cardBox(); p.addView(card);
        EditText url = input("服务器地址", false); url.setText(Api.baseUrl);
        EditText user = input("账号", false); user.setText(username.isEmpty() ? "owner" : username);
        EditText pass = input("密码（填老板令牌）", true);
        if (loggedOut && !Api.token.isEmpty()) pass.setHint("已保留令牌，可直接点登录");
        EditText totp = input("动态码（未开启可空）", false);
        totp.setInputType(InputType.TYPE_CLASS_NUMBER);
        card.addView(url); card.addView(user); card.addView(pass); card.addView(totp);
        Button login = btn("登录", FILL); card.addView(login);
        TextView msg = tv("", 14, RED, false); card.addView(msg);
        login.setOnClickListener(v -> {
            if (loggedOut && !Api.token.isEmpty() && pass.getText().toString().isEmpty()) {
                loggedOut = false; showHome(); return;
            }
            Api.baseUrl = url.getText().toString().trim();
            getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("baseUrl", Api.baseUrl).apply();
            msg.setText("连接服务器验证中…"); msg.setTextColor(SUB); login.setEnabled(false);
            warmup(() -> {
                msg.setText("登录中…");
                try {
                    String uname = user.getText().toString().trim();
                    if (uname.contains("@")) uname = "owner";
                    JSONObject body = new JSONObject().put("username", uname)
                            .put("password", pass.getText().toString())
                            .put("totp", totp.getText().toString().trim())
                            .put("device", Build.MANUFACTURER + " " + Build.MODEL);
                    Api.token = "";
                    Api.post(A_LOGIN, body, (data, err) -> runOnUiThread(() -> {
                        login.setEnabled(true);
                        if (err != null) { msg.setText(err); msg.setTextColor(RED); return; }
                        if (data.optBoolean("ok")) {
                            Api.token = data.optString("token"); username = data.optString("username");
                            SecureStore.put(this, K_TOKEN, Api.token);
                            getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("username", username).apply();
                            loggedOut = false; curPage = "list"; showHome();
                        } else { msg.setText(data.optString("msg", "登录失败")); msg.setTextColor(RED); }
                    }));
                } catch (Exception e) { login.setEnabled(true); msg.setText("参数错误"); msg.setTextColor(RED); }
            });
        });
    }

    // ---------- 列表 ----------
    void showHome() {
        curPage = "list";
        LinearLayout p = page(true); header(p, "卡密列表", "账号 " + username + " · v" + UpdateChecker.currentName(this)
                + (Api.space.isEmpty() ? " · 主空间" : " · " + Api.space));
        spaceRow(p);
        LinearLayout statRow = new LinearLayout(this); statRow.setOrientation(LinearLayout.HORIZONTAL);
        p.addView(statRow);
        loadStatCards(statRow, true);
        // 搜索
        EditText search = input("搜索前缀 / 备注 / ID", false); search.setText(searchQ);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, -2, 1f);
        slp.setMargins(0, dp(6), dp(6), dp(6)); search.setLayoutParams(slp);
        Button doSearch = flexBtn("搜索"); fillBtn(doSearch, FILL);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(68), dp(40));
        dlp.setMargins(0, dp(6), 0, dp(6)); doSearch.setLayoutParams(dlp);
        doSearch.setOnClickListener(v -> { searchQ = search.getText().toString().trim(); pageNum = 1; showHome(); });
        LinearLayout searchRow = new LinearLayout(this); searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL); searchRow.addView(search); searchRow.addView(doSearch);
        p.addView(searchRow);
        // 状态筛选 + 每页
        String[][] fs = {{"全部",""},{"未使用","unused"},{"已使用","used"},{"已禁用","disabled"}};
        Button[] fbs = new Button[4];
        for (int i = 0; i < 4; i++) {
            final String v = fs[i][1]; fbs[i] = chipBtn(fs[i][0], v.equals(filterStatus));
            fbs[i].setOnClickListener(x -> { filterStatus = v; pageNum = 1; showHome(); });
        }
        p.addView(row(fbs));
        Button s20 = chipBtn("20/页", pageSize == 20), s50 = chipBtn("50/页", pageSize == 50),
               s100 = chipBtn("100/页", pageSize == 100), refresh = chipBtn("刷新", false);
        s20.setOnClickListener(v -> { pageSize = 20; pageNum = 1; showHome(); });
        s50.setOnClickListener(v -> { pageSize = 50; pageNum = 1; showHome(); });
        s100.setOnClickListener(v -> { pageSize = 100; pageNum = 1; showHome(); });
        refresh.setOnClickListener(v -> showHome());
        p.addView(row(s20, s50, s100, refresh));
        // 批量操作默认折叠，点开或勾选后展开，不占屏
        LinearLayout batchBox = cardBox(); p.addView(batchBox);
        LinearLayout batchHead = new LinearLayout(this); batchHead.setOrientation(LinearLayout.HORIZONTAL);
        batchHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView selInfo = tv("", 14, TEXT, true);
        selInfo.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f));
        TextView batchToggle = tv("", 13, ACCENT, false);
        batchHead.addView(selInfo); batchHead.addView(batchToggle); batchBox.addView(batchHead);
        LinearLayout batchBody = new LinearLayout(this); batchBody.setOrientation(LinearLayout.VERTICAL);
        batchBox.addView(batchBody);
        Button selAll = flexBtn("全选本页"), selNone = flexBtn("清空勾选");
        batchBody.addView(row(selAll, selNone));
        Button bCopy = flexBtn("复制所选"), bReact = flexBtn("一键重新启用"), bNote = flexBtn("批量改备注");
        fillBtn(bReact, FILL);
        batchBody.addView(row(bCopy, bReact, bNote));
        Button bExt = flexBtn("延期"), bExp = flexBtn("设到期"), bEn = flexBtn("启用"), bDis = flexBtn("禁用");
        batchBody.addView(row(bExt, bExp, bEn, bDis));
        Button bUnbind = flexBtn("解绑"), bDel = flexBtn("批量删除");
        bDel.setTextColor(RED);
        batchBody.addView(row(bUnbind, bDel));
        Runnable syncSel = () -> {
            selInfo.setText(selected.isEmpty() ? "批量操作" : "批量操作 · 已选 " + selected.size() + " 张");
            boolean open = batchOpen || !selected.isEmpty();
            batchBody.setVisibility(open ? View.VISIBLE : View.GONE);
            batchToggle.setText(open ? "收起 ›" : "展开 ›");
        };
        batchHead.setClickable(true);
        batchHead.setOnClickListener(v -> { batchOpen = !batchOpen; if (!batchOpen) selected.clear(); syncSel.run(); if (!batchOpen) showHome(); });
        syncSel.run();
        selAll.setOnClickListener(v -> { for (JSONObject c : curCards) selected.add(c.optInt("id")); showHome(); });
        selNone.setOnClickListener(v -> { selected.clear(); showHome(); });
        bCopy.setOnClickListener(v -> batchCopy());
        bReact.setOnClickListener(v -> {
            if (selected.isEmpty()) { toast("先勾选卡密"); return; }
            confirm("确定对已选 " + selected.size() + " 张卡一键重新启用？将解绑旧设备、清除禁用、顺延到期。",
                    () -> batchReactivate());
        });
        bNote.setOnClickListener(v -> batchNoteDialog());
        bExt.setOnClickListener(v -> daysDialog("批量延期", d -> batchAct(A_EXTEND, extraDays(d), "延期")));
        bExp.setOnClickListener(v -> dateDialog(d -> batchAct(A_EXPIRY, extraDate(d), "设到期")));
        bEn.setOnClickListener(v -> confirmBatch("启用", () -> batchAct(A_ENABLE, null, "启用")));
        bDis.setOnClickListener(v -> confirmBatch("禁用", () -> batchAct(A_DISABLE, null, "禁用")));
        bUnbind.setOnClickListener(v -> confirmBatch("解绑", () -> batchAct(A_UNBIND, null, "解绑")));
        bDel.setOnClickListener(v -> confirmBatch("删除（不能恢复）", () -> batchAct(A_DELETE, null, "删除")));
        TextView info = tv("加载中…", 12, SUB, false); info.setPadding(dp(2), dp(6), 0, dp(2)); p.addView(info);
        LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL); p.addView(list);
        for (int i=0;i<3;i++) list.addView(skeletonCard());
        Button prev = flexBtn("← 上一页"), next = flexBtn("下一页 →");
        TextView pageInfo = tv("第 " + pageNum + " 页", 15, TEXT, true);
        pageInfo.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams pilp = new LinearLayout.LayoutParams(0, -2, 1f);
        pageInfo.setLayoutParams(pilp);
        LinearLayout prow = new LinearLayout(this); prow.setOrientation(LinearLayout.HORIZONTAL);
        prow.setGravity(Gravity.CENTER_VERTICAL); prow.addView(prev); prow.addView(pageInfo); prow.addView(next);
        p.addView(prow);
        prev.setEnabled(pageNum > 1);
        prev.setOnClickListener(v -> { if (pageNum > 1) { pageNum--; showHome(); } });
        next.setOnClickListener(v -> { pageNum++; showHome(); });
        try {
            JSONObject body = new JSONObject().put("q", searchQ).put("status", filterStatus)
                    .put("page", pageNum).put("size", pageSize);
            final String cacheKey = "cache_list_" + searchQ + "|" + filterStatus + "|" + pageNum + "|" + pageSize;
            Api.post(A_LIST, body, (rawData, err) -> runOnUiThread(() -> {
                JSONObject data = rawData;
                boolean offline = false;
                if (err != null || data == null || !data.optBoolean("ok")) {
                    String m = err != null ? err : data == null ? "" : clean(data.optString("msg"));
                    if (m.contains("登录")) { info.setText("加载失败：" + m); info.setTextColor(RED); showLogin(); return; }
                    String cached = getSharedPreferences("cfg", MODE_PRIVATE).getString(cacheKey, "");
                    if (!cached.isEmpty()) { try { data = new JSONObject(cached); offline = true; } catch (Exception ignored) {} }
                    if (!offline) { list.removeAllViews(); info.setText("加载失败：" + m); info.setTextColor(RED); return; }
                } else {
                    getSharedPreferences("cfg", MODE_PRIVATE).edit().putString(cacheKey, data.toString()).apply();
                }
                JSONArray cards = data.optJSONArray("cards");
                curCards.clear();
                for (int i = 0; cards != null && i < cards.length(); i++) {
                    JSONObject c = cards.optJSONObject(i); if (c != null) curCards.add(c);
                }
                info.setText((offline ? "离线缓存 · " : "") + "本页 " + curCards.size() + " 张 · 第 " + pageNum + " 页（搜索范围最近 500 张）");
                info.setTextColor(SUB);
                next.setEnabled(curCards.size() >= pageSize);
                list.removeAllViews();
                if (curCards.isEmpty()) list.addView(tv("没有符合条件的卡密，去「生成」做一批，或换个搜索词。", 14, SUB, false));
                for (JSONObject c : curCards) list.addView(cardView(c, syncSel));
            }));
        } catch (Exception ignored) {}
    }
    JSONObject extraDays(int d) { try { return new JSONObject().put("days", d); } catch (Exception e) { return new JSONObject(); } }
    JSONObject extraDate(String d) { try { return new JSONObject().put("date", d); } catch (Exception e) { return new JSONObject(); } }
    void confirmBatch(String label, Runnable ok) {
        if (selected.isEmpty()) { toast("先勾选卡密"); return; }
        confirm("确定对已选 " + selected.size() + " 张卡" + label + "？", ok);
    }
    void daysDialog(String title, java.util.function.IntConsumer ok) {
        EditText days = input("天数", false);
        days.setInputType(InputType.TYPE_CLASS_NUMBER); days.setText("30");
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0); box.addView(days);
        new AlertDialog.Builder(this).setTitle(title).setView(box)
                .setPositiveButton("确定", (d, w) -> {
                    try { ok.accept(Integer.parseInt(days.getText().toString())); }
                    catch (Exception e) { toast("天数格式错误"); }
                }).setNegativeButton("取消", null).show();
    }
    void dateDialog(java.util.function.Consumer<String> ok) {
        Calendar cal = Calendar.getInstance();
        new DatePickerDialog(this, (view, y, m, d) ->
                ok.accept(String.format(Locale.CHINA, "%04d-%02d-%02d", y, m + 1, d)),
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show();
    }
    void batchNoteDialog() {
        if (selected.isEmpty()) { toast("先勾选卡密"); return; }
        EditText note = input("谁在用（留空清空备注）", false);
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0); box.addView(note);
        new AlertDialog.Builder(this).setTitle("批量改备注（已选 " + selected.size() + " 张）").setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    try { batchAct(A_NOTE, new JSONObject().put("note", note.getText().toString().trim()), "改备注"); }
                    catch (Exception e) { toast("参数错误"); }
                }).setNegativeButton("取消", null).show();
    }
    /** 批量：逐张调用同一接口，汇总成功/失败（与电脑版批量结果一致） */
    void batchAct(String action, JSONObject extra, String label) {
        List<Integer> ids = new ArrayList<>(selected);
        if (ids.isEmpty()) { toast("先勾选卡密"); return; }
        toast("正在" + label + " " + ids.size() + " 张…");
        final int[] idx = {0}, okc = {0};
        final List<String> fails = new ArrayList<>();
        final Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (idx[0] >= ids.size()) {
                runOnUiThread(() -> {
                    toast(label + "完成：成功 " + okc[0] + " 张"
                            + (fails.isEmpty() ? "" : "，失败 " + fails.size() + " 张（"
                            + String.join("；", fails.subList(0, Math.min(3, fails.size()))) + "）"));
                    if (A_DELETE.equals(action)) selected.clear();
                    showHome();
                });
                return;
            }
            int id = ids.get(idx[0]++);
            try {
                JSONObject body = extra == null ? new JSONObject() : new JSONObject(extra.toString());
                body.put("id", id);
                Api.post(action, body, (data, err) -> {
                    if (err == null && data != null && data.optBoolean("ok")) okc[0]++;
                    else fails.add("ID" + id + " " + (err != null ? err : data == null ? "" : data.optString("msg")));
                    step[0].run();
                });
            } catch (Exception e) { fails.add("ID" + id + " 参数错误"); step[0].run(); }
        };
        step[0].run();
    }
    void batchCopy() {
        List<Integer> ids = new ArrayList<>(selected);
        if (ids.isEmpty()) { toast("先勾选卡密"); return; }
        toast("正在读取 " + ids.size() + " 张卡密…");
        final int[] idx = {0};
        final List<String> keys = new ArrayList<>(); final List<String> fails = new ArrayList<>();
        final Runnable[] step = new Runnable[1];
        step[0] = () -> {
            if (idx[0] >= ids.size()) {
                runOnUiThread(() -> {
                    if (!keys.isEmpty()) {
                        copy("卡密", String.join("\n", keys));
                        toast("已复制 " + keys.size() + " 张卡密"
                                + (fails.isEmpty() ? "" : "（" + fails.size() + " 张读不出）"));
                    } else toast("一张都没读出来：" + (fails.isEmpty() ? "未知错误" : fails.get(0)));
                });
                return;
            }
            int id = ids.get(idx[0]++);
            try {
                Api.post(A_REVEAL, new JSONObject().put("id", id), (data, err) -> {
                    if (err == null && data != null && data.optBoolean("ok") && !data.optString("key").isEmpty()) {
                        keys.add(data.optString("key")); rememberKey(data.optString("key"));
                    } else fails.add(err != null ? err : data == null ? "" : data.optString("msg"));
                    step[0].run();
                });
            } catch (Exception e) { fails.add("参数错误"); step[0].run(); }
        };
        step[0].run();
    }
    void batchReactivate() {
        try {
            JSONArray ids = new JSONArray();
            for (int id : selected) ids.put(id);
            Api.post(A_REACT, new JSONObject().put("ids", ids), (data, err) -> runOnUiThread(() -> {
                if (err != null) { toast("批量重新启用失败：" + err); return; }
                if (data != null && data.optBoolean("ok")) {
                    toast("批量一键重新启用成功"); showHome();
                } else {
                    JSONArray results = data == null ? null : data.optJSONArray("results");
                    if (results != null && results.length() > 0) {
                        int okc = 0; StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < results.length(); i++) {
                            JSONObject r = results.optJSONObject(i); if (r == null) continue;
                            if (r.optBoolean("ok")) okc++;
                            sb.append(r.optBoolean("ok") ? "✅ ID " : "❌ ID ").append(r.optInt("id"))
                              .append(r.optBoolean("ok") ? " 成功" : " 失败：" + r.optString("msg")).append("\n");
                        }
                        new AlertDialog.Builder(this).setTitle("批量重新启用结果")
                                .setMessage("成功 " + okc + " 张，失败 " + (results.length() - okc) + " 张\n" + sb)
                                .setPositiveButton("确定", (d, w) -> showHome()).show();
                    } else toast("批量重新启用失败：" + (data == null ? "服务器无响应" : data.optString("msg", "操作失败")));
                }
            }));
        } catch (Exception e) { toast("参数错误"); }
    }

    boolean isExpired(JSONObject c) {
        String exp = c.optString("expires_at");
        if (exp.isEmpty()) return false;
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
            f.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
            return f.parse(exp).getTime() < System.currentTimeMillis();
        } catch (Exception e) { return false; }
    }
    String statusCn(JSONObject c) {
        if ("disabled".equals(c.optString("status"))) return "已禁用";
        if (isExpired(c)) return "已过期";
        return "used".equals(c.optString("status")) ? "已使用" : "未使用";
    }
    View cardView(JSONObject c, Runnable syncSel) {
        LinearLayout card = cardBox();
        int id = c.optInt("id"); String status = c.optString("status");
        String scn = statusCn(c);
        int color = "已禁用".equals(scn) ? RED : "已过期".equals(scn) ? GOLD
                : "已使用".equals(scn) ? BLUE : GREEN;
        LinearLayout head = new LinearLayout(this); head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        CheckBox chk = noTint(new CheckBox(this)); chk.setChecked(selected.contains(id));
        chk.setButtonTintList(android.content.res.ColorStateList.valueOf(ACCENT));
        chk.setOnCheckedChangeListener((b, on) -> { if (on) selected.add(id); else selected.remove(id); syncSel.run(); });
        head.addView(chk);
        TextView title = tv("#" + id + "  " + clean(c.optString("prefix")) + "…", 15, TEXT, true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, -2, 1f); title.setLayoutParams(tlp);
        head.addView(title);
        boolean tagFill = color == GREEN || color == RED;
        TextView tag = tv(" " + scn + " ", 11, tagFill ? Color.WHITE : TEXT, false);
        tag.setBackground(bg(color == GREEN ? FILL : color == RED ? FILLRED : BTNBG, 20));
        tag.setPadding(dp(8), dp(2), dp(8), dp(2));
        head.addView(tag); card.addView(head);
        String note = clean(c.optString("note"));
        TextView noteView = tv(noteText(note), 13, SUB, false);
        noteView.setPadding(0, dp(4), 0, dp(2)); noteView.setClickable(true);
        noteView.setOnClickListener(v -> editNote(id, noteView));
        card.addView(noteView);
        StringBuilder sb = new StringBuilder();
        sb.append("到期：").append(cleanOr(c.optString("expires_at"), "永久"));
        if (c.optInt("days") > 0) sb.append("（").append(c.optInt("days")).append(" 天）");
        sb.append(" · ").append(c.optInt("bound") == 1 ? "已绑定" : "未绑定");
        if (!clean(c.optString("used_at")).isEmpty()) sb.append(" · 首用 ").append(clean(c.optString("used_at")));
        sb.append("\n校验 ").append(c.optInt("verify_count")).append(" 次");
        sb.append(" · 最近 ").append(cleanOr(c.optString("last_seen_at"), "无"));
        sb.append(" · 创建 ").append(cleanOr(c.optString("created_at"), "无"));
        card.addView(tv(sb.toString(), 12, SUB, false));
        Button copyBtn = flexBtn("复制卡密"); copyBtn.setTextColor(ACCENT); copyBtn.setTypeface(Typeface.DEFAULT_BOLD);
        Button reactivate = flexBtn("重新启用");
        Button noteBtn = flexBtn("备注");
        card.addView(row(copyBtn, reactivate, noteBtn));
        Button ext = flexBtn("延期"), setDate = flexBtn("设到期");
        Button dis = flexBtn("disabled".equals(status) ? "启用" : "禁用");
        Button unbind = flexBtn("解绑");
        Button del = flexBtn("删除"); del.setTextColor(RED);
        card.addView(row(ext, setDate, dis, unbind, del));
        copyBtn.setOnClickListener(v -> copyCard(id, c.optString("prefix")));
        noteBtn.setOnClickListener(v -> editNote(id, noteView));
        del.setOnClickListener(v -> confirm("删除卡密 #" + id + "？删除后不可恢复", () -> act(A_DELETE, id, null)));
        dis.setOnClickListener(v -> {
            if ("disabled".equals(status)) act(A_ENABLE, id, null);
            else confirm("禁用卡密 #" + id + "？", () -> act(A_DISABLE, id, null));
        });
        unbind.setOnClickListener(v -> confirm("解绑设备？原设备令牌同时撤销", () -> act(A_UNBIND, id, null)));
        reactivate.setOnClickListener(v -> confirm(
                "一键重新启用卡密 #" + id + "？\n将解绑旧设备、清除禁用状态、顺延到期，之后可在新设备重新激活。",
                () -> reactivate(id, reactivate)));
        ext.setOnClickListener(v -> daysDialog("延期 #" + id, d -> act(A_EXTEND, id, extraDays(d))));
        setDate.setOnClickListener(v -> dateDialog(d -> act(A_EXPIRY, id, extraDate(d))));
        return card;
    }
    String noteText(String note) {
        return "备注：" + (note == null || note.trim().isEmpty() ? "未填写，点此编辑" : note.trim());
    }
    String noteValue(TextView v) {
        String t = v.getText().toString(), pre = "备注：";
        if (t.startsWith(pre)) t = t.substring(pre.length());
        return "未填写，点此编辑".equals(t) ? "" : t;
    }
    void editNote(int id, TextView noteView) {
        EditText input = input("谁在用", false);
        input.setText(noteValue(noteView)); input.setSelection(input.getText().length());
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0); box.addView(input);
        new AlertDialog.Builder(this).setTitle("备注 #" + id).setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String note = input.getText().toString().trim();
                    try {
                        Api.post(A_NOTE, new JSONObject().put("id", id).put("note", note),
                                (data, err) -> runOnUiThread(() -> {
                                    if (err != null) { toast(err); return; }
                                    if (data != null && data.optBoolean("ok")) {
                                        noteView.setText(noteText(note));
                                        toast(note.isEmpty() ? "备注已清空" : "备注已保存：" + note);
                                    } else toast(data == null ? "保存失败" : data.optString("msg", "保存失败"));
                                }));
                    } catch (Exception e) { toast("参数错误"); }
                }).setNegativeButton("取消", null).show();
    }
    void copyCard(int id, String prefix) {
        String local = knownKey(prefix);
        if (!local.isEmpty()) { copy("卡密", local); toast("已复制卡密 #" + id); return; }
        toast("正在获取卡密…");
        try {
            Api.post(A_REVEAL, new JSONObject().put("id", id), (data, err) -> runOnUiThread(() -> {
                if (err != null) { toast(err); return; }
                if (data != null && data.optBoolean("ok")) {
                    rememberKey(data.optString("key")); copy("卡密", data.optString("key"));
                    toast("已复制卡密 #" + id);
                } else toast(data == null ? "获取失败" : data.optString("msg", "获取失败"));
            }));
        } catch (Exception e) { toast("参数错误"); }
    }
    String knownKey(String prefix) {
        try {
            String raw = SecureStore.get(this, K_KEYS);
            return raw.isEmpty() ? "" : new JSONObject(raw).optString(prefix, "");
        } catch (Exception e) { return ""; }
    }
    void rememberKey(String key) {
        if (key == null || key.length() < 11) return;
        try {
            String raw = SecureStore.get(this, K_KEYS);
            JSONObject map = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            map.put(key.substring(0, 11), key); SecureStore.put(this, K_KEYS, map.toString());
        } catch (Exception ignored) {}
    }
    void act(String action, int id, JSONObject extra) {
        try {
            JSONObject body = extra == null ? new JSONObject() : extra; body.put("id", id);
            Api.post(action, body, (data, err) -> runOnUiThread(() -> {
                if (err != null) { toast(err); return; }
                toast(data.optBoolean("ok") ? "操作成功"
                        + (data.optString("expires_at").isEmpty() ? "" : "，到期 " + data.optString("expires_at"))
                        : data.optString("msg", "失败"));
                if (data.optBoolean("ok")) showHome();
            }));
        } catch (Exception e) { toast("参数错误"); }
    }
    void reactivate(int id, Button btn) {
        btn.setEnabled(false); btn.setText("处理中…");
        try {
            Api.post(A_REACT, new JSONObject().put("id", id), (data, err) -> runOnUiThread(() -> {
                if (err != null) { btn.setEnabled(true); btn.setText("重新启用"); toast("重新启用失败：" + err); return; }
                if (data != null && data.optBoolean("ok")) {
                    toast("✓ 已重新启用卡密 #" + id
                            + (data.optString("expires_at").isEmpty() ? "" : "，到期：" + data.optString("expires_at")));
                    showHome();
                } else {
                    btn.setEnabled(true); btn.setText("重新启用");
                    toast("重新启用失败：" + (data == null ? "服务器无响应" : data.optString("msg", "操作失败")));
                }
            }));
        } catch (Exception e) { btn.setEnabled(true); btn.setText("重新启用"); toast("重新启用失败：参数错误"); }
    }

    // ---------- 统计 ----------
    void loadStatCards(LinearLayout container, boolean compact) {
        container.removeAllViews();
        container.addView(tv("统计加载中…", 14, SUB, false));
        Api.post(A_STATS, new JSONObject(), (data, err) -> runOnUiThread(() -> {
            container.removeAllViews();
            if (err != null || data == null || !data.optBoolean("ok")) {
                String m = err != null ? err : data == null ? "" : data.optString("msg");
                container.addView(tv("统计失败：" + m, 14, RED, false));
                if (m.contains("登录")) showLogin();
                return;
            }
            JSONObject s = data.optJSONObject("stats"); if (s == null) s = new JSONObject();
            if (compact) {
                TextView line = tv("总 " + s.optInt("total") + " · 未使用 " + s.optInt("unused")
                        + " · 已使用 " + s.optInt("used") + " · 禁用 " + s.optInt("disabled")
                        + " · 过期 " + s.optInt("expired"), 13, SUB, false);
                line.setPadding(dp(2), dp(2), dp(2), dp(4));
                container.addView(line); return;
            }
            String[][] items = {{"总卡数","total"},{"未使用","unused"},{"已使用","used"},
                    {"已禁用","disabled"},{"已过期","expired"}};
            int[] colors = {TEXT, TEXT, TEXT, TEXT, TEXT};
            LinearLayout r1 = new LinearLayout(this); r1.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout r2 = new LinearLayout(this); r2.setOrientation(LinearLayout.HORIZONTAL);
            for (int i = 0; i < items.length; i++) {
                LinearLayout c = new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
                c.setBackground(bg(CARD, 8)); c.setPadding(dp(8), dp(8), dp(8), dp(8));
                c.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
                lp.setMargins(dp(3), dp(3), dp(3), dp(3)); c.setLayoutParams(lp);
                c.addView(tv(items[i][0], 13, SUB, false));
                TextView n = tv(String.valueOf(s.optInt(items[i][1])), 18, colors[i], true);
                n.setGravity(Gravity.CENTER); c.addView(n);
                (i < 3 ? r1 : r2).addView(c);
            }
            // 第二行补一个空位保持等宽
            View spacer = new View(this);
            spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f)); r2.addView(spacer);
            LinearLayout wrap = new LinearLayout(this); wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.addView(r1); wrap.addView(r2);
            if (!compact) {
                int unused = s.optInt("unused"), used = s.optInt("used"), dis = s.optInt("disabled");
                int tot = Math.max(1, unused + used + dis);
                LinearLayout bar = new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL);
                int[][] segs = {{FILL, unused}, {TEXT, used}, {FILLRED, dis}};
                for (int[] seg : segs) {
                    if (seg[1] == 0) continue;
                    View v = new View(this); v.setBackgroundColor(seg[0]);
                    v.setLayoutParams(new LinearLayout.LayoutParams(0, dp(18), seg[1] * 1f / tot));
                    bar.addView(v);
                }
                if (bar.getChildCount() == 0) {
                    View v = new View(this); v.setBackgroundColor(LINE);
                    v.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(18))); bar.addView(v);
                }
                bar.setPadding(0, dp(10), 0, dp(6)); wrap.addView(bar);
                wrap.addView(tv("状态分布：未使用 " + unused + " · 已使用 " + used + " · 已禁用 " + dis
                        + "（过期 " + s.optInt("expired") + " 张含在上面状态里）", 14, SUB, false));
            }
            container.addView(wrap, new LinearLayout.LayoutParams(-1, -2));
        }));
    }
    void showStats() {
        curPage = "stats";
        LinearLayout p = page(true); header(p, "统计", "卡密状态总览");
        LinearLayout box = new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); p.addView(box);
        loadStatCards(box, false);
        Button refresh = btn("↻ 刷新统计", FILL); p.addView(refresh);
        refresh.setOnClickListener(v -> showStats());
    }

    // ---------- 生成 ----------
    void showGenerate() {
        curPage = "gen";
        LinearLayout p = page(true); header(p, "批量生成", "一次最多 100 张"
                + (Api.space.isEmpty() ? " · 主空间" : " · " + Api.space));
        spaceRow(p);
        LinearLayout card = cardBox(); p.addView(card);
        card.addView(tv("数量（1–100）", 14, SUB, true));
        EditText count = input("数量", false);
        count.setInputType(InputType.TYPE_CLASS_NUMBER); count.setText("10"); card.addView(count);
        card.addView(tv("有效天数", 14, SUB, true));
        EditText days = input("有效天数", false);
        days.setInputType(InputType.TYPE_CLASS_NUMBER); days.setText("30"); card.addView(days);
        String[][] shortcuts = {{"30 天","30"},{"90 天","90"},{"半年","182"},{"1 年","365"},{"10 年","3650"}};
        Button[] sbs = new Button[5];
        for (int i = 0; i < 5; i++) {
            final String d = shortcuts[i][1]; sbs[i] = chipBtn(shortcuts[i][0], false);
            sbs[i].setOnClickListener(v -> days.setText(d));
        }
        card.addView(row(sbs));
        card.addView(tv("备注（谁在用）", 14, SUB, true));
        EditText note = input("备注（谁在用）", false);
        note.setText(getSharedPreferences("cfg", MODE_PRIVATE).getString("gen_note", ""));
        card.addView(note);
        Button go = btn("生成卡密", FILL); card.addView(go);
        LinearLayout result = cardBox(); result.setVisibility(View.GONE); p.addView(result);
        TextView info = tv("", 15, GREEN, true); result.addView(info);
        TextView out = tv("", 15, TEXT, false); out.setTextIsSelectable(true);
        out.setPadding(0, dp(8), 0, dp(8)); result.addView(out);
        Button cp = flexBtn("复制全部"), save = flexBtn("保存 TXT"), toList = flexBtn("去列表查看 →");
        result.addView(row(cp, save, toList));
        final String[] generated = {""};
        cp.setOnClickListener(v -> copy("卡密", generated[0]));
        save.setOnClickListener(v -> saveTxt(generated[0]));
        toList.setOnClickListener(v -> go("list"));
        go.setOnClickListener(v -> {
            try {
                int cnt = Math.min(100, Math.max(1, Integer.parseInt(count.getText().toString())));
                int dys = Math.min(3650, Math.max(1, Integer.parseInt(days.getText().toString())));
                String genNote = note.getText().toString().trim();
                getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("gen_note", genNote).apply();
                go.setEnabled(false); go.setText("生成中…");
                JSONObject body = new JSONObject().put("count", cnt).put("days", dys).put("note", genNote);
                Api.post(A_GEN, body, (data, err) -> runOnUiThread(() -> {
                    go.setEnabled(true); go.setText("生成卡密");
                    if (err != null || data == null || !data.optBoolean("ok")) {
                        result.setVisibility(View.VISIBLE);
                        info.setTextColor(RED);
                        info.setText("生成失败：" + (err != null ? err : data == null ? "" : data.optString("msg")));
                        out.setText(""); return;
                    }
                    JSONArray keys = data.optJSONArray("keys");
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; keys != null && i < keys.length(); i++) {
                        sb.append(keys.optString(i)).append("\n"); rememberKey(keys.optString(i));
                    }
                    generated[0] = sb.toString().trim();
                    result.setVisibility(View.VISIBLE); info.setTextColor(GREEN);
                    info.setText("✓ 生成成功：共 " + (keys == null ? 0 : keys.length()) + " 张 · "
                            + data.optInt("days", dys) + " 天"
                            + (genNote.isEmpty() ? "" : " · 备注：" + genNote));
                    out.setText(generated[0]);
                }));
            } catch (Exception e) { toast("数量/天数格式错误"); }
        });
    }
    void saveTxt(String text) {
        if (text == null || text.isEmpty()) { toast("没有可保存的卡密"); return; }
        String name = "卡密_" + new SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(new Date()) + ".txt";
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
            cv.put(MediaStore.Downloads.MIME_TYPE, "text/plain");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new Exception("创建文件失败");
            try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                os.write(text.getBytes(StandardCharsets.UTF_8));
            }
            toast("已保存到下载文件夹：" + name);
        } catch (Exception e) { toast("保存失败：" + e.getMessage()); }
    }

    // ---------- 操作记录 ----------
    String actionCn(String a) {
        if (A_NOTE.equals(a)) return "修改备注";
        switch (a) {
            case "login": case "login_ok": return "登录成功";
            case "login_fail": case "login_failed": return "登录失败";
            case "logout": return "退出登录";
            case "generate": return "生成卡密";
            case "reveal": return "复制卡密";
            case "delete": return "删除卡密";
            case "disable": return "禁用卡密";
            case "enable": return "启用卡密";
            case "extend": return "延期";
            case "set_expiry": return "设到期";
            case "unbind": return "解绑设备";
            case "reactivate": return "一键重新启用";
            case "set_note": case "update_note": return "修改备注";
            case "verify_ok": return "设备连接·校验通过";
            case "verify_fail": return "设备连接·校验失败";
            case "device_connect": return "设备连接";
            case "device_connect_failed": return "设备连接失败";
            case "token_verify": return "设备连接·令牌校验";
            case "token_verify_ok": return "设备连接·令牌通过";
            case "token_verify_fail": return "设备连接·令牌失败";
            case "connect": return "设备连接请求";
            case "admin_created": return "创建管理员";
            default: return a;
        }
    }
    String logDevice(JSONObject x) {
        String d = clean(x.optString("device"));
        if (d.isEmpty()) d = clean(x.optString("device_name"));
        if (d.isEmpty()) d = clean(x.optString("user_agent"));
        if (d.isEmpty()) d = clean(x.optString("ua"));
        String detail = clean(x.optString("detail"));
        if (d.isEmpty() && detail.contains("device=")) {
            d = detail.substring(detail.indexOf("device=") + 7).trim();
            int cut = d.indexOf(" id="); if (cut > 0) d = d.substring(0, cut).trim();
        }
        if (d.isEmpty() && x.optString("action").startsWith("login")
                && !detail.isEmpty() && !detail.contains("=")) d = detail;
        return d.isEmpty() ? "未记录" : d;
    }
    boolean isDeviceLog(JSONObject x) {
        String a = x.optString("action");
        return a.startsWith("verify") || a.startsWith("token_verify") || a.contains("connect")
                || a.startsWith("device") || x.optString("actor").startsWith("card#");
    }
    void showAudit(String mode) {
        curPage = "audit";
        LinearLayout p = page(true); header(p, "操作记录", "登录 / 设备连接 / 管理操作");
        EditText search = input("搜索记录（动作 / 操作者 / IP / 设备）", false); search.setText(auditQ);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, -2, 1f);
        slp.setMargins(0, dp(6), dp(6), dp(6)); search.setLayoutParams(slp);
        Button doSearch = flexBtn("搜索"); fillBtn(doSearch, FILL);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(68), dp(40));
        dlp.setMargins(0, dp(6), 0, dp(6)); doSearch.setLayoutParams(dlp);
        doSearch.setOnClickListener(v -> { auditQ = search.getText().toString().trim(); showAudit(mode); });
        LinearLayout searchRow = new LinearLayout(this); searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL); searchRow.addView(search); searchRow.addView(doSearch);
        p.addView(searchRow);
        Button all = chipBtn("全部", mode.isEmpty()), loginOnly = chipBtn("登录", "login".equals(mode)),
               deviceOnly = chipBtn("设备", "device".equals(mode)), refresh = chipBtn("刷新", false);
        p.addView(row(all, loginOnly, deviceOnly, refresh));
        all.setOnClickListener(v -> showAudit(""));
        loginOnly.setOnClickListener(v -> showAudit("login"));
        deviceOnly.setOnClickListener(v -> showAudit("device"));
        refresh.setOnClickListener(v -> showAudit(mode));
        LinearLayout list = new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        list.addView(tv("加载中…", 14, SUB, false)); p.addView(list);
        try {
            Api.post(A_AUDIT, new JSONObject().put("limit", 200), (data, err) -> runOnUiThread(() -> {
                list.removeAllViews();
                if (err != null || data == null || !data.optBoolean("ok")) {
                    list.addView(tv("加载失败：" + (err != null ? err : data == null ? "" : data.optString("msg")), 14, RED, false));
                    return;
                }
                JSONArray logs = data.optJSONArray("logs"); int shown = 0;
                String q = auditQ.toLowerCase(Locale.CHINA);
                for (int i = 0; logs != null && i < logs.length(); i++) {
                    JSONObject x = logs.optJSONObject(i); if (x == null) continue;
                    String action = x.optString("action");
                    boolean isLogin = action.startsWith("login");
                    if ("login".equals(mode) && !isLogin) continue;
                    if ("device".equals(mode) && !isDeviceLog(x)) continue;
                    if (!q.isEmpty() && !(x.toString() + actionCn(action)).toLowerCase(Locale.CHINA).contains(q)) continue;
                    shown++;
                    LinearLayout card = cardBox();
                    int color = action.endsWith("_fail") || action.endsWith("_failed") ? RED
                            : TEXT;
                    card.addView(tv(actionCn(action) + "  " + cleanOr(x.optString("actor"), "无") + "  ›", 15, color, true));
                    String ip = cleanOr(x.optString("ip"), "无"), detail = clean(x.optString("detail")), device = logDevice(x);
                    StringBuilder sb = new StringBuilder();
                    sb.append(isLogin ? "登录时间：" : isDeviceLog(x) ? "连接时间：" : "时间：").append(cleanOr(x.optString("created_at"), "无"));
                    sb.append("\nIP：").append(ip.isEmpty() ? "未记录" : ip);
                    sb.append("\n设备：").append(device);
                    if (!detail.isEmpty() && !detail.equals(device)) sb.append("\n详情：").append(detail);
                    card.addView(tv(sb.toString(), 13, SUB, false));
                    card.setClickable(true);
                    final JSONObject fx = x;
                    card.setOnClickListener(v -> showAuditDetail(fx, mode));
                    list.addView(card);
                }
                if (shown == 0) list.addView(tv("没有记录", 15, SUB, false));
                else list.addView(tv("共显示 " + shown + " 条，点任意一条看详情", 13, SUB, false));
            }));
        } catch (Exception e) { toast("参数错误"); }
    }
    void showAuditDetail(JSONObject x, String mode) {
        LinearLayout p = page(true);
        String action = x.optString("action"); boolean isLogin = action.startsWith("login");
        header(p, "日志详情", actionCn(action));
        LinearLayout card = cardBox(); p.addView(card);
        String ip = cleanOr(x.optString("ip"), "无"), detail = cleanOr(x.optString("detail"), "无");
        String[][] rows = {
            {"日志ID", String.valueOf(x.optInt("id"))},
            {"操作者", cleanOr(x.optString("actor"), "无")},
            {"动作", actionCn(action) + "（" + action + "）"},
            {isLogin ? "登录时间" : isDeviceLog(x) ? "连接时间" : "时间（北京时间）", cleanOr(x.optString("created_at"), "无")},
            {"IP", ip.isEmpty() ? "未记录" : ip},
            {"设备", logDevice(x)},
            {"详情", detail.isEmpty() ? "—" : detail},
        };
        for (String[] r : rows) {
            TextView t = tv(r[0] + "：" + r[1], 16, TEXT, false);
            t.setPadding(0, dp(7), 0, dp(7)); t.setTextIsSelectable(true); card.addView(t);
        }
        Button back = btn("← 返回操作记录", FILL); p.addView(back);
        back.setOnClickListener(v -> showAudit(mode));
    }

    // ---------- 校验测试 ----------
    void showTest() {
        curPage = "test";
        LinearLayout p = page(true); header(p, "校验测试", "模拟用户端验证");
        LinearLayout card = cardBox(); p.addView(card);
        card.addView(tv("卡密校验（verify）", 17, TEXT, true));
        EditText key = input("输入卡密 MUSE-XXXX-…", false); card.addView(key);
        EditText device = input("模拟设备标识", false);
        String savedDevice = getSharedPreferences("cfg", MODE_PRIVATE).getString("test_device", "");
        if (savedDevice.isEmpty()) {
            savedDevice = "test-" + UUID.randomUUID().toString().substring(0, 8);
            getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("test_device", savedDevice).apply();
        }
        device.setText(savedDevice); card.addView(device);
        Button go = btn("校验", FILL); card.addView(go);
        LinearLayout result = new LinearLayout(this); result.setOrientation(LinearLayout.VERTICAL);
        result.setVisibility(View.GONE); card.addView(result);
        LinearLayout card2 = cardBox(); p.addView(card2);
        card2.addView(tv("令牌校验（token_verify）", 17, TEXT, true));
        EditText tokenIn = input("令牌", false); card2.addView(tokenIn);
        EditText tokenDev = input("设备标识", false); tokenDev.setText(savedDevice); card2.addView(tokenDev);
        Button goToken = btn("校验令牌", FILL); card2.addView(goToken);
        TextView tokenMsg = tv("", 15, TEXT, false); card2.addView(tokenMsg);
        go.setOnClickListener(v -> {
            String k = key.getText().toString().trim(), dev = device.getText().toString().trim();
            if (k.isEmpty() || dev.isEmpty()) { toast("请填卡密和设备标识"); return; }
            result.setVisibility(View.VISIBLE); result.removeAllViews();
            result.addView(tv("测试中…", 15, SUB, false));
            long start = System.currentTimeMillis();
            try {
                JSONObject body = new JSONObject().put("key", k).put("device", dev)
                        .put("ts", System.currentTimeMillis() / 1000)
                        .put("nonce", UUID.randomUUID().toString());
                Api.post(A_VERIFY, body, (data, err) -> runOnUiThread(() -> {
                    long cost = System.currentTimeMillis() - start;
                    result.removeAllViews();
                    if (err != null || data == null) {
                        result.addView(tv("✗ 网络错误", 18, RED, true));
                        result.addView(tv(String.valueOf(err), 14, SUB, false)); return;
                    }
                    boolean ok = data.optBoolean("ok");
                    result.addView(tv(ok ? "✅ 校验通过" : "❌ 校验失败", 20, ok ? GREEN : RED, true));
                    result.addView(tv("结果：" + data.optString("msg") + "\n耗时：" + cost + " ms"
                            + (ok ? "\n卡密到期：" + (data.optString("expires_at").isEmpty() ? "永久" : data.optString("expires_at"))
                                  + "\n令牌：" + mask(data.optString("token")) + "（1小时有效）" : ""), 15, TEXT, false));
                    if (ok && !data.optString("token").isEmpty()) {
                        tokenIn.setText(data.optString("token")); tokenDev.setText(dev);
                        Button verifyToken = flexBtn("再验令牌"); result.addView(verifyToken);
                        verifyToken.setOnClickListener(vv -> goToken.performClick());
                    }
                }));
            } catch (Exception e) { toast("参数错误"); }
        });
        goToken.setOnClickListener(v -> {
            String token = tokenIn.getText().toString().trim(), dev = tokenDev.getText().toString().trim();
            if (token.isEmpty()) { toast("先填令牌"); return; }
            tokenMsg.setText("校验中…"); tokenMsg.setTextColor(SUB);
            try {
                Api.post(A_TVERIFY, new JSONObject().put("token", token).put("device", dev),
                        (data, err) -> runOnUiThread(() -> {
                            if (err != null || data == null) {
                                tokenMsg.setText("❌ " + err); tokenMsg.setTextColor(RED); return;
                            }
                            boolean ok = data.optBoolean("ok");
                            tokenMsg.setText((ok ? "✅ " : "❌ ") + data.optString("msg", ok ? "令牌有效" : "令牌无效"));
                            tokenMsg.setTextColor(ok ? GREEN : RED);
                        }));
            } catch (Exception e) { toast("参数错误"); }
        });
    }
    String mask(String token) {
        if (token == null || token.length() < 16) return token;
        return token.substring(0, 10) + "…" + token.substring(token.length() - 6);
    }

    // ---------- 令牌管理（通用测试令牌） ----------
    // 测试人员一个令牌号、所有软件通用、不绑设备；分配发群由老板决定，本页不自动分配。
    void showTokens() {
        curPage = "tokens";
        LinearLayout p = page(true); header(p, "令牌管理", "通用测试令牌 · 所有软件通用");
        LinearLayout intro = cardBox(); p.addView(intro);
        intro.addView(tv("测试人员每人一个通用测试令牌号，所有带卡密的软件都能验，不绑设备、换设备可重复验。正式卡规则不变。生成后只在本页显示，分配给谁、什么时候发群由你决定。", 13, SUB, false));
        LinearLayout create = cardBox(); p.addView(create);
        create.addView(tv("生成 / 查看通用测试令牌", 16, TEXT, true));
        final String[] testerSel = {"潘凤"};
        EditText testerIn = input("测试人员（点下面选，或自己填）", false); testerIn.setText("潘凤");
        Button tPan = chipBtn("潘凤", true), tMa = chipBtn("马超", false);
        tPan.setOnClickListener(v -> { testerSel[0] = "潘凤"; testerIn.setText("潘凤"); showTokensKeep(testerIn, "潘凤"); });
        tMa.setOnClickListener(v -> { testerSel[0] = "马超"; testerIn.setText("马超"); showTokensKeep(testerIn, "马超"); });
        create.addView(row(tPan, tMa));
        create.addView(testerIn);
        EditText daysIn = input("有效天数", false);
        daysIn.setInputType(InputType.TYPE_CLASS_NUMBER); daysIn.setText("365"); create.addView(daysIn);
        Button createBtn = btn("生成 / 查看该人员令牌", FILL); create.addView(createBtn);
        TextView createMsg = tv("", 14, SUB, false); createMsg.setTextIsSelectable(true); create.addView(createMsg);
        LinearLayout listBox = new LinearLayout(this); listBox.setOrientation(LinearLayout.VERTICAL); p.addView(listBox);
        Button refresh = flexBtn("刷新令牌列表"); p.addView(row(refresh));
        refresh.setOnClickListener(v -> showTokens());
        createBtn.setOnClickListener(v -> {
            String tester = testerIn.getText().toString().trim();
            if (tester.isEmpty()) { toast("先填测试人员"); return; }
            int dys = 365;
            try { dys = Math.min(3650, Math.max(1, Integer.parseInt(daysIn.getText().toString()))); } catch (Exception ignored) {}
            createBtn.setEnabled(false); createMsg.setText("处理中…"); createMsg.setTextColor(SUB);
            try {
                Api.post("token_create", new JSONObject().put("tester", tester).put("days", dys),
                        (data, err) -> runOnUiThread(() -> {
                            createBtn.setEnabled(true);
                            if (err != null || data == null || !data.optBoolean("ok")) {
                                createMsg.setText("失败：" + (err != null ? err : data == null ? "" : data.optString("msg")));
                                createMsg.setTextColor(RED); return;
                            }
                            String key = data.optString("key");
                            createMsg.setTextColor(GREEN);
                            createMsg.setText((data.optBoolean("exists") ? "已有令牌（未重复生成）" : "已生成")
                                    + " · " + tester + "\n" + key);
                            if (!key.isEmpty()) rememberKey(key);
                            loadTokens(listBox);
                        }));
            } catch (Exception e) { createBtn.setEnabled(true); toast("参数错误"); }
        });
        loadTokens(listBox);
    }
    void showTokensKeep(EditText in, String v) { in.setText(v); in.setSelection(v.length()); }
    void loadTokens(LinearLayout listBox) {
        listBox.removeAllViews();
        listBox.addView(tv("令牌列表加载中…", 14, SUB, false));
        Api.post("token_list", new JSONObject(), (data, err) -> runOnUiThread(() -> {
            listBox.removeAllViews();
            if (err != null || data == null || !data.optBoolean("ok")) {
                listBox.addView(tv("加载失败：" + (err != null ? err : data == null ? "" : data.optString("msg"))
                        + "\n（服务器需新版才有令牌管理）", 14, RED, false));
                return;
            }
            JSONArray toks = data.optJSONArray("tokens");
            listBox.addView(tv("通用测试令牌（" + (toks == null ? 0 : toks.length()) + " 个）", 16, TEXT, true));
            if (toks == null || toks.length() == 0)
                listBox.addView(tv("还没有测试令牌，在上面选测试人员生成。", 14, SUB, false));
            for (int i = 0; toks != null && i < toks.length(); i++) {
                JSONObject t = toks.optJSONObject(i); if (t == null) continue;
                listBox.addView(tokenCard(t, listBox));
            }
            JSONArray issued = data.optJSONArray("issued");
            listBox.addView(tv("已签发令牌（校验后1小时 · 有效 " + data.optInt("issued_active") + " 个）", 16, TEXT, true));
            if (issued == null || issued.length() == 0)
                listBox.addView(tv("暂无已签发令牌。", 14, SUB, false));
            for (int i = 0; issued != null && i < Math.min(20, issued.length()); i++) {
                JSONObject t = issued.optJSONObject(i); if (t == null) continue;
                LinearLayout c = cardBox();
                boolean dead = t.optBoolean("revoked") || t.optBoolean("expired");
                c.addView(tv("#" + t.optInt("id") + "  卡#" + t.optInt("card_id") + "  "
                        + clean(t.optString("prefix")) + "…"
                        + (clean(t.optString("tester")).isEmpty() ? "" : "  " + clean(t.optString("tester")))
                        + (t.optBoolean("universal") ? "  通用测试" : ""), 14, TEXT, true));
                c.addView(tv("到期：" + cleanOr(t.optString("expires_at"), "无")
                        + " · " + (t.optBoolean("revoked") ? "已撤销" : t.optBoolean("expired") ? "已过期" : "有效"), 12, SUB, false));
                if (!dead) {
                    Button revoke = flexBtn("撤销此令牌"); revoke.setTextColor(RED);
                    int iid = t.optInt("id");
                    revoke.setOnClickListener(v -> confirm("撤销已签发令牌 #" + iid + "？对应设备需重新校验。",
                            () -> tokenAct("token_revoke_issued", iid, null, listBox)));
                    c.addView(row(revoke));
                }
                listBox.addView(c);
            }
        }));
    }
    View tokenCard(JSONObject t, LinearLayout listBox) {
        LinearLayout c = cardBox();
        int id = t.optInt("id");
        boolean disabled = "disabled".equals(t.optString("status"));
        LinearLayout head = new LinearLayout(this); head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = tv(cleanOr(t.optString("tester"), "测试人员") + "  #" + id + "  "
                + clean(t.optString("prefix")) + "…", 15, TEXT, true);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1f)); head.addView(title);
        TextView tag = tv(disabled ? " 已禁用 " : " 通用 ", 11, Color.WHITE, false);
        tag.setBackground(bg(disabled ? FILLRED : FILL, 20)); tag.setPadding(dp(8), dp(2), dp(8), dp(2));
        head.addView(tag); c.addView(head);
        c.addView(tv(cleanOr(t.optString("note"), "通用测试令牌") + " · 所有软件通用 · 不绑设备"
                + "\n到期：" + cleanOr(t.optString("expires_at"), "永久")
                + " · 校验 " + t.optInt("verify_count") + " 次"
                + " · 最近 " + cleanOr(t.optString("last_seen_at"), "无"), 12, SUB, false));
        Button copyBtn = flexBtn("复制令牌号"); copyBtn.setTextColor(ACCENT); copyBtn.setTypeface(Typeface.DEFAULT_BOLD);
        Button ext = flexBtn("延期");
        Button dis = flexBtn(disabled ? "启用" : "禁用");
        Button del = flexBtn("删除"); del.setTextColor(RED);
        c.addView(row(copyBtn, ext, dis, del));
        copyBtn.setOnClickListener(v -> {
            try {
                Api.post("token_reveal", new JSONObject().put("id", id), (data, err) -> runOnUiThread(() -> {
                    if (err == null && data != null && data.optBoolean("ok") && !data.optString("key").isEmpty()) {
                        rememberKey(data.optString("key")); copy("通用测试令牌", data.optString("key"));
                    } else toast(err != null ? err : data == null ? "读取失败" : data.optString("msg", "读取失败"));
                }));
            } catch (Exception e) { toast("参数错误"); }
        });
        ext.setOnClickListener(v -> daysDialog("延期令牌 #" + id,
                d -> tokenAct("token_extend", id, extraDays(d), listBox)));
        dis.setOnClickListener(v -> {
            if (disabled) tokenAct("token_enable", id, null, listBox);
            else confirm("禁用该通用测试令牌？所有软件都将验不过。", () -> tokenAct("token_disable", id, null, listBox));
        });
        del.setOnClickListener(v -> confirm("删除该通用测试令牌？删除后不可恢复，测试人员将无法验证。",
                () -> tokenAct("token_delete", id, null, listBox)));
        return c;
    }
    void tokenAct(String action, int id, JSONObject extra, LinearLayout listBox) {
        try {
            JSONObject body = extra == null ? new JSONObject() : extra; body.put("id", id);
            Api.post(action, body, (data, err) -> runOnUiThread(() -> {
                if (err != null) { toast(err); return; }
                toast(data != null && data.optBoolean("ok") ? "操作成功"
                        : data == null ? "失败" : data.optString("msg", "失败"));
                loadTokens(listBox);
            }));
        } catch (Exception e) { toast("参数错误"); }
    }

    // ---------- 设置 ----------
    void showSettings() {
        curPage = "settings";
        LinearLayout p = page(true); header(p, "设置", "服务器 / 网络 / 登录");
        LinearLayout card = cardBox(); p.addView(card);
        card.addView(tv("服务器", 17, TEXT, true));
        card.addView(tv("卡密接口地址", 14, SUB, false));
        EditText base = input("卡密接口地址", false); base.setText(Api.baseUrl); card.addView(base);
        Button save = flexBtn("保存地址"), def = flexBtn("恢复默认");
        card.addView(row(save, def));
        String defaultUrl = Guard.s(324508760,19,246,228,224,245,128,47,118,146,94,27,147,78,64,167,81,101,185,184,55,84,169,37,164,252,231,185,5,244,174,240,12,196,30,121,63,142,103,80,64,45,194,105,227,142,24,163,245,149);
        def.setOnClickListener(v -> base.setText(defaultUrl));
        save.setOnClickListener(v -> {
            Api.baseUrl = base.getText().toString().trim();
            getSharedPreferences("cfg", MODE_PRIVATE).edit().putString("baseUrl", Api.baseUrl).apply();
            toast("服务器地址已保存，重新登录生效");
            warmup(() -> {});
        });
        LinearLayout net = cardBox(); p.addView(net);
        net.addView(tv("网络线路", 17, TEXT, true));
        TextView netMsg = tv("检测中…", 15, SUB, false); net.addView(netMsg);
        Button netBtn = flexBtn("重新检测"); net.addView(row(netBtn));
        Runnable checkNet = () -> {
            netMsg.setText("检测中…"); netMsg.setTextColor(SUB);
            long start = System.currentTimeMillis();
            Api.post(A_STATS, new JSONObject(), (data, err) -> runOnUiThread(() -> {
                long cost = System.currentTimeMillis() - start;
                if (err == null && data != null && data.optBoolean("ok")) {
                    netMsg.setText("多线路自动切换：系统网络/代理、直连域名、局域网直连，开/关代理都能连"
                            + "\n上次走通：" + (Api.lastRoute.isEmpty() ? "—" : Api.lastRoute)
                            + "（" + cost + " ms）\n服务器：" + Api.baseUrl);
                    netMsg.setTextColor(GREEN);
                } else {
                    netMsg.setText("多线路自动切换：系统网络/代理、直连域名、局域网直连\n上次失败："
                            + (err != null ? err : data == null ? "" : data.optString("msg")));
                    netMsg.setTextColor(RED);
                }
            }));
        };
        netBtn.setOnClickListener(v -> checkNet.run());
        checkNet.run();
        LinearLayout loginCard = cardBox(); p.addView(loginCard);
        loginCard.addView(tv("登录", 17, TEXT, true));
        loginCard.addView(tv("账号 " + username + " · 登录令牌只存本机", 14, SUB, false));
        Button logoutKeep = flexBtn("退出登录（保留令牌）"), clearToken = flexBtn("清除本机令牌");
        loginCard.addView(row(logoutKeep, clearToken));
        Button dataDir = flexBtn("打开数据目录");
        loginCard.addView(row(dataDir));
        logoutKeep.setOnClickListener(v -> {
            Api.post(A_LOGOUT, new JSONObject(), (d, e) -> {});
            loggedOut = true; showLogin();
        });
        clearToken.setOnClickListener(v -> confirm("清除本机保存的登录令牌？下次需重新填老板令牌登录。", () -> {
            Api.post(A_LOGOUT, new JSONObject(), (d, e) -> {});
            Api.token = ""; SecureStore.clear(this, K_TOKEN); loggedOut = false; showLogin();
        }));
        dataDir.setOnClickListener(v -> {
            toast("数据目录：" + getFilesDir().getAbsolutePath());
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) { toast("数据目录：" + getFilesDir().getAbsolutePath()); }
        });
        LinearLayout sec = cardBox(); p.addView(sec);
        sec.addView(tv("安全", 16, TEXT, true));
        boolean bioOn = getSharedPreferences("cfg", MODE_PRIVATE).getBoolean("bio_on", false);
        Button bioBtn = flexBtn(bioOn ? "指纹/面容解锁：开（点此关）" : "指纹/面容解锁：关（点此开）");
        sec.addView(row(bioBtn));
        bioBtn.setOnClickListener(v -> {
            boolean now = !getSharedPreferences("cfg", MODE_PRIVATE).getBoolean("bio_on", false);
            getSharedPreferences("cfg", MODE_PRIVATE).edit().putBoolean("bio_on", now).apply();
            toast(now ? "已开启生物识别解锁" : "已关闭生物识别解锁"); showSettings();
        });
        sec.addView(tv("令牌加密存本机；离线缓存只存列表数据，不存卡密原文。", 13, SUB, false));
        LinearLayout upd = cardBox(); p.addView(upd);
        upd.addView(tv("在线更新", 17, TEXT, true));
        upd.addView(tv("当前版本 v" + UpdateChecker.currentName(this)
                + " · 有新版会自动弹窗，一键下载校验后覆盖安装", 14, SUB, false));
        Button updBtn = flexBtn("检查更新"); upd.addView(row(updBtn));
        updBtn.setOnClickListener(v -> UpdateChecker.checkManual(this));
        p.addView(tv("卡密管理手机版 v" + UpdateChecker.currentName(this) + " · 电脑服务器", 13, SUB, false));
    }
}
