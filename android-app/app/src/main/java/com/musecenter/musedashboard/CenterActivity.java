package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.webkit.*;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.util.*;

public class CenterActivity extends Activity {
    static final String PC_SERVER=StrEnc.d("GxUYEQAXX04WGEgEHEFRXlNCHUJWDgcDAlAaDV5RS0hAA00fXlhfFhVDFRJeGwYRBFgG");
    // v2.9.14：只用电脑服务器，已删 Cloudflare 线路选择/限额看板/令牌入口。
    // 下载直链除外先保留（仍走二号直链），只读下载不影响软件运行线路。
    String serverMode="pc";
    boolean isPcMode(){return true;}
    String server(){return PC_SERVER;}
    String serverName(){return "电脑服务器";}
    String serverKey(String base){return base+"_"+serverMode;}
    static final int VIOLET=UiTokens.PRIMARY;
    boolean dark; int TEXT,SUB,CARD,LINE,INPUT;
    int dlgTheme(){return dark?R.style.DialogDark:R.style.DialogLight;}
    void palette(){TEXT=UiTokens.onSurface(dark);SUB=UiTokens.onSurfaceVariant(dark);CARD=UiTokens.surfaceContainerLow(dark);LINE=UiTokens.outlineVariant(dark);INPUT=UiTokens.surfaceContainerHigh(dark);}
    String token=""; JSONArray members=new JSONArray(), messages=new JSONArray(), tasks=new JSONArray(), memory=new JSONArray(), splits=new JSONArray();
    Set<Integer> selected=new HashSet<>(); boolean selectAll=true;
    LinearLayout memberBox, chatBox, chatBoxFull, taskBox, fileBox, memBox, overviewBox, splitBox;
    LinearLayout chatPage, chatSearchRow, chatSelBar; TextView chatSelInfo; boolean chatSelectMode=false; Set<Long> chatSelected=new HashSet<>(); String ownerName="Owner"; ScrollView chatScroll; EditText chatInput, chatSearch; TextView chatStatus; String chatQuery=""; boolean chatNearBottom=true; String chatDraft="";
    LinearLayout chatCard, fileCard, taskCard, memCard, tokenCard; String section="center";
    LinearLayout splitPage, taskPage, filePage, memPage, splitBody, taskBody, fileBody, memBody;
    // 项目任务模式（v2.9.0）：项目内任务逐级流转+拍板链，批准/驳回记录存本机
    LinearLayout projectTaskPage, projectTaskBody, projectTaskBox; String sigProjectTasks="";
    // 绩效制（v2.9.1）：上级按评分链给下级打分，懈怠先提醒协助、定整改期限、复评、未改逐级上报；记录存本机
    LinearLayout performancePage, performanceBody;
    // 总分工模式：助理拆分·全员并行·助理汇总（与日常凤雏拆分分开，独立一页）
    LinearLayout chiefSplitPage, chiefSplitBody, chiefSplitBox;
    EditText chiefSplitInput; Button chiefSplitSubmitBtn; TextView chiefSplitStatusView;
    JSONArray chiefSplits=new JSONArray();
    String chiefSplitDraft="", chiefSplitError="";
    boolean chiefSplitBusy=false, chiefSplitLoaded=false, fetchingChiefSplits=false;
    int seqChiefSplits=0;
    java.util.Map<String,View> chiefSplitViews=new java.util.HashMap<>();
    java.util.Map<String,String> chiefSplitViewSigs=new java.util.HashMap<>();
    boolean projectTaskBusy=false;
    LinearLayout memberManagePage, commandPage, morePage, memberManageBody, commandBody, moreBody;
    LinearLayout serverPage, serverBody, appHead;
    LinearLayout reportPage, reportListBox, reportFilterRow; EditText reportSearch; TextView reportSummary; ScrollView reportScroll;
    String reportFilter=ReportCenter.BOSS, reportQuery="", sigReports=""; int reportProjectId=-1; Button reportProjectBtn;
    // 按项目批准记录（v2.9.15）：红字只待老板批准（助理提交），下层待确认/待补理由小字，
    // 点进项目看该项目批准记录，再点同一项目收起。
    boolean reportApprovalDetail=false; int reportApprovalProjectId=0;
    // 汇报稳定快照（v2.9.2）：只在三路数据全部到齐时原子替换；刷新中间态、其他轮询
    // 回调都不改快照，汇报页汇总/分类计数/底部角标共用 stableReportCounts 不闪报。
    java.util.List<JSONObject> reportSnapshotItems=new java.util.ArrayList<>();
    boolean reportSnapshotReady=false; String reportSnapshotMode="";
    ReportCenter.Counts stableReportCounts=new ReportCenter.Counts();
    java.util.Map<String,Button> reportFilterBtns=new java.util.HashMap<>();
    // 汇报人多选：空集=全部；本机保存，选谁只看谁，与分类筛选叠加
    java.util.Set<Integer> reportSelectedIds=new java.util.LinkedHashSet<>();
    Button reportReporterBtn, reportBossBtn, reportClearUnreadBtn; TextView reportReporterSummary;
    // 讨论分区：本地顺序判定状态 + 已发送正文的分区记忆（服务器字段缺失时回显不串区）
    boolean localDiscussionActive=false;
    // 已发送分区记忆按会话+正文排队（同文连发不同分区不互相覆盖），回显时 FIFO 取
    java.util.Map<String,java.util.ArrayDeque<String>> sentPartitions=new java.util.LinkedHashMap<>();
    void sentPartitionPut(int sessionId,String body,String partition){
        sentPartitions.computeIfAbsent(sessionId+"\n"+body,k->new java.util.ArrayDeque<>())
            .addLast(partition);
        if(sentPartitions.size()>200)sentPartitions.remove(
            sentPartitions.keySet().iterator().next());
    }
    String sentPartitionTake(int sessionId,String body){
        java.util.ArrayDeque<String> q=sentPartitions.get(sessionId+"\n"+body);
        if(q==null||q.isEmpty())return null;
        String v=q.pollFirst();if(q.isEmpty())sentPartitionTake(sessionId,body);
        return v;
    }
    Button chatPartNormalBtn, chatPartDiscussBtn, chatPartTotalBtn, chatSessionsBtn;
    // v2.9.27 新消息水位：每会话已看最后消息 id（持久化），总聊天有新消息分类条红标+角标
    java.util.Map<Integer,Long> seenLastBySession=null;
    java.util.Set<Integer> newChatSessionIds=new java.util.HashSet<>();
    long lastManualChatSwitchAt=0;
    // 全员自由交流开关：聊天页分区行紧凑一键开关，状态以服务器 free_chat_status 为准，
    // 未知不猜、切换中不乐观显示、失败回滚并明示（纯逻辑见 FreeChat）。
    Button freeChatBtn; final FreeChat freeChat=new FreeChat();
    boolean fetchingFreeChat=false; int seqFreeChat=0; String sigFreeChat="";
    long lastFreeChatErrToastAt=0;
    TextView bossStatusBar, chatPageTitle, sendTargetBar, groupMemberBar; LinearLayout discussActionRow;
    // 服务器 channel 过滤：当前已加载的频道，切换聊天/讨论时按 channel 重拉不混排
    String loadedChannel=""; JSONObject overviewData=null; long overviewAt=0;
    boolean fetchingOverview=false; int seqOverview=0;
    // 引用回复目标：绑定会话，切会话即失效，绝不回错会话
    long pendingReplyToId=0; int pendingReplySessionId=0; String pendingReplyName="";
    // 明确任务上下文：回复带 task_id 的消息/任务卡回复时绑定，发送才带 task_id，无上下文不乱带
    long pendingReplyTaskId=0; String pendingReplyTaskName="";
    // 本机已知的总分工会话 id（新建/自动路由后服务器列表还没到时也能强制总分工模式）
    java.util.Set<Integer> knownTotalDivisionIds=null;
    boolean creatingTotalDivisionSession=false, selectingChatMode=false;
    boolean fetchingReports=false; int seqReports=0; Set<String> expandedReports=new HashSet<>();
    java.util.Map<String,View> reportViews=new java.util.HashMap<>(); java.util.Map<String,String> reportViewSigs=new java.util.HashMap<>(); TextView headerSub, serverCurrentView, serverTestView;
    Button chatModeBtn; AlertDialog chatPanelDialog; int savedChatScrollY=0;
    Button serverTestBtn; boolean serverBusy=false; int serverGen=0;
    PcServerStatusView centerPcStatusView, serverPcStatusView;
    BuildingStatusView buildingView; // Muse大厦动态状态图（中心页顶部，成员状态联动）
    // 共享区（v2.9.44）：底部导航独立一页，项目/源码作品文件/活动流/成员在线；
    // 数据 action=shared_area_status，3 秒轮询只在本页，行级增量复用不跳屏。
    LinearLayout sharedPage, sharedBody, sharedMemberBox, sharedProjectBox,
        sharedActivityBox, sharedFileBox;
    ScrollView sharedScroll;
    TextView sharedStatusView, sharedSummaryView, sharedMemberTitle,
        sharedProjectTitle, sharedActivityTitle, sharedFileTitle;
    Button sharedRefreshBtn, sharedFilterAllBtn, sharedKindAllBtn,
        sharedKindSourceBtn, sharedKindWorkBtn;
    SharedArea.Model sharedModel=null;
    int sharedState=SharedArea.WAITING; String sharedError="";
    boolean fetchingShared=false, dirtyShared=false, sharedLoadedOnce=false;
    int seqShared=0; long sharedUpdatedAt=0;
    String sharedFilterProject="", sharedFilterKind="all", sigSharedFilter="";
    int sharedFileWindow=SharedArea.FILE_WINDOW, sharedActivityWindow=SharedArea.ACTIVITY_WINDOW;
    java.util.Map<String,View> sharedMemberViews=new java.util.HashMap<>(),
        sharedProjectViews=new java.util.HashMap<>(),
        sharedActivityViews=new java.util.HashMap<>(),
        sharedFileViews=new java.util.HashMap<>();
    java.util.Map<String,String> sharedMemberSigs=new java.util.HashMap<>(),
        sharedProjectSigs=new java.util.HashMap<>(),
        sharedActivitySigs=new java.util.HashMap<>(),
        sharedFileSigs=new java.util.HashMap<>();
    TextView centerPcStatusText, serverPcStatusTitle, serverPcStatusMeta, serverPcStatusError;
    java.util.Map<String,TextView> pcMetricViews=new java.util.HashMap<>();
    JSONObject pcStatus=null; boolean pcStatusFetching=false, pcStatusChecked=false, pcStatusOnline=false;
    int pcStatusSeq=0; long pcStatusLastFetchAt=0, pcStatusLastSuccessAt=0; String pcStatusError="";
    // 电脑服务器状态（v2.9.14）：请求数/在线/健康/数据量随状态轮询增量更新。
    TextView quotaPcView;
    // 结构化批准状态（v2.9.14）：优先服务器结构化字段，读不到回退文字匹配。
    java.util.Map<String,ApprovalStatus> structuredApprovals=new java.util.concurrent.ConcurrentHashMap<>();
    // 服务器结构化原始行（v2.9.16）：主聊天/网页问老板事项即使无群消息，手机也合成待拍板卡；已决定同步已处理不重复。
    java.util.Map<String,JSONObject> structuredRaw=new java.util.concurrent.ConcurrentHashMap<>();
    boolean fetchingStructured=false; long structuredLastFetchAt=0, structuredFailUntil=0;
    String structuredAction="approval_status";
    // 我的待处理队列（v2.9.15）：action=my_approval_queue，老板视角只助理提交；
    // 接口失败回退结构化 approvals 本地计数。-1=未知/失败走回退。
    boolean fetchingMyQueue=false; long myQueueLastFetchAt=0, myQueueFailUntil=0;
    int myQueueBossCount=-1;
    // 聊天分类（v2.9.13）：总聊天置顶，项目各自独立；内容缓存与草稿都按会话隔离。
    LinearLayout chatScopeRow; HorizontalScrollView chatScopeScroll; String sigChatScope="";
    java.util.Map<String,JSONArray> chatMsgCache=new java.util.HashMap<>();
    java.util.Map<String,Long> chatMsgCacheLast=new java.util.HashMap<>();
    java.util.Map<String,Boolean> chatMsgCacheDiscuss=new java.util.HashMap<>();
    // 消息增量渲染：按 id 缓存气泡，签名不变不重建，刷新不闪不跳
    java.util.Map<String,View> msgViewCache=new java.util.HashMap<>();
    java.util.Map<String,String> msgViewSigs=new java.util.HashMap<>();
    java.util.Set<Long> animateMsgIds=new java.util.HashSet<>();
    TextView connectionStatus; boolean foreground=false, pollRunning=false;
    boolean fetchingMessages=false, fetchingMembers=false, fetchingSessions=false, fetchingSplits=false, fetchingTasks=false;
    // 轮询序号：切会话/换令牌时递增，旧请求回调直接丢弃，不覆盖新数据、不清新请求的在途标记
    int seqMessages=0, seqMembers=0, seqSessions=0, seqSplits=0, seqTasks=0, seqMemory=0, seqRules=0;
    // 聊天状态栏单一渲染源：成员状态与圆桌讨论各存一份，统一拼装，避免两路轮询互相覆盖闪烁
    String chatMemberStatus="", chatDiscussionStatus=""; int chatOfflineCount=0;
    // 历史会话/拆分列表增量复用：按 id 缓存卡片与签名，签名不变不重建，保滚动与焦点
    java.util.Map<String,View> sessionViews=new java.util.HashMap<>(), splitViews=new java.util.HashMap<>();
    java.util.Map<String,String> sessionViewSigs=new java.util.HashMap<>(), splitViewSigs=new java.util.HashMap<>();
    // 成员生成/重置等管理操作防重入：同一时刻只允许一个在途，按钮同步禁用
    boolean memberAdminBusy=false; String memberAdminMode="pc"; Button genMemberBtn, genOfficialBtn;
    // 电脑服务器一键唤醒/离线：单次写请求、防重复点击
    boolean presenceBusy=false, presenceRefreshQueued=false; String presenceBusyMode="", presenceBusyServerMode="";
    int presenceBusyMemberId=0; Button presenceWakeAllBtn, presenceOfflineAllBtn; TextView presenceStatusView;
    android.animation.ObjectAnimator presencePulse;
    long lastErrToastAt=0, lastSyncAt=0; String sigOverview="";
    java.util.Map<String,LinearLayout> navTiles=new java.util.HashMap<>();
    java.util.Map<String,NavIconView> navIcons=new java.util.HashMap<>(); java.util.Map<String,TextView> navLabels=new java.util.HashMap<>();
    JSONArray sessions=new JSONArray(); int chatSessionId=0, taskSessionId=0;
    java.util.Set<Integer> deletedSessionIds=new java.util.HashSet<>();
    LinearLayout chatSessPage, taskSessPage, chatSessBody, taskSessBody;
    LinearLayout memberPage, memberBody, memberListBox, memberResultBox;
    LinearLayout rulesPage, rulesBody, rulesListBox, pendingRulesBox, builtinBox;
    EditText ruleInput; Button rulesUploadBtn; TextView rulesStatus;
    JSONArray customRules=new JSONArray(), builtinSections=new JSONArray();
    java.util.List<String> pendingRules=new java.util.ArrayList<>();
    Set<String> expandedBuiltin=new HashSet<>(); String sigRules=""; boolean rulesBusy=false; // expandedBuiltin 按规则 key 记展开，刷新/重排不串段
    EditText memberNameIn, memberDutyIn; String newMemberName="", newMemberDuty="";
    String chatMode=ChatMode.NORMAL; boolean discussionStarted=false; LinearLayout chatModeRow, extListBox;
    EditText extNameIn, extUrlIn, extModelIn, extKeyIn, extProxyIn;
    LinearLayout localPage, localBody, localLogBox, localMemberBox, localBottom; EditText localInput; TextView localQuotaBar; boolean localLogOpen=false;
    java.util.Set<Long> localSelected=new java.util.HashSet<>(); boolean localAutoSend=true; String localDraft="";
    int genMemberId=0; String genMemberName="", genToken="", sigMemberAdmin=""; boolean genOfficial=false;
    TextView chatTitle, taskSessTitle; String sigSessions="";
    boolean autoFollow=true, sessionsInit=false, showGenToken=false; String pendingProjectTitle="";
    // 用户手动选定的会话锁定：自动跟随不得抢走；只有用户点最新/新建/重新开启跟随才解锁
    boolean chatSessionPinned=false; long chatArrivalBaseline=0;
    long seenChatLastId=0, latestChatLastId=0; int latestChatSessionId=0;
    Button followBtn; TextView tokenStatusView;
    android.media.MediaPlayer audioPlayer; String audioKey=""; boolean audioReady=false, audioLoading=false;
    double audioPendingFrac=-1; java.util.List<AudioUi> audioUis=new java.util.ArrayList<>();
    java.util.List<VideoView> inlineVideos=new java.util.ArrayList<>();
    java.util.Map<String,Bitmap> thumbCache=new java.util.LinkedHashMap<>();
    Runnable audioTick; boolean fileErrShowing=false;
    EditText input, searchIn; ScrollView scroll; Handler handler=new Handler(Looper.getMainLooper());
    String commandDraft="";
    String sigMembers="",sigTasks="",sigMem="",sigFiles="",sigSplits="",query="";
    // v2.9.23 流畅度：隐藏页只标脏、进页补渲染；长列表限窗；签名哈希不拼大串
    boolean dirtyReports=false,dirtyMembers=false,dirtyOverview=false,dirtyMemberAdmin=false,
        dirtySplits=false,dirtyProjectTasks=false,dirtySessions=false,dirtyTasks=false,
        dirtyMemory=false,dirtyFiles=false,dirtyChief=false,dirtyRules=false,dirtyLocal=false,
        dirtyChat=false,dirtyPcStatus=false;
    int chatWindow=PerfLogic.CHAT_WINDOW,reportWindow=PerfLogic.REPORT_WINDOW,
        fileWindow=PerfLogic.FILE_WINDOW;
    String reportWindowKey="";
    long lastReportsFetchAt=0,lastBossStatusAt=0,lastConnTextAt=0; boolean lastConnOk=false,connTextInit=false;
    int reportSnapshotVersion=0;
    java.util.Map<String,Integer> navSigs=new java.util.HashMap<>();
    String localAccountsRaw=null; JSONArray localAccountsCache=null;
    String chatModesSig=""; LinearLayout chatModesRow=null;
    final java.util.concurrent.ExecutorService reportExec=
        java.util.concurrent.Executors.newSingleThreadExecutor(r->{Thread t=new Thread(r,"report-assembly");t.setDaemon(true);return t;});
    final java.util.Map<View,Runnable> pendingMediaLoads=new java.util.WeakHashMap<>();
    final java.util.Set<String> thumbInFlight=new java.util.HashSet<>();
    Runnable reportSearchDebounce,chatSearchDebounce,memberSearchDebounce;
    volatile java.util.Map<Integer,String> assemblyCategories=null;
    volatile String assemblyOwner=null;
    /** JSON 签名哈希：遍历字段混哈希，不序列化整串（waiting_seconds 等易变字段可排除）。 */
    static int jsonHash(JSONObject o,String... exclude){
        if(o==null)return 0; int h=o.length();
        java.util.Iterator<String> it=o.keys();
        while(it.hasNext()){String k=it.next(); boolean skip=false;
            for(String e:exclude)if(e.equals(k)){skip=true;break;}
            if(skip)continue;
            Object v=o.opt(k); h=PerfLogic.mix(h,k);
            if(v instanceof JSONObject)h=PerfLogic.mix(h,jsonHash((JSONObject)v));
            else if(v instanceof JSONArray)h=PerfLogic.mix(h,jsonArrayHash((JSONArray)v));
            else h=PerfLogic.mix(h,v==null?"":String.valueOf(v));}
        return h;}
    static int jsonArrayHash(JSONArray a){
        if(a==null)return 0; int h=a.length();
        for(int i=0;i<a.length();i++){Object v=a.opt(i);
            if(v instanceof JSONObject)h=PerfLogic.mix(h,jsonHash((JSONObject)v));
            else if(v instanceof JSONArray)h=PerfLogic.mix(h,jsonArrayHash((JSONArray)v));
            else h=PerfLogic.mix(h,v==null?"":String.valueOf(v));}
        return h;}
    java.util.Map<Integer,String> splitStateSeen=new java.util.HashMap<>(); boolean firstSplits=true;
    TextView commandTarget, stickyRecipient, opLogView; LinearLayout stickyBar; String memberQuery="";
    Set<Integer> expanded=new HashSet<>(); java.util.List<String> opLog=new java.util.ArrayList<>();
    java.util.Map<Integer,String> pendingWake=new java.util.HashMap<>(); int unreadChat=0;
    String recipientText(){if(selectAll||selected.isEmpty())return "全部成员";
        java.util.List<String> n=new java.util.ArrayList<>();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);if(isVisibleMember(m)&&selected.contains(m.optInt("id")))n.add(memberDisplayName(m));}
        return n.isEmpty()?"全部成员":String.join("、",n);}
    void updateSelectionUi(){String t=recipientText();if(commandTarget!=null)commandTarget.setText("老板点名："+t);
        if(stickyRecipient!=null)stickyRecipient.setText("接收人："+t);}
    void addOpLog(String x){String tm=new java.text.SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(new java.util.Date());
        opLog.add(0,tm+" "+x);while(opLog.size()>8)opLog.remove(opLog.size()-1);
        if(opLogView!=null)opLogView.setText("操作记录\n"+String.join("\n",opLog));}
    int quotaPct(String q){java.util.regex.Matcher m=java.util.regex.Pattern.compile("(\\d{1,3})").matcher(q==null?"":q);
        if(!m.find())return -1;return Math.min(100,Integer.parseInt(m.group(1)));}
    boolean dutyOfficial(JSONObject m){return m!=null&&clean(m,"duty").contains("官方连接");}
    // 连接方式：每个成员保留令牌直连/官方转发两选项，默认自动识别实际接入方式
    String connPref(JSONObject m){if(m==null)return "auto";
        String v=prefs().getString(serverKey("conn_mode")+"_"+m.optInt("id"),null);
        if(v==null&&!isPcMode())v=prefs().getString("conn_mode_"+m.optInt("id"),"auto");
        return v==null?"auto":v;}
    void saveConnPref(JSONObject m,String v){prefs().edit().putString(serverKey("conn_mode")+"_"+m.optInt("id"),v).apply();}
    boolean tokenVerified(JSONObject m){return m!=null&&(m.optBoolean("verified")||!clean(m,"verified_at").isEmpty()||clean(m,"token_status").startsWith("verified"));}
    boolean locallyKnownMember(JSONObject m){if(m==null)return false;int id=m.optInt("id");
        return id>0&&(id==genMemberId||!savedMemberToken(id).isEmpty()||!savedWakeId(id).isEmpty());}
    boolean isPlaceholderMember(JSONObject m){if(m==null)return true;
        return MemberVisibility.isPlaceholder(m.optInt("id"),m.optString("role"),clean(m,"name"),
            tokenVerified(m),clean(m,"last_seen"),PresenceControl.connected(m),
            m.has("connection_count")&&!m.isNull("connection_count")?m.optInt("connection_count"):0,
            clean(m,"last_connected_at"),clean(m,"last_ack_at"),m.optBoolean("online"),
            m.optString("state"),PresenceControl.forcedOffline(m),clean(m,"agent_version"),
            locallyKnownMember(m));}
    boolean isVisibleMember(JSONObject m){return m!=null&&!isPlaceholderMember(m);}
    java.util.List<JSONObject> hiddenPlaceholderMembers(){java.util.List<JSONObject> out=new java.util.ArrayList<>();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            if(m!=null&&isPlaceholderMember(m))out.add(m);}return out;}
    void pruneHiddenMemberSelection(){java.util.Iterator<Integer> it=selected.iterator();
        while(it.hasNext()){JSONObject m=findMember(it.next());if(m!=null&&isPlaceholderMember(m))it.remove();}
        java.util.Iterator<Integer> ex=expanded.iterator();
        while(ex.hasNext()){JSONObject m=findMember(ex.next());if(m!=null&&isPlaceholderMember(m))ex.remove();}}
    boolean isOfficial(JSONObject m){ // 实际生效方式：手动优先；自动时令牌已验证=直连，未验证且分工官方=转发
        if(m==null||"admin".equals(m.optString("role")))return false;
        String pref=connPref(m);
        if("official".equals(pref))return true;
        if("token".equals(pref))return false;
        if(tokenVerified(m))return false;
        return dutyOfficial(m);}
    String connLabel(JSONObject m){
        if(m==null||"admin".equals(m.optString("role")))return "";
        boolean on=presenceReachable(m);
        if(PresenceControl.forcedOffline(m))return "⛔强制离线";
        if(isOfficial(m))return "🔗官方连接·Jarvis转发";
        if(tokenVerified(m))return "🔑令牌直连"+(on?"·在线":"·已验证离线");
        return dutyOfficial(m)?"🔗官方连接·Jarvis转发":"🔑令牌直连·待验证";}
    String connDetail(JSONObject m){
        String pref=connPref(m);
        String mode="official".equals(pref)?"手动指定官方转发":"token".equals(pref)?"手动指定令牌直连":"自动识别";
        return "连接方式："+connLabel(m)+"（"+mode+"，可在下方切换；令牌与官方转发都保留）";}
    String assistantName(){String fb="助理";
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);if(!isVisibleMember(m)||"admin".equals(m.optString("role")))continue;
            String nm=clean(m,"name");
            if(clean(m,"duty").contains("助理"))return nm.isEmpty()?fb:nm;
            if(nm.equals("助理")||nm.equals("Jarvis")||nm.equals("小助理"))fb=nm;}
        return fb;}
    String roleLabel(JSONObject m){
        if(m==null)return "";
        if("admin".equals(m.optString("role")))return "老板";
        String title=clean(m,"title");
        if(!title.isEmpty())return title;
        String fixed=MemberTitle.fixedTitle(clean(m,"name"),m.optString("role"));
        if(!fixed.isEmpty())return fixed;
        return MemberTitle.shortDuty(clean(m,"duty"));}
    void showOfficialTask(JSONObject m){showOfficialTask(m,"");}
    void showOfficialTask(JSONObject m,String prefill){
        String name=clean(m,"name");
        LinearLayout w=new LinearLayout(this);w.setOrientation(LinearLayout.VERTICAL);w.setPadding(dp(20),dp(8),dp(20),0);
        w.addView(tv("「"+name+"」是官方连接成员，令牌已备好、可以不用。任务会发到群里 @"+assistantName()+"，由 Jarvis 通过官方连接转发给他，结果同步回群里。",13,SUB,false));
        EditText in=dlg(new EditText(this));in.setHint("写清要他做的事…");in.setText(prefill);in.setTextColor(TEXT);in.setMinLines(3);in.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams il=new LinearLayout.LayoutParams(-1,-2);il.topMargin=dp(10);w.addView(in,il);
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme()).setTitle("派任务给「"+name+"」· 官方连接").setView(w)
            .setPositiveButton("发送",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String t=in.getText().toString().trim();
            if(t.isEmpty()){toast("先写任务");in.requestFocus();return;}
            dialog.dismiss();
            sendChatRaw("@"+assistantName()+" 请通过官方连接派给"+name+"："+t+"，结果同步回群里。",
                "已发给"+assistantName()+"转发「"+name+"」",()->showOfficialTask(m,t));
        }));
        dialog.show();in.requestFocus();
    }
    String heartbeatText(String ls){if(ls==null||ls.isEmpty())return "最后在线：无";
        try{java.util.Date d=new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.CHINA).parse(ls);
            long sec=Math.max(0,(System.currentTimeMillis()-d.getTime())/1000);
            String ago=sec<60?sec+"秒前":sec<3600?(sec/60)+"分钟前":(sec/3600)+"小时前";
            return "最后在线："+ls.substring(5)+"（"+ago+"）";}catch(Exception e){return "最后在线："+ls;}}
    View quotaBar(int pct){LinearLayout outer=new LinearLayout(this);outer.setOrientation(LinearLayout.HORIZONTAL);
        outer.setBackground(bg(UiTokens.trackContainer(dark),8,0));outer.setLayoutParams(new LinearLayout.LayoutParams(-1,dp(10)));
        if(pct>0){View fill=new View(this);fill.setBackground(bg(pct>=80?UiTokens.DANGER:VIOLET,8,0));
            outer.addView(fill,new LinearLayout.LayoutParams(0,-1,Math.max(1,pct)));
            View rest=new View(this);outer.addView(rest,new LinearLayout.LayoutParams(0,-1,Math.max(1,100-pct)));}
        return outer;}
    void confirmEmergency(){new AlertDialog.Builder(this,dlgTheme()).setTitle("确认紧急呼叫？")
        .setMessage("将通知全体立刻回复，正在做的事暂停汇报。")
        .setPositiveButton("确认发送",(d,w)->{addOpLog("已发送紧急呼叫");sendMiscChat("紧急呼叫：全体立刻回复在线状态，正在做的事暂停汇报。",null,null);})
        .setNegativeButton("取消",null).show();}
    void confirmRestart(JSONObject m){String name=m==null?"全体成员":clean(m,"name");
        String[] reasons={"离线无响应","持久连接卡住","任务长时间无进展","例行重启"};
        new AlertDialog.Builder(this,dlgTheme()).setTitle("确认重启 "+name+"？").setItems(reasons,(d,w)->{
            addOpLog("已发送重启："+name+"（"+reasons[w]+"）");
            if(m==null)wakeAll(true,reasons[w]);else wakeMember(m,true,reasons[w]);}).show();}
    String presenceStateLabel(JSONObject m){return PresenceControl.stateLabel(m,isOfficial(m));}
    boolean presenceReachable(JSONObject m){return PresenceControl.isReachable(m,isOfficial(m));}
    void setPresenceStatus(String text,int color){
        if(presenceStatusView!=null){presenceStatusView.setText(text);presenceStatusView.setTextColor(color);}
    }
    void stopPresencePulse(){
        if(presencePulse!=null){presencePulse.cancel();presencePulse=null;}
        if(presenceWakeAllBtn!=null){presenceWakeAllBtn.setAlpha(1f);presenceWakeAllBtn.setScaleX(1f);presenceWakeAllBtn.setScaleY(1f);}
        if(presenceOfflineAllBtn!=null){presenceOfflineAllBtn.setAlpha(1f);presenceOfflineAllBtn.setScaleX(1f);presenceOfflineAllBtn.setScaleY(1f);}
    }
    void applyPresenceBusy(){
        boolean pc=isPcMode();
        if(presenceWakeAllBtn!=null){
            boolean executing=presenceBusy&&PresenceControl.WAKE_ALL.equals(presenceBusyMode);
            presenceWakeAllBtn.setText(executing?"⚡ 唤醒中…":"⚡ 一键唤醒全部");
            presenceWakeAllBtn.setEnabled(!presenceBusy);
            presenceWakeAllBtn.setAlpha(presenceBusy&&!executing?0.55f:pc?1f:0.82f);
        }
        if(presenceOfflineAllBtn!=null){
            boolean executing=presenceBusy&&PresenceControl.OFFLINE_ALL.equals(presenceBusyMode);
            presenceOfflineAllBtn.setText(executing?"⏻ 离线中…":"⏻ 一键离线全部");
            presenceOfflineAllBtn.setEnabled(!presenceBusy);
            presenceOfflineAllBtn.setAlpha(presenceBusy&&!executing?0.55f:pc?1f:0.82f);
        }
        stopPresencePulse();
        if(presenceBusy){
            Button target=PresenceControl.WAKE_ALL.equals(presenceBusyMode)?presenceWakeAllBtn
                :PresenceControl.OFFLINE_ALL.equals(presenceBusyMode)?presenceOfflineAllBtn:null;
            if(target!=null){
                presencePulse=android.animation.ObjectAnimator.ofPropertyValuesHolder(target,
                    android.animation.PropertyValuesHolder.ofFloat("scaleX",1f,1.035f),
                    android.animation.PropertyValuesHolder.ofFloat("scaleY",1f,1.035f),
                    android.animation.PropertyValuesHolder.ofFloat("alpha",1f,0.72f));
                presencePulse.setDuration(520);
                presencePulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                presencePulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);
                presencePulse.start();
            }
        }
    }
    void confirmPresenceControl(String mode,JSONObject member){
        if(presenceBusy){toast("正在执行"+PresenceControl.modeLabel(presenceBusyMode)+"，请勿重复点击");return;}
        if(token.isEmpty()){toast("先填群主令牌");return;}
        if(!isPcMode()){
            String msg="电脑服务器在线控制";
            setPresenceStatus(msg+"后使用一键唤醒/离线",UiTokens.WARNING);
            new AlertDialog.Builder(this,dlgTheme()).setTitle("电脑服务器专属")
                .setMessage("一键唤醒/一键离线走电脑服务器真实生效。")
                .setPositiveButton("看电脑服务器状态",(d,w)->showPage("server"))
                .setNegativeButton("取消",null).show();
            return;
        }
        if(member!=null&&isPlaceholderMember(member)){toast("占位账号已隐藏，不发送唤醒/离线");return;}
        if(member!=null&&PresenceControl.isProtected(member)){
            toast("老板与 Jarvis 助理受保护，不能离线");
            return;
        }
        String name=member==null?"五名外部成员":"「"+clean(member,"name")+"」";
        boolean wake=PresenceControl.isWake(mode);
        String title=PresenceControl.isAll(mode)
            ?(wake?"一键唤醒全部？":"确认一键离线全部？")
            :(wake?"唤醒"+name+"？":"确认离线"+name+"？");
        String message=wake
            ?"将清除"+name+"的强制离线状态并通过持久连接推送唤醒。\n\n已连接成员会立即收到；进程已完全断开的成员不能隔空保证送达，需要其客户端重新连接后才会生效。老板与 Jarvis 助理不受影响。"
            :"将把"+name+"设为强制离线，服务器会断开其持久连接。\n\n被离线成员不能靠心跳复活；只有再次点唤醒后才可重连。老板与 Jarvis 助理不受影响。";
        new AlertDialog.Builder(this,dlgTheme()).setTitle(title).setMessage(message)
            .setPositiveButton(wake?"确认唤醒":"确认离线",(d,w)->executePresenceControl(mode,member))
            .setNegativeButton("取消",(d,w)->setPresenceStatus("已取消"+PresenceControl.modeLabel(mode)+"，成员状态未改变",SUB))
            .show();
    }
    void executePresenceControl(String mode,JSONObject member){
        if(member!=null&&isPlaceholderMember(member)){toast("占位账号已隐藏，不发送唤醒/离线");return;}
        if(presenceBusy){toast("正在执行，请勿重复点击");return;}
        if(!isPcMode()){
            setPresenceStatus("电脑服务器在线控制",SUB);
            toast("电脑服务器在线控制");
            return;
        }
        final String modeAtStart=serverMode;
        final int memberId=member==null?0:member.optInt("id");
        final String memberName=member==null?"五名外部成员":clean(member,"name");
        presenceBusy=true;presenceBusyMode=mode;presenceBusyServerMode=modeAtStart;presenceBusyMemberId=memberId;
        applyPresenceBusy();sigMembers="";sigMemberAdmin="";renderMembers();renderMemberAdmin();
        setPresenceStatus(PresenceControl.executingLabel(mode)+" 正在向电脑服务器发送单次控制请求…",VIOLET);
        addOpLog("开始"+PresenceControl.modeLabel(mode)+(member==null?"":"："+memberName));
        JSONObject body=PresenceControl.requestBody(mode,memberId);
        // 写请求只走当前手动选定的电脑线路；Net 对 PC 写请求只试一条线路，不跨服务器重试。
        Net.api(PC_SERVER,token,"POST",PresenceControl.ACTION,body,(d,e,ch)->{
            boolean sameLine=modeAtStart.equals(serverMode)&&isPcMode();
            presenceBusy=false;presenceBusyMode="";presenceBusyServerMode="";presenceBusyMemberId=0;
            applyPresenceBusy();
            if(!sameLine){
                // 旧回调不写入当前视图。
                sigMembers="";sigMemberAdmin="";renderMembers();renderMemberAdmin();
                return;
            }
            if(d!=null&&d.optBoolean("ok")){
                mergePresenceAffected(d);
                String summary=PresenceControl.successSummary(mode,d);
                setPresenceStatus(summary,UiTokens.SUCCESS);
                addOpLog(summary);
                toast(PresenceControl.modeLabel(mode)+"已提交，正在刷新真实状态");
                sigMembers="";sigMemberAdmin="";renderMembers();renderOverview();renderMemberAdmin();updateChatStatus();
                fetchMembersAfterPresence();
                handler.postDelayed(()->{if(isPcMode())fetchMembersAfterPresence();},1600);
            }else{
                String msg=PresenceControl.errorMessage(d,e,true);
                setPresenceStatus(msg,UiTokens.DANGER);
                addOpLog(msg);
                toast(msg);
                sigMembers="";sigMemberAdmin="";renderMembers();renderMemberAdmin();
            }
        });
    }
    void mergePresenceAffected(JSONObject response){
        JSONArray affected=PresenceControl.affectedMembers(response);
        if(affected.length()==0)return;
        for(int i=0;i<affected.length();i++){
            JSONObject patch=affected.optJSONObject(i);if(patch==null)continue;
            int id=patch.optInt("id",patch.optInt("member_id",0));if(id<=0)continue;
            JSONObject current=findMember(id);if(current==null)continue;
            java.util.Iterator<String> keys=patch.keys();
            while(keys.hasNext()){
                String key=keys.next();
                if("token".equals(key)||"token_hash".equals(key))continue;
                try{current.put(key,patch.opt(key));}catch(Exception ignored){}
            }
            if(!current.has("id")){try{current.put("id",id);}catch(Exception ignored){}}
        }
    }
    void fetchMembersAfterPresence(){
        if(fetchingMembers){presenceRefreshQueued=true;return;}
        fetchMembers();
    }
    void addPresenceButtons(LinearLayout parent,JSONObject m,int heightDp){
        if(isPlaceholderMember(m))return;
        if(PresenceControl.isProtected(m)){
            TextView note=tv("老板 / Jarvis 助理受保护：不提供离线按钮，避免切断控制面",12,SUB,true);
            note.setGravity(Gravity.CENTER);note.setMinHeight(dp(heightDp));
            LinearLayout.LayoutParams nlp=new LinearLayout.LayoutParams(-1,-2);nlp.topMargin=dp(8);
            parent.addView(note,nlp);
            return;
        }
        LinearLayout row=hbox();
        boolean executingThis=presenceBusy&&presenceBusyMemberId==m.optInt("id");
        Button wake=pill(executingThis&&PresenceControl.WAKE_MEMBER.equals(presenceBusyMode)?"唤醒中…":"⚡ 唤醒",
            UiTokens.TEAL_DARK,UiTokens.ON_PRIMARY);
        Button offline=pill(executingThis&&PresenceControl.OFFLINE_MEMBER.equals(presenceBusyMode)?"离线中…":"⏻ 离线",
            UiTokens.DANGER,UiTokens.ON_PRIMARY);
        wake.setEnabled(!presenceBusy);offline.setEnabled(!presenceBusy);
        wake.setAlpha(presenceBusy&&!executingThis?0.55f:isPcMode()?1f:0.82f);
        offline.setAlpha(presenceBusy&&!executingThis?0.55f:isPcMode()?1f:0.82f);
        wake.setOnClickListener(v->confirmPresenceControl(PresenceControl.WAKE_MEMBER,m));
        offline.setOnClickListener(v->confirmPresenceControl(PresenceControl.OFFLINE_MEMBER,m));
        row.addView(wake,new LinearLayout.LayoutParams(0,dp(heightDp),1));
        LinearLayout.LayoutParams olp=new LinearLayout.LayoutParams(0,dp(heightDp),1);olp.leftMargin=dp(8);
        row.addView(offline,olp);
        LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2);rlp.topMargin=dp(8);
        parent.addView(row,rlp);
    }
    void showHelp(){new AlertDialog.Builder(this,dlgTheme()).setTitle("使用说明")
        .setMessage("分工：凤雏项目经理拆分安排，卧龙技术部长，颜良文丑技术组，潘凤测试兼检验（直属凤雏和助理、不归技术部管），助理只验收汇总并督促整改；老板最高。"+ChiefSplitFlow.HELP_LINE+DecisionChain.ASSISTANT_ACTIVE_REPLY+"成员持久连接在线，额度80%以上标红预警。")
        .setPositiveButton("知道了",null).show();}
    long lastMsgId=0; int notifyId=100; boolean firstMsgs=true;
    int dp(float v){return Math.round(v*0.82f*getResources().getDisplayMetrics().density);} // 紧凑适中：控件约41-44dp，一屏看到更多信息
    SharedPreferences prefs(){return getSharedPreferences("dashboard",MODE_PRIVATE);}
    String clean(JSONObject o,String k){Object v=o==null?null:o.opt(k);if(v==null||v==JSONObject.NULL)return "";String t=String.valueOf(v).trim();return "null".equalsIgnoreCase(t)?"":t;}

    /** v2.9.14 单线路迁移：强制电脑服务器，清 Cloudflare 限额令牌/缓存，
        本机绩效/项目流转/汇报分类等旧线路记录迁到电脑口径，不丢数据。 */
    void migrateToPcOnly(){
        SharedPreferences.Editor ed=prefs().edit();
        ed.putString("server_mode","pc");
        ed.remove("cf_quota_token1_enc").remove("cf_quota_token2_enc")
          .remove("cf_quota_cache");
        String[] bases={"performance_records_v1","project_task_flow_v1"};
        for(String base:bases){
            String pc=prefs().getString(base+"_pc","");
            String cf=prefs().getString(base+"_cloudflare","");
            if((pc==null||pc.isEmpty())&&cf!=null&&!cf.isEmpty())
                ed.putString(base+"_pc",cf);
        }
        for(java.util.Map.Entry<String,?> e:prefs().getAll().entrySet()){
            String k=e.getKey();
            if(k.startsWith("report_category_cloudflare_")){
                String nk="report_category_pc_"+k.substring("report_category_cloudflare_".length());
                if(!prefs().contains(nk))ed.putString(nk,String.valueOf(e.getValue()));
            }
            if(k.equals("report_reporters_cloudflare")&&!prefs().contains("report_reporters_pc"))
                ed.putString("report_reporters_pc",String.valueOf(e.getValue()));
        }
        ed.apply();
    }
    protected void onCreate(Bundle b){super.onCreate(b);
        dark=prefs().getBoolean("dark",false); palette(); token=prefs().getString("center_token","");
        serverMode="pc"; migrateToPcOnly();
        chatSessionId=prefs().getInt(serverKey("chat_session_id"),0);
        loadChatMode();loadReportSelection();
        taskSessionId=prefs().getInt(serverKey("task_session_id"),0);
        autoFollow=prefs().getBoolean("chat_auto_follow",true);
        chatSessionPinned=prefs().getBoolean("chat_session_pinned",false);
        String sec=getIntent()!=null?getIntent().getStringExtra("section"):null; if(sec!=null)section=sec;
        build(); if(!token.isEmpty())refreshAll(); scrollToSection(section);
    }
    protected void onNewIntent(Intent it){super.onNewIntent(it);setIntent(it);
        String sec=it!=null?it.getStringExtra("section"):null; if(sec!=null){section=sec;build();if(!token.isEmpty())refreshAll();scrollToSection(section);}}
    void scrollToSection(String sec){showPage(sec==null?"center":sec);}
    LinearLayout pageShell(String title,String sub,String actionLabel,Runnable action,LinearLayout[] out){return pageShell(title,sub,actionLabel,action,out,"center");}
    LinearLayout pageShell(String title,String sub,String actionLabel,Runnable action,LinearLayout[] out,String backTo){
        LinearLayout page=new LinearLayout(this);page.setOrientation(LinearLayout.VERTICAL);page.setVisibility(View.GONE);
        LinearLayout hd=hbox();hd.setPadding(dp(12),dp(10),dp(12),dp(6));
        Button back=pill("‹ 返回",INPUT,TEXT);back.setOnClickListener(v->showPage(backTo));
        hd.addView(back,new LinearLayout.LayoutParams(dp(84),dp(54)));
        LinearLayout tt=new LinearLayout(this);tt.setOrientation(LinearLayout.VERTICAL);tt.setPadding(dp(10),0,dp(6),0);
        tt.addView(tv(title,18,TEXT,true));tt.addView(tv(sub,12,SUB,false));
        hd.addView(tt,new LinearLayout.LayoutParams(0,-2,1));
        if(actionLabel!=null){Button ab=pill(actionLabel,VIOLET,UiTokens.ON_PRIMARY);ab.setOnClickListener(v->action.run());
            hd.addView(ab,new LinearLayout.LayoutParams(dp(104),dp(54)));}
        page.addView(hd);
        ScrollView sv=new ScrollView(this);sv.setFillViewport(false);
        LinearLayout bd=new LinearLayout(this);bd.setOrientation(LinearLayout.VERTICAL);
        bd.setPadding(dp(16),dp(4),dp(16),dp(20));bd.setLayoutParams(new ScrollView.LayoutParams(-1,-2));
        sv.addView(bd);page.addView(sv,new LinearLayout.LayoutParams(-1,0,1));
        out[0]=bd;return page;}
    void showPage(String sec){
        if(sec==null)sec="center";
        if(!java.util.Arrays.asList("center","members","command","more","split","projectTasks","performance","chiefSplit","tasks","files","memory","chat","discuss","report","shared","chatSessions","taskSessions","member","rules","local","server").contains(sec))sec="center";
        String prevSection=section;
        // v2.9.27 默认进聊天落总聊天：从别页进聊天且停在空普通项目（非刚手动点开的）
        // 直接落总聊天，不让老板对着空项目；手动点分类/新建项目 3 秒内不抢。
        if("chat".equals(sec)&&!selectingChatMode
                &&!"chat".equals(prevSection)&&!"discuss".equals(prevSection)
                &&!"chatSessions".equals(prevSection)
                &&System.currentTimeMillis()-lastManualChatSwitchAt>3000
                &&sessions.length()>0){
            JSONObject cur=findSessionById(chatSessionId);
            int generalId=generalChatSessionId();
            boolean emptyOrdinary=cur!=null&&ChatMode.isEmptyOrdinaryProject(
                cur.optInt("item_count"),sessLastId(cur),
                chatSessionId==generalId,isTotalDivisionSessionObj(cur));
            int landing=ChatMode.landingChatSessionId(chatSessionId,generalId,
                cur!=null||knownTotalDivisionIds().contains(chatSessionId),
                emptyOrdinary);
            if(landing!=chatSessionId)switchChatSession(landing,true);
        }
        if(!sec.equals(section)){stopAudio();pauseInlineVideos();} // 切页停音乐/卡内视频，不后台偷偷响
        section=sec;refreshNavSel();
        if(appHead!=null)appHead.setVisibility(("chat".equals(sec)||"discuss".equals(sec)||"report".equals(sec))?View.GONE:View.VISIBLE);
        if(scroll!=null)scroll.setVisibility("center".equals(sec)?View.VISIBLE:View.GONE);
        if(chatPage!=null)chatPage.setVisibility(("chat".equals(sec)||"discuss".equals(sec))?View.VISIBLE:View.GONE);
        if(reportPage!=null)reportPage.setVisibility("report".equals(sec)?View.VISIBLE:View.GONE);
        if(sharedPage!=null)sharedPage.setVisibility(SharedArea.SECTION.equals(sec)?View.VISIBLE:View.GONE);
        if(splitPage!=null)splitPage.setVisibility("split".equals(sec)?View.VISIBLE:View.GONE);
        if(projectTaskPage!=null)projectTaskPage.setVisibility("projectTasks".equals(sec)?View.VISIBLE:View.GONE);
        if(performancePage!=null)performancePage.setVisibility("performance".equals(sec)?View.VISIBLE:View.GONE);
        if(chiefSplitPage!=null)chiefSplitPage.setVisibility("chiefSplit".equals(sec)?View.VISIBLE:View.GONE);
        if(taskPage!=null)taskPage.setVisibility("tasks".equals(sec)?View.VISIBLE:View.GONE);
        if(filePage!=null)filePage.setVisibility("files".equals(sec)?View.VISIBLE:View.GONE);
        if(memPage!=null)memPage.setVisibility("memory".equals(sec)?View.VISIBLE:View.GONE);
        if(chatSessPage!=null)chatSessPage.setVisibility("chatSessions".equals(sec)?View.VISIBLE:View.GONE);
        if(taskSessPage!=null)taskSessPage.setVisibility("taskSessions".equals(sec)?View.VISIBLE:View.GONE);
        if(memberPage!=null)memberPage.setVisibility("member".equals(sec)?View.VISIBLE:View.GONE);
        if(rulesPage!=null)rulesPage.setVisibility("rules".equals(sec)?View.VISIBLE:View.GONE);
        if(memberManagePage!=null)memberManagePage.setVisibility("members".equals(sec)?View.VISIBLE:View.GONE);
        if(commandPage!=null)commandPage.setVisibility("command".equals(sec)?View.VISIBLE:View.GONE);
        if(morePage!=null)morePage.setVisibility("more".equals(sec)?View.VISIBLE:View.GONE);
        if(localPage!=null)localPage.setVisibility("local".equals(sec)?View.VISIBLE:View.GONE);
        if(serverPage!=null)serverPage.setVisibility("server".equals(sec)?View.VISIBLE:View.GONE);
        if(buildingView!=null)buildingView.setActive("center".equals(sec));
        if("server".equals(sec)){renderServerPage();fetchPcStatus(false);}
        if("center".equals(sec)){fetchPcStatus(false);fetchOverview();}
        updatePcStatusAnimation();
        if("local".equals(sec))renderLocalGroup();
        if(stickyBar!=null)stickyBar.setVisibility("command".equals(sec)?View.VISIBLE:View.GONE);
        if("chat".equals(sec)||"discuss".equals(sec)){
            // kind 强绑定：总分工会话只在聊天区以总分工模式看，进讨论区先切回总聊天；
            // 非总分工会话残留总分工模式（旧版/本地页）回普通，不串发
            if("discuss".equals(sec)&&isTotalDivisionSession(chatSessionId))
                switchChatSession(0,true);
            if("chat".equals(sec)&&isTotalDivisionSession(chatSessionId)
                    &&!ChatMode.TOTAL_DIVISION.equals(chatMode)){
                chatMode=ChatMode.TOTAL_DIVISION;discussionStarted=false;saveChatMode();}
            if("chat".equals(sec)&&!isTotalDivisionSession(chatSessionId)
                    &&ChatMode.TOTAL_DIVISION.equals(chatMode)){
                chatMode=ChatMode.NORMAL;discussionStarted=false;saveChatMode();}
            // 讨论独立入口：进讨论区自动讨论模式，进聊天自动普通分区，模式与入口不冲突
            if("discuss".equals(sec)&&!ChatMode.DISCUSS.equals(chatMode)){
                chatMode=ChatMode.DISCUSS;discussionStarted=localDiscussionActive
                    ||"active".equals(chatDiscussionStatus);saveChatMode();}
            if("chat".equals(sec)&&ChatMode.DISCUSS.equals(chatMode)){
                chatMode=ChatMode.NORMAL;discussionStarted=false;saveChatMode();}
            // 只清当前会话的新消息；总聊天/其他项目有新消息时角标与分类条红标保留提醒
            markChatSessionSeen(chatSessionId);
            refreshNavSel();updateChatModeTitle();renderChatModes();
            fetchFreeChat(false); // 进聊天/讨论页立刻同步自由交流真实状态
            reloadChatChannelIfNeeded();
            updateChatPartitionUi();updateDiscussChrome();renderChatFull(true);scrollChatBottom();
            fetchOverview();}
        if("report".equals(sec)){renderReports();fetchReports();fetchSessions();fetchOverview();}
        if(SharedArea.SECTION.equals(sec)){renderShared();fetchShared(false);}
        if("split".equals(sec))fetchSplits();
        if("projectTasks".equals(sec)){renderProjectTasks();fetchSplits();fetchMembers();}
        if("performance".equals(sec))renderPerformance();
        if("chiefSplit".equals(sec)){renderChiefSplits();fetchChiefSplits(false);}
        if("chatSessions".equals(sec)||"taskSessions".equals(sec)){fetchSessions();renderSessions();}
        if("tasks".equals(sec))fetchTasks();
        if("member".equals(sec)){fetchMembers();renderMemberAdmin();}
        if("members".equals(sec)||"command".equals(sec)||"center".equals(sec))fetchMembers();
        if("files".equals(sec))renderFiles();
        if("memory".equals(sec))fetchMemory();
        if("rules".equals(sec)){fetchRules();renderPendingRules();}
        flushDirty(sec);
    }
    /** 进页补渲染隐藏期间标脏的列表（数据已同步，只差画这一页）。 */
    void flushDirty(String sec){
        if("center".equals(sec)){if(dirtyOverview){dirtyOverview=false;renderOverview();}
            if(dirtyPcStatus){dirtyPcStatus=false;renderPcStatus();}}
        else if("members".equals(sec)){if(dirtyMembers){dirtyMembers=false;renderMembers();}}
        else if("chat".equals(sec)||"discuss".equals(sec)){
            if(dirtyChat){dirtyChat=false;renderChatFull(true);scrollChatBottom();}
            lastBossStatusAt=0;updateBossStatus();}
        else if("report".equals(sec)){if(dirtyReports){dirtyReports=false;renderReports();}}
        else if("split".equals(sec)){if(dirtySplits){dirtySplits=false;renderSplits();}}
        else if("projectTasks".equals(sec)){if(dirtyProjectTasks){dirtyProjectTasks=false;renderProjectTasks();}}
        else if("chiefSplit".equals(sec)){if(dirtyChief){dirtyChief=false;renderChiefSplits();}}
        else if("tasks".equals(sec)){if(dirtyTasks){dirtyTasks=false;renderTasks();}}
        else if(SharedArea.SECTION.equals(sec)){if(dirtyShared){dirtyShared=false;renderShared();}}
        else if("files".equals(sec)){if(dirtyFiles){dirtyFiles=false;renderFiles();}}
        else if("memory".equals(sec)){if(dirtyMemory){dirtyMemory=false;renderMemory();}}
        else if("chatSessions".equals(sec)||"taskSessions".equals(sec)){
            if(dirtySessions){dirtySessions=false;renderSessions();}}
        else if("member".equals(sec)){if(dirtyMemberAdmin){dirtyMemberAdmin=false;renderMemberAdmin();}}
        else if("rules".equals(sec)){if(dirtyRules){dirtyRules=false;renderRules();}}
        else if("local".equals(sec)){if(dirtyLocal){dirtyLocal=false;renderLocalGroup();}}
        else if("server".equals(sec)){if(dirtyPcStatus){dirtyPcStatus=false;renderPcStatus();}}
        checkVisibleMediaLoads();
    }
    public void onBackPressed(){
        if("chatSessions".equals(section))showPage("chat");
        else if("taskSessions".equals(section))showPage("tasks");
        else if(java.util.Arrays.asList("split","projectTasks","performance","chiefSplit","files","memory","member","rules","local","server").contains(section))showPage("more");
        else if(!"center".equals(section))showPage("center");else super.onBackPressed();}
    void refreshNavSel(){
        for(java.util.Map.Entry<String,LinearLayout> e:navTiles.entrySet()){
            String key=e.getKey();
            boolean sel=key.equals(section)
                ||("center".equals(key)&&java.util.Arrays.asList("members","command").contains(section))
                ||("chat".equals(key)&&"chatSessions".equals(section))
                ||("discuss".equals(key)&&"chatSessions".equals(section)&&ChatMode.DISCUSS.equals(chatMode))
                ||("tasks".equals(key)&&"taskSessions".equals(section))
                ||("more".equals(key)&&java.util.Arrays.asList("split","projectTasks","performance","chiefSplit","files","memory","member","rules","server").contains(section));
            LinearLayout tile=e.getValue(); NavIconView ic=navIcons.get(key); TextView lb=navLabels.get(key);
            if(ic==null||lb==null)continue;
            int badge=0;
            if("tasks".equals(key)){for(int i=0;i<tasks.length();i++){JSONObject t=tasks.optJSONObject(i);
                if(t!=null&&!("done".equals(t.optString("status"))||"completed".equals(t.optString("status"))))badge++;}}
            if("chat".equals(key))badge=unreadChat;
            if("report".equals(key))badge=reportUnreadCount();
            // 签名没变不重绘：轮询回调每几秒调到这里，旧版每格重建背景+启动画，滑动必卡
            int nsig=PerfLogic.navSig(sel,badge,dark,navMeta(key)[1]);
            Integer prev=navSigs.get(key);
            if(prev!=null&&prev==nsig)continue;
            boolean selChanged=prev==null||(prev!=nsig&&tile.getScaleX()!=(sel?1.04f:1f));
            navSigs.put(key,nsig);
            ic.setBadge(badge);
            lb.setText(navMeta(key)[1]);
            // 苹果风格：选中只用主题紫着色+浅紫胶囊底，未选灰色，不整块填色
            ic.setIconColor(sel?UiTokens.onSecondaryContainer(dark):SUB); lb.setTextColor(sel?TEXT:SUB);
            tile.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.RIPPLE_PRIMARY),
                bg(sel?UiTokens.secondaryContainer(dark):UiTokens.TRANSPARENT,999,0),bg(UiTokens.MASK,18,0)));
            tile.setElevation(0);
            if(selChanged)tile.animate().scaleX(sel?1.04f:1f).scaleY(sel?1.04f:1f).setDuration(180).start();
            else{tile.setScaleX(sel?1.04f:1f);tile.setScaleY(sel?1.04f:1f);}
        }
    }
    String[] navMeta(String key){
        if("tasks".equals(key))return new String[]{"tasks","任务"};
        if("chat".equals(key))return new String[]{"chat","聊天"};
        if("discuss".equals(key))return new String[]{"discuss","讨论"};
        if("report".equals(key))return new String[]{"report","汇报"};
        if(SharedArea.SECTION.equals(key))return new String[]{SharedArea.SECTION,SharedArea.LABEL};
        if("quad".equals(key))return new String[]{"quad","叠话"};
        if("replies".equals(key))return new String[]{"replies","回复"};
        if("more".equals(key))return new String[]{"more","更多"};
        return new String[]{"center","中心"};
    }
    // 跳账号看板/用量统计/导出导入账号：REORDER 回前台不叠栈，返回键回到本页「更多」
    void openBoard(String page,String action){
        Intent it=new Intent(this,MainActivity.class);it.putExtra("page",page);
        if(action!=null)it.putExtra("action",action);
        it.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(it);}
    // ---------- 汇报页：助理 / 技术部长 / 测试人员单独汇报 ----------
    void buildReportPage(){
        reportPage=new LinearLayout(this);reportPage.setOrientation(LinearLayout.VERTICAL);
        reportPage.setVisibility(View.GONE);reportPage.setBackground(decorBg());
        LinearLayout head=new LinearLayout(this);head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(12),dp(8),dp(12),dp(8));
        GradientDrawable hg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            UiTokens.headerGradient(dark));
        hg.setCornerRadii(new float[]{0,0,0,0,dp(16),dp(16),dp(16),dp(16)});
        head.setBackground(hg);head.setElevation(dp(5));
        LinearLayout titleRow=hbox();
        TextView reportTitle=tv("汇报",19,UiTokens.ON_PRIMARY,true);
        titleRow.addView(reportTitle,new LinearLayout.LayoutParams(0,-2,1));
        Button manage=pill("分类管理",UiTokens.headerButtonBg(dark),UiTokens.headerButtonText(dark));
        manage.setTextSize(UiTokens.textSize(12f));manage.setMinHeight(dp(36));manage.setMinimumHeight(dp(36));manage.setPadding(dp(6),0,dp(6),0);
        manage.setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        manage.setOnClickListener(v->showReportCategoryManager());
        titleRow.addView(manage,new LinearLayout.LayoutParams(dp(76),dp(36)));
        Button refresh=pill("刷新",UiTokens.headerChip(dark),UiTokens.ON_PRIMARY);
        refresh.setTextSize(UiTokens.textSize(12f));refresh.setMinHeight(dp(36));refresh.setMinimumHeight(dp(36));refresh.setPadding(dp(6),0,dp(6),0);
        refresh.setOnClickListener(v->{fetchReports(true);toast("正在刷新汇报…");});
        LinearLayout.LayoutParams refreshLp=new LinearLayout.LayoutParams(dp(54),dp(36));refreshLp.leftMargin=dp(6);
        titleRow.addView(refresh,refreshLp);
        head.addView(titleRow);
        reportSearch=new EditText(this);reportSearch.setHint("搜索汇报");
        reportSearch.setSingleLine(true);reportSearch.setText(reportQuery);
        reportSearch.setTextColor(TEXT);reportSearch.setHintTextColor(SUB);
        reportSearch.setPadding(dp(12),0,dp(12),0);reportSearch.setTextSize(UiTokens.textSize(13f));reportSearch.setBackground(bg(INPUT,16,LINE));
        reportSearch.setGravity(Gravity.CENTER_VERTICAL);
        reportSearch.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence a,int b,int c,int d){}
            public void onTextChanged(CharSequence a,int b,int c,int d){
                reportQuery=a.toString().trim();
                if(reportSearchDebounce!=null)handler.removeCallbacks(reportSearchDebounce);
                reportSearchDebounce=()->{sigReports="";renderReports();};
                handler.postDelayed(reportSearchDebounce,200);}
            public void afterTextChanged(Editable a){}});
        LinearLayout.LayoutParams searchLp=new LinearLayout.LayoutParams(-1,dp(38));searchLp.topMargin=dp(8);
        head.addView(reportSearch,searchLp);
        // 汇报人多选行：点汇报先选人，选谁只看谁；与下方分类筛选叠加
        LinearLayout reporterRow=hbox();
        reportReporterBtn=pill("选汇报人",UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);
        reportReporterBtn.setTextSize(UiTokens.textSize(12f));reportReporterBtn.setMinHeight(dp(38));reportReporterBtn.setMinimumHeight(dp(38));reportReporterBtn.setPadding(dp(8),0,dp(8),0);
        reportReporterBtn.setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        reportReporterBtn.setContentDescription("选择要看的汇报人，可多选");
        reportReporterBtn.setOnClickListener(v->showReportReporterPicker());
        reportReporterSummary=tv("",12.5f,UiTokens.ON_HEADER_SOFT,true);
        updateReportReporterUi();
        LinearLayout bossRow=hbox();
        bossRow.addView(reportReporterBtn,new LinearLayout.LayoutParams(0,dp(38),0.8f));
        reportBossBtn=pill("🔔 报告老板",UiTokens.DANGER,UiTokens.ON_PRIMARY);
        reportBossBtn.setTextSize(UiTokens.textSize(12f));reportBossBtn.setMinHeight(dp(38));reportBossBtn.setMinimumHeight(dp(38));reportBossBtn.setPadding(dp(8),0,dp(8),0);
        reportBossBtn.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        reportBossBtn.setContentDescription("只看成员报告老板和请老板拍板的内容");
        reportBossBtn.setOnClickListener(v->{reportApprovalDetail=false;reportFilter=ReportCenter.BOSS;renderReportFilters();sigReports="";renderReports();});
        LinearLayout.LayoutParams bossBtnLp=new LinearLayout.LayoutParams(0,dp(38),1.1f);bossBtnLp.leftMargin=dp(6);bossRow.addView(reportBossBtn,bossBtnLp);
        reportClearUnreadBtn=pill("清除全部未读",UiTokens.HEADER_BUTTON_BG,UiTokens.DANGER_DARK);
        reportClearUnreadBtn.setTextSize(UiTokens.textSize(12f));reportClearUnreadBtn.setMinHeight(dp(38));reportClearUnreadBtn.setMinimumHeight(dp(38));reportClearUnreadBtn.setPadding(dp(8),0,dp(8),0);
        reportClearUnreadBtn.setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        reportClearUnreadBtn.setContentDescription("把全部汇报未读标记为已读");
        reportClearUnreadBtn.setOnClickListener(v->confirmClearReportUnread());
        reportProjectBtn=pill("分类：全部（总聊天+项目）",UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);
        reportProjectBtn.setTextSize(UiTokens.textSize(11f));reportProjectBtn.setMinHeight(dp(38));reportProjectBtn.setMinimumHeight(dp(38));reportProjectBtn.setPadding(dp(6),0,dp(6),0);
        reportProjectBtn.setSingleLine(true);reportProjectBtn.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        reportProjectBtn.setOnClickListener(v->showReportProjectPicker());
        LinearLayout.LayoutParams projLp=new LinearLayout.LayoutParams(0,dp(38),1.0f);projLp.leftMargin=dp(6);bossRow.addView(reportProjectBtn,projLp);
        LinearLayout.LayoutParams clearLp=new LinearLayout.LayoutParams(0,dp(38),0.95f);clearLp.leftMargin=dp(6);
        bossRow.addView(reportClearUnreadBtn,clearLp);
        LinearLayout.LayoutParams bossLp=new LinearLayout.LayoutParams(-1,dp(38));bossLp.topMargin=dp(6);
        head.addView(bossRow,bossLp);
        HorizontalScrollView filterScroll=new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);filterScroll.setFillViewport(true);
        reportFilterRow=hbox();reportFilterRow.setGravity(Gravity.CENTER_VERTICAL);
        filterScroll.addView(reportFilterRow,new HorizontalScrollView.LayoutParams(-2,dp(38)));
        LinearLayout.LayoutParams filterLp=new LinearLayout.LayoutParams(-1,dp(38));filterLp.topMargin=dp(6);
        head.addView(filterScroll,filterLp);
        reportSummary=tv("正在读取汇报…",11.5f,UiTokens.ON_HEADER_SOFT,true);
        reportSummary.setMinHeight(dp(20));reportSummary.setGravity(Gravity.CENTER_VERTICAL);
        reportSummary.setSingleLine(false);reportSummary.setMaxLines(2);
        reportSummary.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(reportSummary);
        reportPage.addView(head);
        reportScroll=new ScrollView(this);reportScroll.setFillViewport(false);
        reportScroll.setOnScrollChangeListener((v,x,y,ox,oy)->checkVisibleMediaLoads());
        reportListBox=new LinearLayout(this);reportListBox.setOrientation(LinearLayout.VERTICAL);
        reportListBox.setPadding(dp(10),dp(8),dp(10),dp(14));
        reportListBox.setLayoutParams(new ScrollView.LayoutParams(-1,-2));
        reportScroll.addView(reportListBox);
        reportPage.addView(reportScroll,new LinearLayout.LayoutParams(-1,0,1));
        renderReportFilters();
    }
    void loadReportSelection(){
        reportSelectedIds=ReportCenter.parseReporterSelection(
            prefs().getString(ReportCenter.reporterSelectionKey(serverMode),""));
    }
    void saveReportSelection(){
        prefs().edit().putString(ReportCenter.reporterSelectionKey(serverMode),
            ReportCenter.serializeReporterSelection(reportSelectedIds)).apply();
    }
    java.util.List<JSONObject> reportableMembers(){
        java.util.List<JSONObject> out=new java.util.ArrayList<>();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            if(isVisibleMember(m)&&!"admin".equals(m.optString("role")))out.add(m);}
        return out;
    }
    String reportSelectedNames(){
        if(reportSelectedIds.isEmpty())return "全部汇报人";
        java.util.List<String> names=new java.util.ArrayList<>();
        for(JSONObject m:reportableMembers())
            if(reportSelectedIds.contains(m.optInt("id")))names.add(memberDisplayName(m));
        return names.isEmpty()?"已选 "+reportSelectedIds.size()+" 人":String.join("、",names);
    }
    void updateReportReporterUi(){
        if(reportReporterBtn!=null)reportReporterBtn.setText(
            reportSelectedIds.isEmpty()?"选汇报人":"汇报人 "+reportSelectedIds.size()+" 人");
        if(reportReporterSummary!=null)reportReporterSummary.setText(
            "只看："+reportSelectedNames()+"（与分类叠加）");
    }
    void showReportReporterPicker(){
        java.util.List<JSONObject> people=reportableMembers();
        if(people.isEmpty()){toast("暂无成员数据，先刷新成员再选汇报人");fetchMembers();return;}
        java.util.Set<Integer> temp=new java.util.LinkedHashSet<>();
        if(reportSelectedIds.isEmpty()){for(JSONObject m:people)temp.add(m.optInt("id"));}
        else temp.addAll(reportSelectedIds);
        LinearLayout outer=new LinearLayout(this);outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(18),dp(8),dp(18),dp(8));
        outer.addView(tv("勾选要看的汇报人，可多选；选谁只看谁。选择保存在本机并按当前线路隔离，与分类/未读/已处理筛选同时生效。",13,SUB,false));
        LinearLayout quick=hbox();quick.setPadding(0,dp(10),0,0);
        Button allBtn=pill("全部",INPUT,TEXT);Button noneBtn=pill("清空",INPUT,TEXT);
        quick.addView(allBtn,new LinearLayout.LayoutParams(0,dp(50),1));
        LinearLayout.LayoutParams noneLp=new LinearLayout.LayoutParams(0,dp(50),1);noneLp.leftMargin=dp(8);
        quick.addView(noneBtn,noneLp);
        outer.addView(quick);
        ScrollView sv=new ScrollView(this);
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0,dp(10),0,dp(10));sv.addView(list);
        outer.addView(sv,new LinearLayout.LayoutParams(-1,dp(400)));
        java.util.Map<Integer,CheckBox> boxes=new java.util.HashMap<>();
        for(JSONObject m:people){
            final int id=m.optInt("id");
            LinearLayout row=hbox();row.setPadding(dp(12),dp(6),dp(12),dp(6));
            row.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams rowLp=new LinearLayout.LayoutParams(-1,-2);rowLp.bottomMargin=dp(8);
            row.setLayoutParams(rowLp);
            CheckBox box=new CheckBox(this);box.setChecked(temp.contains(id));
            box.setContentDescription("看"+memberDisplayName(m)+"的汇报");
            box.setOnCheckedChangeListener((b,checked)->{if(checked)temp.add(id);else temp.remove(id);});
            boxes.put(id,box);
            row.addView(box,new LinearLayout.LayoutParams(dp(52),dp(52)));
            TextView label=tv(memberDisplayName(m)+" · "
                +ReportCenter.categoryLabel(reportCategoryOf(m)),14,TEXT,true);
            label.setSingleLine(false);label.setMaxLines(2);
            row.addView(label,new LinearLayout.LayoutParams(0,-2,1));
            row.setOnClickListener(v->box.setChecked(!box.isChecked()));
            list.addView(row);
        }
        allBtn.setOnClickListener(v->{temp.clear();
            for(JSONObject m:people)temp.add(m.optInt("id"));
            for(CheckBox b:boxes.values())b.setChecked(true);});
        noneBtn.setOnClickListener(v->{temp.clear();
            for(CheckBox b:boxes.values())b.setChecked(false);});
        new AlertDialog.Builder(this,dlgTheme()).setTitle("选汇报人（多选）").setView(outer)
            .setPositiveButton("保存", (d,w)->{
                if(temp.isEmpty()){toast("至少选一位汇报人，或点「全部」");showReportReporterPicker();return;}
                // 全勾选=全部，存空集；以后新增成员自动包含
                reportSelectedIds=temp.size()>=people.size()
                    ?new java.util.LinkedHashSet<>():new java.util.LinkedHashSet<>(temp);
                saveReportSelection();updateReportReporterUi();
                sigReports="";renderReports();refreshNavSel();
                toast("只看汇报人："+reportSelectedNames());
            })
            .setNegativeButton("取消",null).show();
    }
    void renderReportFilters(){
        if(reportFilterRow==null)return;
        reportFilterRow.removeAllViews();reportFilterBtns.clear();
        for(String[] item:ReportCenter.FILTERS){
            final String key=item[0];
            boolean sel=key.equals(reportFilter);
            Button b=pill(item[1],sel?UiTokens.ON_PRIMARY:(UiTokens.headerChip(dark)),
                sel?UiTokens.PRIMARY_DARK:UiTokens.ON_PRIMARY);
            b.setTextSize(UiTokens.textSize(12f));b.setPadding(dp(6),0,dp(6),0);b.setMinHeight(dp(36));b.setMinimumHeight(dp(36));
            b.setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            b.setContentDescription("筛选"+item[1]+"汇报");
            b.setOnClickListener(v->{reportApprovalDetail=false;reportFilter=key;renderReportFilters();sigReports="";renderReports();});
            reportFilterBtns.put(key,b);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(dp(ReportCenter.filterButtonWidthDp(item[1]+"（99）")),dp(36));
            if(reportFilterRow.getChildCount()>0)lp.leftMargin=dp(6);
            reportFilterRow.addView(b,lp);
        }
    }
    String reportCategoryOf(JSONObject member){
        if(member==null||isPlaceholderMember(member))return ReportCenter.HIDDEN;
        int id=member.optInt("id");
        String saved=prefs().getString(ReportCenter.categoryStorageKey(serverMode,id),null);
        if(saved!=null)return ReportCenter.normalizeCategory(saved);
        return ReportCenter.defaultCategory(id,clean(member,"name"),clean(member,"duty"));
    }
    String reportCategoryOf(int memberId,String name){
        java.util.Map<Integer,String> snap=assemblyCategories;
        if(snap!=null&&snap.containsKey(memberId))return snap.get(memberId);
        JSONObject member=findMember(memberId);
        if(member!=null)return reportCategoryOf(member);
        if(memberId==10)return ReportCenter.HIDDEN;
        String saved=prefs().getString(ReportCenter.categoryStorageKey(serverMode,memberId),null);
        if(saved!=null)return ReportCenter.normalizeCategory(saved);
        return ReportCenter.defaultCategory(memberId,name,"");
    }
    boolean reportState(String kind,String key){
        return prefs().getBoolean(ReportCenter.storageKey(serverMode,kind,key),false);
    }
    void setReportState(String kind,String key,boolean value){
        // 已读/已处理全局保存，刷新不能复活旧未读
        if("read".equals(kind)||"handled".equals(kind))
            prefs().edit().putBoolean(ReportCenter.sharedStateKey(kind,key),value).commit();
        else prefs().edit().putBoolean(ReportCenter.storageKey(serverMode,kind,key),value).apply();
    }
    String reportWatermark(){
        String w=prefs().getString(ReportCenter.watermarkKey(),"");
        if(w==null||w.isEmpty()){
            // 首次启用水位线：此前全部历史默认已读，之后新到的才算未读，不虚报旧日期。
            // 水位线与服务器时间同为北京时间口径，不随手机时区漂移。
            w=ReportCenter.formatBeijing(System.currentTimeMillis());
            prefs().edit().putString(ReportCenter.watermarkKey(),w).apply();
        }
        return w;
    }
    String reportWatermarkFor(JSONObject item){
        String w=reportWatermark();
        int sid=item.optInt("session_id");
        if(sid>0)w=ReportCenter.laterWatermark(w,
            prefs().getString(ReportCenter.projectWatermarkKey(sid),""));
        return w;
    }
    boolean reportIsRead(JSONObject item){
        String key=item.optString("key");
        String shared=ReportCenter.sharedStateKey("read",key);
        Boolean explicit=null;
        if(prefs().contains(shared))explicit=prefs().getBoolean(shared,false);
        else if(prefs().getBoolean(ReportCenter.storageKey("pc","read",key),false)
                ||prefs().getBoolean(ReportCenter.storageKey("cloudflare","read",key),false))
            explicit=Boolean.TRUE; // 旧版按线路已读迁移
        return ReportCenter.isReadByWatermark(item.optString("time"),reportWatermarkFor(item),explicit);
    }
    boolean reportIsHandled(JSONObject item){
        // 已完成/过期旧报告自动归档：不进报告老板，未经助理批准不要求老板同意。
        if(item.optBoolean("auto_archive"))return true;
        String key=item.optString("key");
        return prefs().getBoolean(ReportCenter.sharedStateKey("handled",key),false)
            ||prefs().getBoolean(ReportCenter.storageKey("pc","handled",key),false)
            ||prefs().getBoolean(ReportCenter.storageKey("cloudflare","handled",key),false);
    }
    boolean reportIsTestItem(JSONObject item){
        return item!=null&&ReportCenter.isTestSyncItem(item.optString("key"),
            item.optString("title"),item.optString("body"));
    }
    boolean reportIsDecided(JSONObject item){
        String d=reportDecisionOf(item);
        return "approved".equals(d)||"rejected".equals(d);
    }
    boolean reportIsBackfill(JSONObject item){
        return item!=null&&ReportCenter.isBackfillOldReport(
            item.optString("title")+"\n"+item.optString("body"));
    }
    /** 归档口径：本机归档/自动归档/结构化已归档，列表与计数共用。 */
    boolean reportIsArchived(JSONObject item){
        if(reportIsHandled(item))return true;
        ApprovalStatus st=structuredOf(item);
        return st!=null&&ReportCenter.APPROVAL_ARCHIVED.equals(st.status)
            &&!reportIsDecided(item);
    }
    /** 真实未读单一口径：计数/角标/列表/卡片共用。 */
    boolean reportIsUnread(JSONObject item){
        return ReportCenter.isRealUnread(reportIsRead(item),reportIsArchived(item),
            reportIsDecided(item),item.optBoolean("auto_archive"),
            reportIsBackfill(item),reportIsTestItem(item));
    }
    ReportCenter.CountRow reportCountRow(JSONObject item){
        return new ReportCenter.CountRow(reportEffBucket(item),
            item.optString("category"),reportIsRead(item),reportIsArchived(item),
            item.optInt("session_id"),reportIsDecided(item),reportIsTestItem(item),
            reportIsBackfill(item),item.optBoolean("auto_archive"));
    }
    /** 全局基集（v2.9.33）：只排除隐藏/测试，不受项目/汇报人/分类/搜索筛选影响，角标专用。 */
    java.util.List<JSONObject> reportGlobalItems(java.util.List<JSONObject> all){
        java.util.List<JSONObject> base=new java.util.ArrayList<>();
        for(JSONObject item:all){
            if(!ReportCenter.isGlobalBase(item.optString("category"),reportIsTestItem(item)))continue;
            base.add(item);
        }
        return base;
    }
    /** 列表基集：当前项目+汇报人范围内的快照（不含分类/搜索）；只影响列表与页内小计。 */
    java.util.List<JSONObject> reportBaseItems(java.util.List<JSONObject> all){
        java.util.List<JSONObject> base=new java.util.ArrayList<>();
        for(JSONObject item:all){
            if(ReportCenter.HIDDEN.equals(item.optString("category")))continue;
            if(reportIsTestItem(item))continue;
            if(!matchesReportProject(item))continue;
            if(!ReportCenter.matchesReporter(reportSelectedIds,item.optInt("member_id")))continue;
            base.add(item);
        }
        return base;
    }
    /** 结构化批准状态：优先服务器结构化字段，读不到回退群文字/本机记录。 */
    ApprovalStatus structuredOf(JSONObject item){
        if(item==null)return null;
        ApprovalStatus a=structuredApprovals.get(item.optString("key"));
        if(a!=null)return a;
        String status=item.optString("struct_status");
        if(status.isEmpty())return null;
        return new ApprovalStatus(item.optString("key"),status,
            item.optString("struct_current_level"),item.optString("struct_approver"),
            item.optString("struct_next_level"),item.optString("struct_time"),
            item.optString("struct_reason"),
            ApprovalStatus.parseBool(item.optString("struct_assistant_submitted")),
            ApprovalStatus.parseBool(item.optString("struct_boss_pending")),
            Boolean.TRUE.equals(ApprovalStatus.parseBool(
                item.optString("struct_awaiting_reason"))),
            item.optString("struct_pending_decision"),
            item.optString("struct_deadline"),item.optString("struct_submitter"),
            ApprovalStatus.parseBool(item.optString("struct_escalated")),
            item.optString("struct_escalated_from"),
            item.optString("struct_escalated_reason"),
            item.optString("struct_pending_since"));
    }
    String reportDecisionOf(JSONObject item){
        String dec=ApprovalStatus.effectiveDecision(structuredOf(item),
            item.optString("group_decision"),item.optString("group_decision_time"),
            prefs().getString("report_decision_"+item.optString("key"),""),
            prefs().getString("report_decision_time_"+item.optString("key"),""));
        if(!dec.isEmpty())return dec;
        // 批准记录本身（带理由）即已批准（本层），不显示未批准；
        // 无理由拟批准走待补理由，不算已批准。
        return ReportCenter.ownApprovalDecision(
            item.optString("name"),item.optString("body"));
    }
    /** 待补理由拟决定（结构化 awaiting_reason / 群里无理由批准 / 本条记录缺理由）。 */
    String reportAwaitingDecisionOf(JSONObject item){
        if(!reportDecisionOf(item).isEmpty())return "";
        ApprovalStatus st=structuredOf(item);
        if(st!=null&&st.isAwaitingReason())return st.intendedDecision();
        String own=ReportCenter.ownAwaitingReasonDecision(
            item.optString("name"),item.optString("body"));
        if(!own.isEmpty())return own;
        return item.optString("group_awaiting_decision");
    }
    String reportAwaitingWhoOf(JSONObject item){
        ApprovalStatus st=structuredOf(item);
        if(st!=null&&st.isAwaitingReason())
            return st.approver.isEmpty()?st.currentLevel:st.approver;
        if(!ReportCenter.ownAwaitingReasonDecision(
                item.optString("name"),item.optString("body")).isEmpty())
            return item.optString("name");
        return item.optString("group_awaiting_by");
    }
    /** 原始老板待拍板资格（不看决定状态）：只助理提交老板。 */
    boolean reportBossEligibleRaw(JSONObject item){
        if(reportIsTestItem(item))return false;
        String name=item.optString("name"),body=item.optString("body");
        ApprovalStatus st=structuredOf(item);
        if(st!=null&&(st.isBossPending()
                ||ReportCenter.isBossPendingItem(name,body,st.assistantSubmitted,
                    st.bossPending,st.currentLevel)))return true;
        if(ReportCenter.isBossPendingItem(name,body,null,null,""))return true;
        ReportCenter.StructuredReport sr=ReportCenter.parseStructuredReport(body);
        return sr!=null&&sr.bossPendingFor(name);
    }
    /** 红字口径：未决且助理提交老板才算待老板批准。 */
    boolean reportBossPendingOf(JSONObject item){
        return ReportCenter.bossDecisionCardEligible(reportEffBucket(item),
            reportApprovalStateOf(item),reportBossEligibleRaw(item),
            reportIsArchived(item),item.optBoolean("auto_archive"),
            reportIsTestItem(item),!reportAwaitingDecisionOf(item).isEmpty());
    }
    boolean reportEscalatedOf(JSONObject item){
        ApprovalStatus st=structuredOf(item);
        if(st!=null&&st.isEscalatedToAssistant(System.currentTimeMillis()))return true;
        ReportCenter.StructuredReport sr=
            ReportCenter.parseStructuredReport(item.optString("body"));
        return sr!=null&&ReportCenter.APPROVAL_PENDING.equals(reportApprovalStateOf(item))
            &&ReportCenter.isEscalationDue(sr.superior,item.optString("time"),
                System.currentTimeMillis());
    }
    /** 有效路由：结构化 current_level/待处理上级优先，超时升级后当前层助理。 */
    DecisionChain.Route reportRouteOf(JSONObject item){
        String body=item.optString("body");
        DecisionChain.Route fallback=DecisionChain.forSubmitter(
            item.optString("name"),item.optString("category"),body);
        ApprovalStatus st=structuredOf(item);
        long now=System.currentTimeMillis();
        if(st!=null&&st.isEscalatedToAssistant(now))
            return DecisionChain.forStructuredLevel("助理","助理",
                "老板（仅助理提交重大/最终）",fallback);
        ReportCenter.StructuredReport sr=ReportCenter.parseStructuredReport(body);
        if(sr!=null&&ReportCenter.isEscalationDue(sr.superior,
                item.optString("time"),now)
                &&ReportCenter.APPROVAL_PENDING.equals(reportApprovalStateOf(item)))
            return DecisionChain.forStructuredLevel("助理","助理",
                "老板（仅助理提交重大/最终）",fallback);
        if(st!=null&&(!st.currentLevel.isEmpty()||!st.approver.isEmpty()))
            return DecisionChain.forStructuredLevel(st.currentLevel,st.approver,
                st.nextLevel,fallback);
        if(sr!=null&&sr.hasSuperior())
            return DecisionChain.forStructuredLevel(
                sr.level.isEmpty()?sr.superior:sr.level,sr.superior,"",fallback);
        return fallback;
    }
    /** 下层待确认人（待卧龙/凤雏/助理确认文案用）。 */
    String reportConfirmerOf(JSONObject item){
        if(reportBossPendingOf(item))return "老板";
        DecisionChain.Route route=reportRouteOf(item);
        String who=DecisionChain.approverForLevel(route.level);
        return who.isEmpty()?route.approver:who;
    }
    java.util.Map<String,Object> jsonToMap(JSONObject o){
        java.util.Map<String,Object> m=new java.util.HashMap<>();
        if(o==null)return m;
        java.util.Iterator<String> it=o.keys();
        while(it.hasNext()){String k=it.next();Object v=o.opt(k);
            if(v!=null&&v!=JSONObject.NULL&&!(v instanceof JSONObject)&&!(v instanceof JSONArray))
                m.put(k,v);}
        return m;
    }
    void rememberStructured(ApprovalStatus a){
        if(a==null||a.key.isEmpty()||a.status.isEmpty())return;
        synchronized(structuredApprovals){
            ApprovalStatus old=structuredApprovals.get(a.key);
            if(old==null||!ApprovalStatus.laterThan(old.time,a.time))
                structuredApprovals.put(a.key,a);
        }
    }
    /** 扫描任意响应里的结构化批准数组/字典/内嵌字段，字段名兼容多套。 */
    void scanStructuredApprovals(JSONObject root){scanStructuredApprovals(root,"");}
    void scanStructuredApprovals(JSONObject root,String fallbackKey){
        if(root==null)return;
        String[] arrayKeys={"approvals","approval_statuses","report_approvals",
            "report_approval_status","approval_status","decisions","items","data","list"};
        for(String k:arrayKeys){
            JSONArray arr=root.optJSONArray(k);
            if(arr!=null)for(int i=0;i<arr.length();i++){
                JSONObject o=arr.optJSONObject(i);if(o==null)continue;
                rememberStructuredRaw(o);
                rememberStructured(ApprovalStatus.fromMap(jsonToMap(o),fallbackKey));
                scanStructuredApprovals(o,fallbackKey);
            }
            JSONObject dict=root.optJSONObject(k);
            if(dict!=null){
                rememberStructured(ApprovalStatus.fromMap(jsonToMap(dict),fallbackKey));
                java.util.Iterator<String> it=dict.keys();
                while(it.hasNext()){String key=it.next();
                    JSONObject o=dict.optJSONObject(key);
                    if(o!=null)rememberStructured(
                        ApprovalStatus.fromMap(jsonToMap(o),key));}
            }
        }
        rememberStructured(ApprovalStatus.fromMap(jsonToMap(root),fallbackKey));
    }

    void rememberStructuredRaw(JSONObject o){
        if(o==null)return;
        String key=o.optString("key");if(key.isEmpty())key=o.optString("report_key");
        if(key.isEmpty())return;
        if(ReportCenter.isTestSyncItem(key,o.optString("title"),o.optString("body")))return;
        if(!o.has("boss_pending")&&!o.has("assistant_submitted")&&!o.has("current_level"))return;
        structuredRaw.put(key,o);
    }
    /** 合成服务器结构化事项卡：群消息已代表同一key则不重复；无群消息也显示。 */
    void synthesizeStructuredItems(java.util.Map<String,JSONObject> byKey){
        for(JSONObject r:new java.util.ArrayList<>(structuredRaw.values())){
            String key=r.optString("key");if(key.isEmpty())key=r.optString("report_key");
            if(key.isEmpty()||byKey.containsKey(key))continue;
            boolean represented=false;
            for(JSONObject it:byKey.values()){
                if(it.optString("body").contains("key="+key)
                        ||it.optLong("source_id")==r.optLong("message_id")&&r.optLong("message_id")>0){
                    represented=true;break;}
            }
            if(represented)continue;
            if(ReportCenter.isTestSyncItem(key,r.optString("title"),r.optString("body")))continue;
            boolean assistantSubmitted=r.optBoolean("assistant_submitted");
            boolean bossPending=r.optBoolean("boss_pending");
            String level=r.optString("current_level");
            // 只合成助理提交老板（待拍板/已决定记录），下层积压不堆老板手机。
            if(!assistantSubmitted&&!bossPending)continue;
            String title=r.optString("title","助理提交事项");
            String body="【助理已批准提交老板】【重大事项】"+title+"\n"+r.optString("body");
            String judgment=r.optString("assistant_judgment");
            if(!judgment.isEmpty())body+="\n【助理判断】"+judgment;
            String name=r.optString("reporter_name");if(name.isEmpty())name="助理";
            String time=r.optString("updated_at");if(time.isEmpty())time=r.optString("created_at");
            JSONObject item=reportItem(key,"结构化同步",r.optLong("message_id"),
                r.optInt("reporter_id",2),name,time,title,body,"",
                r.optInt("session_id"),null);
            try{item.put("bucket",bossPending?ReportCenter.DECISION:ReportCenter.RESULT);
                item.put("boss_report",true);
                item.put("auto_archive",ReportCenter.autoArchiveReport(name,body,
                    item.optString("status")));
                item.put("partition",ChatMode.PARTITION_NORMAL);}catch(Exception ignored){}
            byKey.put(key,item);
            rememberStructured(ApprovalStatus.fromMap(jsonToMap(r),""));
        }
    }
    void applyStructuredToItem(JSONObject item){
        ApprovalStatus a=structuredApprovals.get(item.optString("key"));
        if(a==null)return;
        try{
            item.put("struct_status",a.status);
            item.put("struct_current_level",a.currentLevel);
            item.put("struct_approver",a.approver);
            item.put("struct_next_level",a.nextLevel);
            item.put("struct_time",a.time);
            item.put("struct_reason",a.reason);
            item.put("struct_assistant_submitted",
                a.assistantSubmitted==null?"":String.valueOf(a.assistantSubmitted));
            item.put("struct_boss_pending",
                a.bossPending==null?"":String.valueOf(a.bossPending));
            item.put("struct_awaiting_reason",String.valueOf(a.awaitingReason));
            item.put("struct_pending_decision",a.pendingDecision);
            item.put("struct_deadline",a.deadline);
            item.put("struct_submitter",a.submitter);
            item.put("struct_escalated",
                a.escalated==null?"":String.valueOf(a.escalated));
            item.put("struct_escalated_from",a.escalatedFrom);
            item.put("struct_escalated_reason",a.escalatedReason);
            item.put("struct_pending_since",a.pendingSince);
            JSONObject raw=structuredRaw.get(item.optString("key"));
            if(raw!=null){
                item.put("struct_receipt_status",raw.optString("receipt_status"));
                item.put("struct_receipt_overdue",raw.optBoolean("receipt_overdue"));
                item.put("struct_receipt_deadline",raw.optString("receipt_deadline"));
                item.put("struct_receipt_by",raw.optString("receipt_by_name"));
                item.put("struct_receipt_by_id",raw.optInt("receipt_by_id",
                    raw.optInt("receipt_member_id",0)));
                item.put("struct_mode",raw.optString("mode"));
                item.put("struct_task_name",raw.optString("task_name"));
            }
        }catch(Exception ignored){}
    }
    /**
     * 可选结构化接口拉取：不阻塞汇报快照，接口未就绪静默回退文字匹配；
     * 成功后套到快照并同步汇报计数/项目框/项目任务显示。
     */
    void fetchStructuredApprovals(){
        if(token.isEmpty()||fetchingStructured)return;
        long now=System.currentTimeMillis();
        if(now<structuredFailUntil||now-structuredLastFetchAt<PerfLogic.STRUCTURED_MIN_MS)return;
        fetchingStructured=true;structuredLastFetchAt=now;
        final String[] actions={structuredAction,
            "approval_status".equals(structuredAction)?"report_approvals":"approval_status"};
        fetchStructuredAction(actions,0);
    }
    void fetchStructuredAction(final String[] actions,final int idx){
        if(idx>=actions.length){
            fetchingStructured=false;
            structuredFailUntil=System.currentTimeMillis()+60000;
            return;
        }
        Net.api(server(),token,"GET",actions[idx],null,(d,e,ch)->{
            if(d!=null&&d.optBoolean("ok")){
                structuredAction=actions[idx];
                scanStructuredApprovals(d);
                fetchingStructured=false;structuredFailUntil=0;
                java.util.Map<String,JSONObject> snap=new java.util.LinkedHashMap<>();
                for(JSONObject item:reportSnapshotItems)snap.put(item.optString("key"),item);
                synthesizeStructuredItems(snap);
                reportSnapshotItems=new java.util.ArrayList<>(snap.values());
                for(JSONObject item:reportSnapshotItems)applyStructuredToItem(item);
                reportSnapshotVersion++;
                recomputeStableReportCounts();
                renderReports();refreshNavSel();
                renderProjectTasks();
            }else fetchStructuredAction(actions,idx+1);
        });
    }
    /**
     * 我的待处理队列：action=my_approval_queue（老板视角只助理提交）。
     * 成功显示队列计数并同步结构化状态；失败静默回退结构化 approvals 计数，
     * 不阻塞汇报快照、不乱堆下层到老板。
     */
    void fetchMyApprovalQueue(){
        if(token.isEmpty()||fetchingMyQueue)return;
        long now=System.currentTimeMillis();
        if(now<myQueueFailUntil||now-myQueueLastFetchAt<PerfLogic.STRUCTURED_MIN_MS)return;
        fetchingMyQueue=true;myQueueLastFetchAt=now;
        Net.api(server(),token,"GET","my_approval_queue",null,(d,e,ch)->{
            fetchingMyQueue=false;
            java.util.List<ApprovalStatus> queue=parseApprovalQueue(d);
            if(queue==null){
                myQueueBossCount=-1;
                myQueueFailUntil=System.currentTimeMillis()+60000;
            }else{
                myQueueBossCount=ApprovalStatus.countBossQueue(queue);
                myQueueFailUntil=0;
                for(ApprovalStatus a:queue)rememberStructured(a);
                for(JSONObject item:reportSnapshotItems)applyStructuredToItem(item);
            }
            reportSnapshotVersion++;
            if(!"report".equals(section))recomputeStableReportCounts();
            renderReports();refreshNavSel();
        });
    }
    /** 解析队列响应（数组/字典多形态）；无法识别返回 null 走回退。 */
    java.util.List<ApprovalStatus> parseApprovalQueue(JSONObject d){
        if(d==null)return null;
        if(d.has("ok")&&!d.optBoolean("ok"))return null;
        String[] keys={"queue","my_queue","my_approval_queue","pending",
            "approvals","approval_statuses","items","data","list"};
        for(String k:keys){
            JSONArray arr=d.optJSONArray(k);
            if(arr!=null){
                java.util.List<ApprovalStatus> out=new java.util.ArrayList<>();
                for(int i=0;i<arr.length();i++){
                    JSONObject o=arr.optJSONObject(i);if(o==null)continue;
                    rememberStructuredRaw(o);
                    ApprovalStatus a=ApprovalStatus.fromMap(jsonToMap(o),"");
                    if(a!=null)out.add(a);
                    scanStructuredApprovals(o);
                }
                return out;
            }
            JSONObject dict=d.optJSONObject(k);
            if(dict!=null){
                java.util.List<ApprovalStatus> out=new java.util.ArrayList<>();
                java.util.Iterator<String> it=dict.keys();
                while(it.hasNext()){String key=it.next();
                    JSONObject o=dict.optJSONObject(key);
                    if(o!=null){ApprovalStatus a=
                        ApprovalStatus.fromMap(jsonToMap(o),key);
                        if(a!=null)out.add(a);}}
                if(!out.isEmpty())return out;
            }
        }
        // 顶层直接是计数形态：boss_pending_count 只认助理提交口径字段
        if(d.has("boss_pending_count")||d.has("my_queue_boss_count")){
            int n=d.optInt("boss_pending_count",d.optInt("my_queue_boss_count",0));
            java.util.List<ApprovalStatus> out=new java.util.ArrayList<>();
            for(int i=0;i<n;i++)out.add(new ApprovalStatus("queue:"+i,"pending",
                "老板","助理","","","",Boolean.TRUE,Boolean.TRUE,
                false,"","","助理"));
            return out;
        }
        // 形状无法识别（含只有 ok）走结构化 approvals 回退，不误报队列 0。
        return null;
    }
    String reportEffBucket(JSONObject item){
        // 待拍板只助理提交老板且每卡有批准/驳回；待补理由/下层/归档/测试不进。
        return ReportCenter.effectiveBucketFor(item.optString("bucket"),
            reportDecisionOf(item),item.optBoolean("auto_archive"),
            reportBossEligibleRaw(item),!reportAwaitingDecisionOf(item).isEmpty(),
            reportIsArchived(item),reportIsTestItem(item));
    }
    JSONObject reportItem(String key,String source,long sourceId,int memberId,String name,
                          String time,String title,String body,String status,int sessionId,JSONObject file){
        JSONObject item=new JSONObject();
        try{
            item.put("key",key);item.put("source",source);item.put("source_id",sourceId);
            item.put("member_id",memberId);item.put("name",name==null||name.isEmpty()?"成员":name);
            item.put("category",reportCategoryOf(memberId,name));
            item.put("time",time==null?"":time);
            item.put("title",ReportCenter.titleOf(title==null||title.isEmpty()?body:title,"任务汇报"));
            item.put("body",body==null?"":body);
            item.put("status",ReportCenter.inferStatus((title==null?"":title)+"\n"+(body==null?"":body),status));
            item.put("session_id",sessionId);
            boolean bossReport=ReportCenter.isBossReportText((title==null?"":title)+"\n"+(body==null?"":body));
            item.put("boss_report",bossReport);
            String rawBucket=ReportCenter.bucketOf((title==null?"":title)+"\n"+(body==null?"":body),
                item.optString("status"),bossReport);
            boolean autoArchive=ReportCenter.autoArchiveReport(name,
                (title==null?"":title)+"\n"+(body==null?"":body),item.optString("status"));
            item.put("auto_archive",autoArchive);
            item.put("bucket",autoArchive?ReportCenter.RESULT
                :ReportCenter.gatedBucket(rawBucket,name,body));
            if(file!=null)item.put("file",file);
        }catch(Exception ignored){}
        return item;
    }
    /**
     * 只从一轮完整数据（全量消息+汇报频道消息合并、全部任务、拆分进展）组装快照条目。
     * 不再回退到聊天增量 messages / 当前会话 tasks：那两个集合范围随会话/频道变化，
     * 是旧版未读数在刷新中间态闪现几秒又消失的根源之一。
     */
    java.util.List<JSONObject> collectReportsFrom(JSONArray msgSource,JSONArray taskSource,
                                                  JSONArray splitSource){
        java.util.Map<String,JSONObject> byKey=new java.util.LinkedHashMap<>();
        if(msgSource==null)msgSource=new JSONArray();
        if(taskSource==null)taskSource=new JSONArray();
        if(splitSource==null)splitSource=new JSONArray();
        // 按会话顺序判定讨论分区，汇报跳原消息时能落到正确分区不串话
        java.util.Map<Long,String> msgPartitions=new java.util.HashMap<>();
        java.util.Map<Integer,Boolean> discussBySession=new java.util.HashMap<>();
        for(int i=0;i<msgSource.length();i++){
            JSONObject m=msgSource.optJSONObject(i);if(m==null)continue;
            int sid=m.optInt("session_id");
            boolean before=discussBySession.getOrDefault(sid,false);
            String explicit=explicitPartitionOf(m);
            msgPartitions.put(m.optLong("id"),
                ChatMode.classifyPartition(clean(m,"body"),explicit,before));
            discussBySession.put(sid,
                ChatMode.discussionActiveAfter(clean(m,"body"),explicit,before));
        }
        // 群里批准状态同步：先扫全部消息里的已批准/已驳回，稍后套到对应汇报，
        // 群里批准了手机立即已处理完/进下一层，不再停在处理中。
        java.util.List<JSONObject> groupApprovals=new java.util.ArrayList<>();
        for(int i=0;i<msgSource.length();i++){
            JSONObject m=msgSource.optJSONObject(i);if(m==null)continue;
            String mName=clean(m,"name"),mBody=clean(m,"body");
            // 除老板外上级批准/驳回必须带理由才有效；无理由存待补理由不丢消息。
            String dec=ReportCenter.validApprovalDecision(mName,mBody);
            String awaiting=ReportCenter.awaitingReasonDecision(mName,mBody);
            if(dec.isEmpty()&&awaiting.isEmpty())continue;
            // 只把明确批准记录同步到目标，普通汇报提到完成不误同步。
            if(!ReportCenter.isApprovalRecord(mName,mBody)
                    &&ReportCenter.referencedReportKey(mBody).isEmpty()
                    &&!mBody.contains("【本层批准")&&!mBody.contains("【汇报驳回"))
                continue;
            JSONObject a=new JSONObject();
            try{a.put("id",m.optLong("id"));a.put("decision",dec);
                a.put("awaiting_decision",awaiting);
                a.put("reason",ReportCenter.approvalReasonOf(mBody));
                a.put("name",mName);a.put("body",mBody);
                a.put("time",clean(m,"created_at"));}catch(Exception ignored){}
            groupApprovals.add(a);
        }
        for(int i=0;i<msgSource.length();i++){
            JSONObject m=msgSource.optJSONObject(i);if(m==null)continue;
            int memberId=m.optInt("member_id");
            String name=clean(m,"name");
            if(memberId==1||(assemblyOwner!=null?assemblyOwner:ownerName).equals(name))continue;
            String body=clean(m,"body");
            // 纯批准/驳回记录（软件生成带 key/本层标记）只同步目标状态，
            // 不单独生成待批准卡；凤雏【类型：汇报结果】已批准下级这类
            // 汇报型批准记录保留卡片，标✓已批准（本层）/⏳待补理由。
            if((!ReportCenter.validApprovalDecision(name,body).isEmpty()
                    ||!ReportCenter.awaitingReasonDecision(name,body).isEmpty())
                    &&(!ReportCenter.referencedReportKey(body).isEmpty()
                        ||body.contains("【本层批准")||body.contains("【汇报驳回")))continue;
            JSONObject file=m.optJSONObject("file");
            boolean bossReport=ReportCenter.isBossReportText(body)||ReportCenter.isDecisionText(body)
                ||ReportCenter.bossDecisionEligible(name,body)
                ||m.optBoolean("boss_report")||m.optBoolean("report_boss")
                ||"boss".equals(clean(m,"marker"))||"boss".equals(clean(m,"tag"));
            JSONArray mentionedIds=m.optJSONArray("mentioned_member_ids");
            if(mentionedIds==null)mentionedIds=m.optJSONArray("mention_ids");
            if(mentionedIds==null)mentionedIds=m.optJSONArray("mentions");
            if(mentionedIds!=null)for(int j=0;j<mentionedIds.length();j++){
                Object v=mentionedIds.opt(j);
                if(v instanceof Number&&((Number)v).intValue()==1)bossReport=true;
                if(v instanceof JSONObject&&((JSONObject)v).optInt("member_id")==1)bossReport=true;
            }
            if(!bossReport&&!ReportCenter.isReportText(body)&&file==null)continue;
            // 汇报只认 channel/kind=report 或明确汇报标记，讨论/普通过程不进汇报
            boolean markerField=m.optBoolean("is_report")||m.optBoolean("report")
                ||"report".equals(clean(m,"marker"))||"report".equals(clean(m,"tag"))
                ||clean(m,"marker").contains("汇报")||clean(m,"tag").contains("汇报");
            if(!bossReport&&!ReportCenter.isReportChannel(clean(m,"channel"),clean(m,"kind"),body,markerField))
                continue;
            if(file!=null&&body.isEmpty())body="发送文件："+clean(file,"name");
            String key="message:"+m.optLong("id");
            JSONObject msgItem=reportItem(key,"群消息",m.optLong("id"),memberId,name,
                clean(m,"created_at"),"",body,"",m.optInt("session_id"),file);
            try{msgItem.put("partition",msgPartitions.getOrDefault(m.optLong("id"),
                ChatMode.PARTITION_NORMAL));msgItem.put("boss_report",bossReport);
                boolean autoArchive=ReportCenter.autoArchiveReport(name,body,msgItem.optString("status"));
                msgItem.put("auto_archive",autoArchive);
                msgItem.put("bucket",autoArchive?ReportCenter.RESULT
                    :ReportCenter.gatedBucket(ReportCenter.bucketOf(body,msgItem.optString("status"),bossReport),name,body));}catch(Exception ignored){}
            byKey.put(key,msgItem);
        }
        for(int i=0;i<taskSource.length();i++){
            JSONObject t=taskSource.optJSONObject(i);if(t==null)continue;
            String result=clean(t,"result");
            String status=clean(t,"status");
            if(result.isEmpty()&&!("done".equals(status)||"completed".equals(status)
                    ||"blocked".equals(status)||"failed".equals(status)||"doing".equals(status)))continue;
            int memberId=t.optInt("assignee_id");
            String name=clean(t,"assignee_name");
            String body=(result.isEmpty()?"任务状态："+taskStatusLabel(status):result)
                +(clean(t,"blocked_reason").isEmpty()?"":"\n卡点："+clean(t,"blocked_reason"))
                +(clean(t,"detail").isEmpty()?"":"\n任务说明："+clean(t,"detail"));
            String key="task:"+t.optLong("id");
            byKey.put(key,reportItem(key,"任务",t.optLong("id"),memberId,name,
                clean(t,"updated_at").isEmpty()?clean(t,"created_at"):clean(t,"updated_at"),
                clean(t,"title"),body,status,t.optInt("session_id"),null));
        }
        for(int i=0;i<splitSource.length();i++){
            JSONObject sp=splitSource.optJSONObject(i);if(sp==null)continue;
            JSONArray events=sp.optJSONArray("events");
            if(events!=null){
                for(int j=0;j<events.length();j++){
                    JSONObject e=events.optJSONObject(j);if(e==null)continue;
                    int memberId=e.optInt("actor_id");
                    if(memberId==1)continue;
                    String name=clean(e,"actor_name");
                    String body=clean(e,"body");
                    if(body.isEmpty())continue;
                    String key="split-event:"+e.optLong("id");
                    byKey.put(key,reportItem(key,"拆分进展",e.optLong("id"),memberId,name,
                        clean(e,"created_at"),"拆分 #"+sp.optInt("id")+" 进展",body,
                        clean(sp,"display_status"),0,null));
                }
            }
            JSONArray assignments=sp.optJSONArray("assignments");
            if(assignments!=null){
                for(int j=0;j<assignments.length();j++){
                    JSONObject t=assignments.optJSONObject(j);if(t==null)continue;
                    String result=clean(t,"result");
                    if(result.isEmpty())continue;
                    String key="task:"+t.optLong("id");
                    if(byKey.containsKey(key))continue;
                    byKey.put(key,reportItem(key,"任务",t.optLong("id"),t.optInt("assignee_id"),
                        clean(t,"assignee_name"),clean(t,"updated_at"),clean(t,"title"),result,
                        clean(t,"status"),t.optInt("session_id"),null));
                }
            }
        }
        // 把群批准套到对应汇报：只套批准消息之前的汇报；带理由的有效决定
        // 优先，最新无理由拟决定存待补理由（补齐理由的新消息会覆盖生效）。
        for(JSONObject item:byKey.values()){
            JSONObject latestValid=null,latestAwaiting=null;
            for(JSONObject a:groupApprovals){
                if("群消息".equals(item.optString("source"))
                        &&a.optLong("id")<=item.optLong("source_id"))continue;
                if(!ReportCenter.approvalAppliesTo(a.optString("body"),item.optString("key"),
                        item.optString("name"),item.optString("title")))continue;
                if(!a.optString("decision").isEmpty()){
                    if(latestValid==null||a.optLong("id")>latestValid.optLong("id"))
                        latestValid=a;
                }else if(latestAwaiting==null
                        ||a.optLong("id")>latestAwaiting.optLong("id"))
                    latestAwaiting=a;
            }
            try{
                if(latestValid!=null
                        &&(latestAwaiting==null
                            ||latestValid.optLong("id")>latestAwaiting.optLong("id"))){
                    item.put("group_decision",latestValid.optString("decision"));
                    item.put("group_decision_by",latestValid.optString("name"));
                    item.put("group_decision_time",latestValid.optString("time"));
                    item.put("group_decision_reason",latestValid.optString("reason"));
                }else if(latestAwaiting!=null){
                    item.put("group_awaiting_decision",
                        latestAwaiting.optString("awaiting_decision"));
                    item.put("group_awaiting_by",latestAwaiting.optString("name"));
                    item.put("group_awaiting_time",latestAwaiting.optString("time"));
                }
            }catch(Exception ignored){}
        }
        // 结构化上报：服务器定上级，上级必须批准/驳回；合成结构化待确认状态，
        // 当前层=待处理上级，10分钟未批本地显示升级助理；成员直报老板不堆老板。
        for(JSONObject item:byKey.values()){
            ReportCenter.StructuredReport sr=
                ReportCenter.parseStructuredReport(item.optString("body"));
            if(sr==null)continue;
            String author=item.optString("name");
            boolean assistant=ReportCenter.isAssistantAuthor(author,item.optInt("member_id"));
            boolean bossPending=sr.bossPendingFor(author);
            String level=sr.level.isEmpty()?sr.superior:sr.level;
            ApprovalStatus synth=new ApprovalStatus(item.optString("key"),"pending",
                level,sr.superior,DecisionChain.nextForLevel(level),
                item.optString("time"),"",assistant,bossPending,
                false,"",sr.deadline,author,null,"","",item.optString("time"));
            ApprovalStatus existing=structuredApprovals.get(item.optString("key"));
            if(existing==null||!ApprovalStatus.laterThan(existing.time,synth.time))
                rememberStructured(synth);
            if(!sr.key.isEmpty()&&!sr.key.equals(item.optString("key"))){
                ApprovalStatus target=new ApprovalStatus(sr.key,"pending",
                    level,sr.superior,DecisionChain.nextForLevel(level),
                    item.optString("time"),"",assistant,bossPending,
                    false,"",sr.deadline,author,null,"","",item.optString("time"));
                ApprovalStatus oldTarget=structuredApprovals.get(sr.key);
                if(oldTarget==null||!ApprovalStatus.laterThan(oldTarget.time,target.time))
                    rememberStructured(target);
            }
        }
        // 内嵌结构化字段（消息/任务自带 approval 对象）也认，优先于文字匹配。
        for(int i=0;i<msgSource.length();i++){JSONObject m=msgSource.optJSONObject(i);
            if(m!=null&&(m.has("approval_status")||m.has("approval")
                    ||m.has("report_approval")||m.has("decision_status")
                    ||m.has("approved_by")||m.has("confirmed_by")
                    ||m.has("assistant_submitted")||m.has("boss_pending")
                    ||m.has("awaiting_reason")||m.has("pending_decision")
                    ||m.has("escalated")||m.has("current_level")
                    ||m.has("pending_approver")||m.has("superior")))
                scanStructuredApprovals(m,"message:"+m.optLong("id"));}
        for(int i=0;i<taskSource.length();i++){JSONObject m=taskSource.optJSONObject(i);
            if(m!=null){
                if(m.has("approval_status")||m.has("approval")
                        ||m.has("report_approval")||m.has("decision_status")
                        ||m.has("approved_by")||m.has("confirmed_by")
                        ||m.has("assistant_submitted")||m.has("boss_pending")
                        ||m.has("awaiting_reason")||m.has("pending_decision")
                        ||m.has("escalated")||m.has("current_level")
                        ||m.has("pending_approver")||m.has("superior"))
                    scanStructuredApprovals(m,"task:"+m.optLong("id"));
                // 服务器任务已完成且带批准/确认人：直接落结构化已确认完成，
                // 不再停在处理中待确认；只有执行完成无确认人仍待确认。
                String approver=clean(m,"approved_by");
                if(approver.isEmpty())approver=clean(m,"confirmed_by");
                if(approver.isEmpty())approver=clean(m,"approver");
                String st=clean(m,"status");
                if(!approver.isEmpty()&&("done".equals(st)||"completed".equals(st)
                        ||"confirmed".equals(st)||"approved".equals(st)))
                    rememberStructured(new ApprovalStatus("task:"+m.optLong("id"),
                        "approved","",approver,"",
                        clean(m,"updated_at"),"服务器任务已确认完成"));
            }}
        synthesizeStructuredItems(byKey);
        byKey.values().removeIf(this::reportIsTestItem);
        for(JSONObject item:byKey.values())applyStructuredToItem(item);
        java.util.List<JSONObject> out=new java.util.ArrayList<>(byKey.values());
        java.util.Collections.sort(out,(a,b)->ReportCenter.compareReports(
            reportState("pinned",a.optString("key")),a.optString("time"),a.optLong("source_id"),
            reportState("pinned",b.optString("key")),b.optString("time"),b.optLong("source_id")));
        return out;
    }
    /** 稳定快照条目；未加载完时为空，计数保持 0 不跳变。 */
    java.util.List<JSONObject> reportSnapshot(){
        return reportSnapshotReady&&serverMode.equals(reportSnapshotMode)
            ?reportSnapshotItems:java.util.Collections.emptyList();
    }
    /** 从稳定快照按唯一口径重算计数（本地已读/已处理/分类变化时调用）。 */
    ReportCenter.Counts recomputeStableReportCounts(){
        // 角标用全局基集：切项目/汇报人/分类/搜索都不改变角标口径。
        java.util.List<ReportCenter.CountRow> rows=new java.util.ArrayList<>();
        for(JSONObject item:reportGlobalItems(reportSnapshot()))
            rows.add(reportCountRow(item));
        stableReportCounts=ReportCenter.badgeCounts(rows);
        return stableReportCounts;
    }
    /**
     * 历史积压一次性清理（v2.9.33）：首次拿到完整快照时，把旧汇报标已读
     * 并持久落盘（commit），只保留助理提交待老板拍板的未读；
     * 之后新到的汇报照常计未读。快照为空不跑，防异常空回包吞积压。
     */
    void clearReportBacklogOnce(){
        if(!ReportCenter.shouldClearBacklog(
                prefs().getBoolean(ReportCenter.backlogClearedKey(),false),
                reportSnapshotItems.size()))return;
        SharedPreferences.Editor ed=prefs().edit();
        // 先清掉不在快照里的旧显式未读标记，再按快照逐条落已读/保留待拍板。
        for(java.util.Map.Entry<String,?> e:prefs().getAll().entrySet()){
            if(e.getKey().startsWith("report_shared_read_")
                    &&Boolean.FALSE.equals(e.getValue()))
                ed.putBoolean(e.getKey(),true);
        }
        int preserved=0;
        for(JSONObject item:reportGlobalItems(reportSnapshotItems)){
            boolean preserve=ReportCenter.backlogPreserveUnread(reportBossPendingOf(item));
            if(preserve)preserved++;
            ed.putBoolean(ReportCenter.sharedStateKey("read",item.optString("key")),!preserve);
        }
        String now=ReportCenter.formatBeijing(System.currentTimeMillis());
        ed.putString(ReportCenter.watermarkKey(),
            ReportCenter.laterWatermark(reportWatermark(),now));
        ed.putBoolean(ReportCenter.backlogClearedKey(),true);
        ed.commit();
        recomputeStableReportCounts();
        if(preserved>0)toast("历史汇报积压已清，待拍板 "+preserved+" 条保留未读");
        else toast("历史汇报积压已清，角标按新汇报重新计");
    }
    /** 底部角标/状态条只读稳定计数，绝不在刷新中间态临时重算。 */
    int reportUnreadCount(){return stableReportCounts.total;}
    /** 分类管理改完后，把快照条目的成员分类同步为最新选择再重算。 */
    void refreshSnapshotCategories(){
        for(JSONObject item:reportSnapshotItems){
            try{item.put("category",reportCategoryOf(item.optInt("member_id"),
                item.optString("name")));}catch(Exception ignored){}
        }
    }
    String reportScopeLabel(JSONObject item){
        int sid=item==null?0:item.optInt("session_id");
        if(sid<=0||sid==generalChatSessionId())return "🏠 总聊天";
        String label=(isTotalDivisionSession(sid)?chatScopeLabel(sid):"◈ "+chatScopeLabel(sid))
            .replaceAll("\\s*#\\d+","");
        return label.trim().isEmpty()?"◈ 项目":label;
    }
    boolean matchesReportProject(JSONObject item){
        if(reportProjectId<0)return true;
        int sid=item==null?0:item.optInt("session_id");
        if(reportProjectId==generalChatSessionId())return sid<=0||sid==reportProjectId;
        return sid==reportProjectId;
    }
    void showReportProjectPicker(){
        java.util.List<String> labels=new java.util.ArrayList<>();java.util.List<Integer> ids=new java.util.ArrayList<>();
        java.util.List<JSONObject> all=reportSnapshot();
        java.util.List<ReportCenter.CountRow> rows=new java.util.ArrayList<>();
        for(JSONObject it:all)if(!reportIsTestItem(it))rows.add(reportCountRow(it));
        labels.add("全部（总聊天+项目，未读 "+ReportCenter.countUnread(rows,-1).total+"）");ids.add(-1);
        int generalId=generalChatSessionId();
        for(ChatScope.SessionRef r:ChatScope.orderedForList(chatSessionRefs())){
            java.util.List<ReportCenter.CountRow> sub=new java.util.ArrayList<>();
            for(ReportCenter.CountRow row:rows)
                if(ReportCenter.belongsToApprovalProject(row.sessionId,r.id,generalId))sub.add(row);
            int un=ReportCenter.countUnread(sub,-1).total;
            labels.add((r.id==generalId?"🏠 总聊天":r.totalDivision
                ?ChatMode.sessionListTitle(r.title,true,r.id)
                :"◈ 项目「"+r.title+"」")
                +"（未读 "+un+"）");ids.add(r.id);}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("按总聊天/项目筛选汇报")
            .setItems(labels.toArray(new String[0]),(d,w)->{reportApprovalDetail=false;reportProjectId=ids.get(w);sigReports="";renderReports();})
            .setNegativeButton("取消",null).show();
    }
    void confirmClearReportUnread(){
        // 清除未读与角标同口径：全局基集，不受当前筛选影响，一次清完积压。
        java.util.List<JSONObject> base=reportGlobalItems(reportSnapshot());
        java.util.List<String> keys=new java.util.ArrayList<>();
        for(JSONObject item:base)if(reportIsUnread(item))keys.add(item.optString("key"));
        if(keys.isEmpty()){toast("没有未读");return;}
        boolean allScope=true;
        String scope="全部（总聊天+项目，含待拍板）";
        new AlertDialog.Builder(this,dlgTheme()).setTitle("清除未读")
            .setMessage("将"+scope+" "+keys.size()+" 条真实未读标记为已读，并记下清除时间：此前的旧汇报以后刷新、重进、切换分类都不会再变未读，只有新到的才算未读。角标同步归零。")
            .setPositiveButton("全部标已读",(d,w)->{
                SharedPreferences.Editor ed=prefs().edit();
                // 真清除：基集内每条都写已读，不只写当前判定未读的，
                // 避免时间格式/显式标记差异让旧条目刷新后复活。
                java.util.Set<String> baseKeys=new java.util.HashSet<>();
                for(JSONObject item:base){
                    baseKeys.add(item.optString("key"));
                    ed.putBoolean(ReportCenter.sharedStateKey("read",item.optString("key")),true);
                }
                String now=ReportCenter.formatBeijing(System.currentTimeMillis());
                if(allScope){
                    ed.putString(ReportCenter.watermarkKey(),
                        ReportCenter.laterWatermark(reportWatermark(),now));
                    // 此前单条标过未读的显式标记一并清掉，不在快照里的也不复活。
                    for(java.util.Map.Entry<String,?> e:prefs().getAll().entrySet()){
                        if(e.getKey().startsWith("report_shared_read_")
                                &&Boolean.FALSE.equals(e.getValue()))
                            ed.putBoolean(e.getKey(),true);
                    }
                }else if(reportProjectId>=0){
                    String wk=ReportCenter.projectWatermarkKey(reportProjectId);
                    ed.putString(wk,ReportCenter.laterWatermark(
                        prefs().getString(wk,""),now));
                    for(String k:baseKeys)
                        ed.putBoolean(ReportCenter.sharedStateKey("read",k),true);
                }
                ed.commit();
                recomputeStableReportCounts();
                sigReports="";renderReports();refreshNavSel();
                toast("已清除未读 "+keys.size()+" 条");
            }).setNegativeButton("取消",null).show();
    }
    /**
     * 一轮汇报刷新：全量消息、汇报频道消息、全部任务三路先各自存本地，
     * 全部成功后才合并组装并原子替换快照、重算计数、刷新汇报页与角标。
     * 中间任何一路先到都不改现有快照/计数；任一路失败保持上次稳定值等下一轮；
     * 旧轮次回调直接丢弃且不卡住新轮次的在途标记。
     */
    void fetchReports(){fetchReports(false);}
    void fetchReports(boolean force){
        if(token.isEmpty()||fetchingReports)return;
        long nowMs=System.currentTimeMillis();
        if(!PerfLogic.shouldFetchReports(nowMs,lastReportsFetchAt,force))return;
        lastReportsFetchAt=nowMs;
        fetchingReports=true;
        final int seq=++seqReports;
        final String modeAtStart=serverMode;
        final JSONArray[] parts=new JSONArray[3];
        final JSONObject[] roots=new JSONObject[3];
        final int[] pending={3}, succeeded={0};
        Runnable settle=()->{
            if(seq!=seqReports||!modeAtStart.equals(serverMode))return;
            if(--pending[0]>0)return;
            if(!ReportCenter.shouldCommitSnapshot(seq,seqReports,modeAtStart,serverMode,
                    succeeded[0],3)){
                fetchingReports=false;
                // 本轮不完整：保持上次稳定快照与计数，不闪现中间态
                renderReports();refreshNavSel();
                return;
            }
            // v2.9.23：全量合并+组装（扫全部消息判汇报/批准，O(n²) 匹配）移后台线程，
            // 主线程只原子替换快照+增量渲染，汇报页滑动不再被每轮组装打断。
            final JSONArray splitsSnap=splits;
            final java.util.Map<Integer,String> catSnap=new java.util.HashMap<>();
            for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
                if(m!=null)catSnap.put(m.optInt("id"),reportCategoryOf(m));}
            final String ownerSnap=ownerName;
            reportExec.execute(()->{
                assemblyCategories=catSnap;assemblyOwner=ownerSnap;
                java.util.List<JSONObject> assembled;
                try{
                    for(JSONObject root:roots)scanStructuredApprovals(root);
                    java.util.Map<Long,JSONObject> byId=new java.util.LinkedHashMap<>();
                    java.util.List<Long> fullIds=new java.util.ArrayList<>(), chanIds=new java.util.ArrayList<>();
                    for(int i=0;i<parts[0].length();i++){JSONObject x=parts[0].optJSONObject(i);
                        if(x!=null){byId.put(x.optLong("id"),x);fullIds.add(x.optLong("id"));}}
                    for(int i=0;i<parts[1].length();i++){JSONObject x=parts[1].optJSONObject(i);
                        if(x!=null){if(!byId.containsKey(x.optLong("id")))byId.put(x.optLong("id"),x);
                            chanIds.add(x.optLong("id"));}}
                    JSONArray merged=new JSONArray();
                    for(Long id:ReportCenter.mergedMessageIds(fullIds,chanIds)){
                        JSONObject x=byId.get(id);if(x!=null)merged.put(x);}
                    assembled=collectReportsFrom(merged,parts[2],splitsSnap);
                }finally{assemblyCategories=null;assemblyOwner=null;}
                final java.util.List<JSONObject> done=assembled;
                handler.post(()->{
                    fetchingReports=false;
                    if(seq!=seqReports||!modeAtStart.equals(serverMode))return;
                    reportSnapshotItems=done;
                    reportSnapshotReady=true;reportSnapshotMode=modeAtStart;
                    reportSnapshotVersion++;
                    clearReportBacklogOnce();
                    if(!"report".equals(section))recomputeStableReportCounts();
                    renderReports();refreshNavSel();updateBossStatus();
                });
            });
        };
        Net.api(server(),token,"GET","messages&lite=1",null,(d,e,ch)->{
            if(seq==seqReports&&modeAtStart.equals(serverMode)
                    &&d!=null&&d.optBoolean("ok")&&d.optJSONArray("messages")!=null){
                parts[0]=d.optJSONArray("messages");roots[0]=d;succeeded[0]++;}
            settle.run();
        });
        // v2.9.32 提速：不再重复拉 channel=report（与全量 messages 大面积重叠），
        // 一份 lite 全量消息 + tasks 并行即可，少一份约600KB响应。
        parts[1]=new JSONArray();roots[1]=new JSONObject();succeeded[0]++;settle.run();
        Net.api(server(),token,"GET","tasks",null,(d,e,ch)->{
            if(seq==seqReports&&modeAtStart.equals(serverMode)
                    &&d!=null&&d.optBoolean("ok")&&d.optJSONArray("tasks")!=null){
                parts[2]=d.optJSONArray("tasks");roots[2]=d;succeeded[0]++;}
            settle.run();
        });
        fetchSplits();
        fetchStructuredApprovals();
        fetchMyApprovalQueue();
    }
    /** 一条汇报的批准状态（与项目框计数、记录标记同一口径）。 */
    String reportApprovalStateOf(JSONObject item){
        String state=ApprovalStatus.effectiveState(reportEffBucket(item),structuredOf(item),
            item.optString("group_decision"),item.optString("group_decision_time"),
            prefs().getString("report_decision_"+item.optString("key"),""),
            prefs().getString("report_decision_time_"+item.optString("key"),""),
            reportIsHandled(item),item.optBoolean("auto_archive"));
        // 本条/群里无理由拟批准：待补理由，不算已批准、不计老板红字。
        if(ReportCenter.APPROVAL_PENDING.equals(state)
                &&!reportAwaitingDecisionOf(item).isEmpty())
            return ReportCenter.APPROVAL_AWAITING_REASON;
        // 批准记录本身带理由已决定，effectiveState 已按决定返回已批准/已驳回。
        return state;
    }
    java.util.List<ReportCenter.ApprovalRow> reportApprovalRows(java.util.List<JSONObject> all){
        java.util.List<ReportCenter.ApprovalRow> rows=new java.util.ArrayList<>();
        for(JSONObject item:all){
            if(reportIsTestItem(item))continue;
            String state=reportApprovalStateOf(item);
            // 红字只算助理提交老板未决；下层待确认/待补理由单独计，不堆老板。
            String dec=ReportCenter.APPROVAL_APPROVED.equals(state)
                    ||ReportCenter.APPROVAL_REJECTED.equals(state)?state:reportDecisionOf(item);
            boolean handled=reportIsHandled(item)
                ||ReportCenter.APPROVAL_ARCHIVED.equals(state);
            boolean bossPending=reportBossPendingOf(item);
            boolean lowerPending=ReportCenter.APPROVAL_PENDING.equals(state)
                &&!bossPending;
            boolean awaiting=ReportCenter.APPROVAL_AWAITING_REASON.equals(state);
            rows.add(new ReportCenter.ApprovalRow(
                item.optInt("session_id"),reportEffBucket(item),dec,
                handled,item.optBoolean("auto_archive"),item.optString("category"),
                bossPending,lowerPending,awaiting));
        }
        return rows;
    }
    /**
     * 项目横框列表：总聊天置顶 + 新建项目（新在前）。
     * 会话列表还没到/项目已删但仍有批准记录时，用记录里的 session_id 补框，
     * 历史记录不因会话不在列表里就找不到。
     */
    java.util.List<ChatScope.SessionRef> reportApprovalProjects(java.util.List<JSONObject> all){
        java.util.List<ChatScope.SessionRef> refs=
            ChatScope.orderedForList(chatSessionRefs());
        int generalId=generalChatSessionId();
        java.util.Set<Integer> known=new java.util.HashSet<>();
        for(ChatScope.SessionRef r:refs)known.add(r.id);
        java.util.Set<Integer> orphan=new java.util.TreeSet<>(java.util.Collections.reverseOrder());
        for(JSONObject item:all){
            int sid=item.optInt("session_id");
            if(sid>0&&sid!=generalId&&!known.contains(sid)
                    &&!reportApprovalStateOf(item).isEmpty())orphan.add(sid);
        }
        for(int sid:orphan)refs.add(new ChatScope.SessionRef(sid,"历史项目记录","",false));
        if(refs.isEmpty())refs.add(new ChatScope.SessionRef(0,"总聊天","general",true));
        return refs;
    }
    String reportApprovalProjectLabel(ChatScope.SessionRef r,int generalId){
        if(r.totalDivision)return ChatMode.sessionListTitle(r.title,true,r.id);
        return r.id==generalId?"🏠 总聊天"
            :"◈ 项目「"+(r.title.isEmpty()?"历史项目记录":r.title)+"」";
    }
    /** 项目横框（压缩）：红字只待老板批准（助理提交），下层待确认小字。 */
    View reportApprovalProjectBox(ChatScope.SessionRef r,int generalId,
                                  ReportCenter.ProjectApprovalCounts c){
        boolean sel=reportApprovalDetail&&reportApprovalProjectId==r.id;
        LinearLayout box=hbox();
        box.setPadding(dp(10),dp(6),dp(10),dp(6));
        box.setBackground(bg(sel?(UiTokens.unreadContainer(dark)):CARD,14,sel?VIOLET:LINE));
        box.setElevation(dp(2));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);
        box.setLayoutParams(lp);
        LinearLayout left=new LinearLayout(this);left.setOrientation(LinearLayout.VERTICAL);
        TextView name=tv(reportApprovalProjectLabel(r,generalId),13.5f,TEXT,true);
        name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(name);
        String lowerLabel=ReportCenter.projectLowerPendingLabel(c);
        TextView sub=tv("批准记录 "+c.total+" · 已批准 "+c.approved
            +(c.rejected>0?" · 已驳回 "+c.rejected:"")
            +(lowerLabel.isEmpty()?"":" · "+lowerLabel)
            +(c.archived>0?" · 未批准已归档 "+c.archived:""),10.5f,SUB,false);
        sub.setSingleLine(true);sub.setEllipsize(TextUtils.TruncateAt.END);
        left.addView(sub);
        box.addView(left,new LinearLayout.LayoutParams(0,-2,1));
        TextView pending=tv(ReportCenter.projectBossPendingLabel(c),
            13,c.bossPending>0?UiTokens.DANGER:UiTokens.SUCCESS,true);
        pending.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        box.addView(pending,new LinearLayout.LayoutParams(-2,-2));
        TextView chevron=tv(sel?"⌃":"›",16,SUB,true);
        chevron.setGravity(Gravity.CENTER);chevron.setPadding(dp(6),0,0,0);
        box.addView(chevron,new LinearLayout.LayoutParams(-2,-2));
        box.setContentDescription(reportApprovalProjectLabel(r,generalId)
            +"，"+ReportCenter.projectBossPendingLabel(c)
            +"，下层待确认 "+c.lowerPending+" 个，待补理由 "+c.awaitingReason
            +" 个，已批准 "+c.approved+" 个，点进看批准记录");
        final int pid=r.id;
        box.setOnClickListener(v->{
            if(reportApprovalDetail&&reportApprovalProjectId==pid){
                reportApprovalDetail=false;reportProjectId=-1;
            }else{
                reportApprovalDetail=true;reportApprovalProjectId=pid;reportProjectId=pid;
            }
            sigReports="";renderReports();
        });
        pressFx(box);
        return box;
    }
    void renderReports(){
        if(reportListBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"report")){dirtyReports=true;return;}
        java.util.List<JSONObject> all=reportSnapshot();
        java.util.List<JSONObject> shown=new java.util.ArrayList<>();
        // 单一数据源：当前项目+汇报人基集同时算未读计数、列表条数、角标；
        // 待拍板是报告老板子集（报告老板未读含待拍板），不重复计入总数。
        java.util.List<JSONObject> base=reportBaseItems(all);
        java.util.List<ReportCenter.CountRow> baseRows=new java.util.ArrayList<>();
        for(JSONObject item:base)baseRows.add(reportCountRow(item));
        ReportCenter.Counts counts=ReportCenter.countUnread(baseRows,-1);
        // 角标稳定计数只认全局基集，页内筛选小计用 counts，两者不再互相污染。
        java.util.List<ReportCenter.CountRow> globalRows=new java.util.ArrayList<>();
        for(JSONObject item:reportGlobalItems(all))globalRows.add(reportCountRow(item));
        stableReportCounts=ReportCenter.badgeCounts(globalRows);
        ReportCenter.ListCounts listCounts=ReportCenter.countLists(baseRows);
        int shownUnread=0;
        for(JSONObject item:base){
            if(!ReportCenter.matchesFilter(reportFilter,item.optString("category"),
                    reportIsRead(item),reportIsArchived(item),reportEffBucket(item),
                    reportIsDecided(item),reportIsTestItem(item),reportIsBackfill(item)))continue;
            // 待拍板列表只收有批准/驳回按钮的卡，无按钮卡不进待拍板。
            if(ReportCenter.DECISION.equals(reportFilter)&&!reportBossPendingOf(item))continue;
            if(!ReportCenter.matchesQuery(reportQuery,item.optString("title"),item.optString("body"),
                    item.optString("name"),item.optString("status"),
                    ReportCenter.categoryLabel(item.optString("category")),item.optString("source")))continue;
            shown.add(item);
            if(reportIsUnread(item))shownUnread++;
        }
        // 按项目批准记录：项目框计数与点进后的记录同一口径，不受上方分类/汇报人/搜索影响，
        // 已批准与未批准历史记录都在项目下方保留。
        int approvalGeneralId=generalChatSessionId();
        java.util.List<ChatScope.SessionRef> approvalProjects=reportApprovalProjects(all);
        java.util.List<ReportCenter.ApprovalRow> approvalRows=reportApprovalRows(all);
        java.util.Map<Integer,ReportCenter.ProjectApprovalCounts> approvalCounts=new java.util.HashMap<>();
        for(ChatScope.SessionRef r:approvalProjects)
            approvalCounts.put(r.id,ReportCenter.countProjectApprovals(approvalRows,r.id,approvalGeneralId));
        // 我的待处理队列与待拍板列表同一数据源（本地快照基集），
        // 服务器队列只同步结构化状态，不另报一个对不上的数字。
        int myQueueCount=listCounts.decision;
        String myQueueLabel="我的待处理队列 "+myQueueCount+"（老板视角·只助理提交）";
        java.util.List<JSONObject> approvalRecords=new java.util.ArrayList<>();
        if(reportApprovalDetail){
            for(JSONObject item:all){
                if(ReportCenter.HIDDEN.equals(item.optString("category")))continue;
                if(reportIsTestItem(item))continue;
                if(!ReportCenter.belongsToApprovalProject(item.optInt("session_id"),
                        reportApprovalProjectId,approvalGeneralId))continue;
                if(reportApprovalStateOf(item).isEmpty())continue;
                approvalRecords.add(item);
            }
            // 待老板批准最前，其次待补理由/下层待确认，已批准记录在下方。
            java.util.Collections.sort(approvalRecords,(a,b)->Integer.compare(
                ReportCenter.approvalSortRank(reportApprovalStateOf(a),reportBossPendingOf(a)),
                ReportCenter.approvalSortRank(reportApprovalStateOf(b),reportBossPendingOf(b))));
        }
        if(reportSummary!=null){
            String filterLabel="报告老板";
            for(String[] f:ReportCenter.FILTERS)if(f[0].equals(reportFilter))filterLabel=f[1];
            int projUnread=counts.total;
            String projLabel=reportProjectId<0?"全部（总聊天+项目）":chatScopeLabel(reportProjectId);
            String summaryText;
            if(!reportSnapshotReady||!serverMode.equals(reportSnapshotMode))
                summaryText="正在读取汇报… · 未读 "+counts.total;
            else if(reportApprovalDetail){
                ReportCenter.ProjectApprovalCounts ac=approvalCounts.get(reportApprovalProjectId);
                summaryText=projLabel+"批准记录 · 待老板批准 "
                    +(ac==null?0:ac.bossPending)+"（助理提交） · 下层待确认 "
                    +(ac==null?0:ac.lowerPending)+" · 待补理由 "
                    +(ac==null?0:ac.awaitingReason)+" · 已批准 "
                    +(ac==null?0:ac.approved)+" · "+myQueueLabel;
            }else
                summaryText=projLabel+" · 当前筛选 "+shown.size()+" 条 · 未读 "+shownUnread
                    +" · 筛选内未读 "+counts.total+"（报告老板 "+counts.boss
                    +" 含待拍板 "+counts.decision+" · 汇报结果 "+counts.result+"）"
                    +" · 角标全局未读 "+stableReportCounts.total
                    +" · "+myQueueLabel;
            if(!summaryText.equals(reportSummary.getText().toString()))reportSummary.setText(summaryText);
            if(reportProjectBtn!=null){String pt="分类："+projLabel+(reportProjectId>=0?"（未读"+projUnread+"）":"");
                if(!pt.equals(reportProjectBtn.getText().toString()))reportProjectBtn.setText(pt);}
            // 报告老板按钮未读含待拍板子集：待拍板>0 时报告老板不得为 0。
            if(reportBossBtn!=null){String bt="🔔 报告老板"+(counts.boss>0?"（"+counts.boss+"）":"");
                if(!bt.equals(reportBossBtn.getText().toString()))reportBossBtn.setText(bt);}
            // 分类按钮条数=该分类列表条数，未读与汇总/角标同源（同一基集）。
            for(String[] f:ReportCenter.FILTERS){
                Button fb=reportFilterBtns.get(f[0]);if(fb==null)continue;
                int n=listCounts.of(f[0]);
                int un=ReportCenter.BOSS.equals(f[0])?counts.boss
                    :ReportCenter.DECISION.equals(f[0])?counts.decision
                    :ReportCenter.RESULT.equals(f[0])?counts.result:-1;
                String ft=f[1]+"（"+n+(un>0?"·未读"+un:"")+"）";
                if(!ft.equals(fb.getText().toString()))fb.setText(ft);
            }
            if(reportClearUnreadBtn!=null){
                int clearN=stableReportCounts.total; // 与角标同数，清的是全局积压
                String ct2=clearN>0?"清除未读（"+clearN+"）":"清除未读";
                if(!ct2.equals(reportClearUnreadBtn.getText().toString()))reportClearUnreadBtn.setText(ct2);
                reportClearUnreadBtn.setContentDescription("清除全部未读");
                reportClearUnreadBtn.setEnabled(clearN>0);
                reportClearUnreadBtn.setAlpha(clearN>0?1f:0.55f);
            }
        }
        // 长列表限窗：只渲染前 reportWindow 张卡，点底部按钮扩窗；计数仍按全量基集
        java.util.List<JSONObject> listItems=reportApprovalDetail?approvalRecords:shown;
        String windowKey=reportFilter+"|"+reportQuery+"|"+reportProjectId+"|"
            +ReportCenter.serializeReporterSelection(reportSelectedIds)
            +"|"+reportApprovalDetail+":"+reportApprovalProjectId;
        if(!windowKey.equals(reportWindowKey)){reportWindowKey=windowKey;reportWindow=PerfLogic.REPORT_WINDOW;}
        int windowEnd=PerfLogic.windowEnd(listItems.size(),reportWindow);
        java.util.List<JSONObject> windowItems=listItems.subList(0,windowEnd);
        int hs=dark?1:0;hs=PerfLogic.mix(hs,serverMode);hs=PerfLogic.mix(hs,reportSnapshotReady);
        hs=PerfLogic.mix(hs,counts.total);hs=PerfLogic.mix(hs,reportFilter);
        hs=PerfLogic.mix(hs,reportProjectId);hs=PerfLogic.mix(hs,reportQuery);
        hs=PerfLogic.mix(hs,ReportCenter.serializeReporterSelection(reportSelectedIds));
        hs=PerfLogic.mix(hs,reportApprovalDetail);hs=PerfLogic.mix(hs,reportApprovalProjectId);
        hs=PerfLogic.mix(hs,myQueueLabel);hs=PerfLogic.mix(hs,listItems.size());
        hs=PerfLogic.mix(hs,windowEnd);
        hs=PerfLogic.mix(hs,System.currentTimeMillis()/60000L);
        for(ChatScope.SessionRef r:approvalProjects){
            ReportCenter.ProjectApprovalCounts ac=approvalCounts.get(r.id);
            hs=PerfLogic.mix(hs,r.id);hs=PerfLogic.mix(hs,r.title);
            hs=PerfLogic.mix(hs,ac==null?0:ac.bossPending);
            hs=PerfLogic.mix(hs,ac==null?0:ac.lowerPending);
            hs=PerfLogic.mix(hs,ac==null?0:ac.awaitingReason);
            hs=PerfLogic.mix(hs,ac==null?0:ac.approved);
            hs=PerfLogic.mix(hs,ac==null?0:ac.rejected);
            hs=PerfLogic.mix(hs,ac==null?0:ac.archived);
        }
        for(JSONObject item:windowItems){
            String key=item.optString("key");
            hs=PerfLogic.mix(hs,key);
            hs=PerfLogic.mix(hs,memberDisplayName(item.optInt("member_id"),item.optString("name")));
            hs=PerfLogic.mix(hs,reportScopeLabel(item));
            hs=PerfLogic.mix(hs,item.optString("category"));
            hs=PerfLogic.mix(hs,reportIsRead(item));hs=PerfLogic.mix(hs,reportIsHandled(item));
            hs=PerfLogic.mix(hs,reportState("pinned",key));
            hs=PerfLogic.mix(hs,expandedReports.contains(key));
            hs=PerfLogic.mix(hs,reportApprovalStateOf(item));
            hs=PerfLogic.mix(hs,jsonHash(item));
        }
        String sig=String.valueOf(hs);
        if(sig.equals(sigReports))return;
        sigReports=sig;
        java.util.List<View> desired=new java.util.ArrayList<>();
        java.util.Set<String> alive=new java.util.HashSet<>();
        {
            String key="approval-head";alive.add(key);
            String headSig=dark+"|approval-head|"+myQueueLabel;
            View cached=reportViews.get(key);
            if(cached==null||!headSig.equals(reportViewSigs.get(key))){
                LinearLayout headBox=new LinearLayout(this);headBox.setOrientation(LinearLayout.VERTICAL);
                headBox.setPadding(dp(2),dp(2),dp(2),dp(4));
                headBox.addView(tv("按项目批准记录 · "+myQueueLabel,13.5f,TEXT,true));
                headBox.addView(tv("层层上报：颜良/文丑→卧龙→凤雏→助理→老板；红字只助理提交老板，下层待确认/待补理由不堆老板。",10.5f,SUB,false));
                cached=headBox;reportViews.put(key,cached);reportViewSigs.put(key,headSig);
            }
            desired.add(cached);
        }
        for(ChatScope.SessionRef r:approvalProjects){
            String key="approval-project:"+r.id;alive.add(key);
            ReportCenter.ProjectApprovalCounts ac=approvalCounts.get(r.id);
            String boxSig=dark+"|"+r.title+"|"+approvalGeneralId+"|"
                +(ac==null?"0,0,0,0,0,0,0":ac.bossPending+","+ac.lowerPending+","+ac.awaitingReason+","+ac.approved+","+ac.rejected+","+ac.archived+","+ac.total)
                +"|"+(reportApprovalDetail&&reportApprovalProjectId==r.id);
            View cached=reportViews.get(key);
            if(cached==null||!boxSig.equals(reportViewSigs.get(key))){
                cached=reportApprovalProjectBox(r,approvalGeneralId,
                    ac==null?new ReportCenter.ProjectApprovalCounts():ac);
                reportViews.put(key,cached);reportViewSigs.put(key,boxSig);
            }
            desired.add(cached);
        }
        if(reportApprovalDetail){
            String key="approval-detail-head";alive.add(key);
            ReportCenter.ProjectApprovalCounts ac=approvalCounts.get(reportApprovalProjectId);
            String detailLabel=chatScopeLabel(reportApprovalProjectId);
            String detailSig=dark+"|"+detailLabel+"|"
                +(ac==null?"0,0,0,0":ac.bossPending+","+ac.lowerPending+","+ac.awaitingReason+","+ac.approved)+"|"+approvalRecords.size();
            View cached=reportViews.get(key);
            if(cached==null||!detailSig.equals(reportViewSigs.get(key))){
                LinearLayout detailBox=new LinearLayout(this);detailBox.setOrientation(LinearLayout.VERTICAL);
                detailBox.setPadding(dp(2),dp(4),dp(2),dp(4));
                detailBox.addView(tv(detailLabel+"批准记录",13.5f,TEXT,true));
                detailBox.addView(tv("待老板批准 "+(ac==null?0:ac.bossPending)
                    +"（助理提交）在最前，下层待确认 "+(ac==null?0:ac.lowerPending)
                    +"、待补理由 "+(ac==null?0:ac.awaitingReason)
                    +"，已批准 "+(ac==null?0:ac.approved)+" 在下方；再点同一项目收起。",10.5f,SUB,false));
                cached=detailBox;reportViews.put(key,cached);reportViewSigs.put(key,detailSig);
            }
            desired.add(cached);
            if(approvalRecords.isEmpty()){
                String ekey="approval-empty";alive.add(ekey);
                String emptySig=dark+"|approval-empty|"+detailLabel;
                View ecached=reportViews.get(ekey);
                if(ecached==null||!emptySig.equals(reportViewSigs.get(ekey))){
                    LinearLayout empty=card();
                    empty.addView(tv("该项目暂无批准记录",15,TEXT,true));
                    empty.addView(tv("成员结构化上报后，待上级确认、待补理由与已批准记录都会出现在这里；只有助理提交才进老板待拍板。",12,SUB,false));
                    ecached=empty;reportViews.put(ekey,ecached);reportViewSigs.put(ekey,emptySig);
                }
                desired.add(ecached);
            }
        }
        if(!reportApprovalDetail&&shown.isEmpty()){
            String key="empty";alive.add(key);
            String emptySig=dark+"|"+reportSnapshotReady+"|"+reportFilter+"|"+reportQuery+"|"
                +ReportCenter.serializeReporterSelection(reportSelectedIds);
            View cached=reportViews.get(key);
            if(cached==null||!emptySig.equals(reportViewSigs.get(key))){
                LinearLayout empty=card();
                empty.addView(tv(!reportSnapshotReady?"正在读取汇报…"
                    :ReportCenter.BOSS.equals(reportFilter)?"暂无报告老板":"暂无汇报",15,TEXT,true));
                empty.addView(tv(!reportSnapshotReady?"数据加载完后自动显示，未读数以加载完成为准。"
                    :reportQuery.isEmpty()
                    ?(ReportCenter.BOSS.equals(reportFilter)
                        ?"成员 @老板、报告老板或请老板拍板后，会集中出现在这里。"
                        :"当前汇报人/分类下还没有可查询的任务汇报。成员发进度、完成、验收、测试或卡点后会自动出现在这里；也可以点「选汇报人」改看其他人。")
                    :"没有搜到符合关键词的汇报，换个关键词或切到全部再看。",13,SUB,false));
                cached=empty;
                reportViews.put(key,cached);reportViewSigs.put(key,emptySig);
            }
            desired.add(cached);
        }
        for(JSONObject item:windowItems){
            String key=item.optString("key");alive.add(key);
            String itemSig=dark+"|"+jsonHash(item)+"|"+reportIsRead(item)
                +"|"+reportIsHandled(item)+"|"+reportState("pinned",key)
                +"|"+expandedReports.contains(key)+"|"+reportApprovalStateOf(item)
                +"|"+reportDecisionOf(item);
            View cached=reportViews.get(key);
            if(cached==null||!itemSig.equals(reportViewSigs.get(key))){
                cached=reportCard(item);
                reportViews.put(key,cached);reportViewSigs.put(key,itemSig);
            }
            desired.add(cached);
        }
        if(windowEnd<listItems.size()){
            String key="report-more";alive.add(key);
            String moreSig=dark+"|more|"+(listItems.size()-windowEnd);
            View cached=reportViews.get(key);
            if(cached==null||!moreSig.equals(reportViewSigs.get(key))){
                Button more=pill("显示更多汇报（还有 "+(listItems.size()-windowEnd)+" 条）",INPUT,VIOLET);
                more.setOnClickListener(v->{reportWindow+=PerfLogic.REPORT_WINDOW;sigReports="";renderReports();});
                LinearLayout wrap=new LinearLayout(this);wrap.setOrientation(LinearLayout.VERTICAL);
                wrap.setPadding(dp(2),dp(8),dp(2),dp(8));
                wrap.addView(more,new LinearLayout.LayoutParams(-1,dp(50)));
                cached=wrap;reportViews.put(key,cached);reportViewSigs.put(key,moreSig);
            }
            desired.add(cached);
        }
        java.util.Iterator<String> it=reportViews.keySet().iterator();
        while(it.hasNext()){
            String key=it.next();
            if(!alive.contains(key)){it.remove();reportViewSigs.remove(key);}
        }
        reconcileList(reportListBox,desired);
    }
    Button reportActionButton(String text,int color,int textColor,Runnable action){
        Button b=pill(text,color,textColor);
        b.setTextSize(UiTokens.textSize(11f));b.setPadding(dp(2),0,dp(2),0);
        b.setMinHeight(dp(32));b.setMinimumHeight(dp(32));
        b.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        b.setOnClickListener(v->action.run());
        return b;
    }
    View reportCard(JSONObject item){
        String key=item.optString("key");
        boolean read=reportIsRead(item);
        boolean handled=reportIsHandled(item);
        boolean archived=reportIsArchived(item);
        boolean autoArchived=item.optBoolean("auto_archive");
        boolean pinned=reportState("pinned",key);
        boolean expanded=expandedReports.contains(key);
        String status=item.optString("status");
        String decision=reportDecisionOf(item);
        String body=item.optString("body");
        DecisionChain.Route route=reportRouteOf(item);
        boolean approvalRecord=ReportCenter.isApprovalRecord(item.optString("name"),body);
        String awaitingDecision=reportAwaitingDecisionOf(item);
        boolean awaiting=!awaitingDecision.isEmpty();
        boolean escalated=reportEscalatedOf(item);
        ReportCenter.Processing processing=approvalRecord
            ?ReportCenter.processingOfRecord(item.optString("name"),
                ReportCenter.ownApprovalDecision(item.optString("name"),body),
                ReportCenter.ownAwaitingReasonDecision(item.optString("name"),body),route)
            :ReportCenter.processingOf(
                status,decision,archived,autoArchived,route,item.optString("name"));
        String approvalState=reportApprovalStateOf(item);
        boolean bossPending=reportBossPendingOf(item);
        String confirmer=awaiting?reportAwaitingWhoOf(item):reportConfirmerOf(item);
        // 单一互斥状态：待老板拍板/待补理由/待上级确认/已处理完，不叠加显示。
        String statusLabel=ReportCenter.displayStatusLabel(approvalState,bossPending,
            awaiting,confirmer,archived,autoArchived,decision,processing.state);
        LinearLayout c=card();
        c.setPadding(dp(9),dp(5),dp(9),dp(5));
        if(reportIsUnread(item))c.setBackground(bg(UiTokens.unreadContainer(dark),14,VIOLET));
        // 第一行：标题（截断）+ 单一状态；只显示项目/汇报人/标题/摘要/状态/时间。
        LinearLayout head=hbox();
        TextView title=tv((pinned?"📌 ":"")
            +ReportCenter.displayTitle(item.optString("title"),body),13f,TEXT,true);
        title.setMaxLines(expanded?2:1);title.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        int statusColor=bossPending?UiTokens.DANGER
            :awaiting?UiTokens.WARNING_DARK
            :"已处理完".equals(statusLabel)?UiTokens.SUCCESS
            :statusLabel.startsWith("待")?UiTokens.WARNING:UiTokens.TEAL;
        TextView state=tv(statusLabel+(reportIsUnread(item)?" · 未读":""),
            10.5f,statusColor,true);
        state.setSingleLine(true);state.setEllipsize(TextUtils.TruncateAt.END);
        state.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams stateLp=new LinearLayout.LayoutParams(-2,-2);
        stateLp.leftMargin=dp(6);head.addView(state,stateLp);
        c.addView(head);
        String time=item.optString("time").replace('T',' ');
        if(time.length()>=19)time=time.substring(5,19);
        else if(time.length()>16)time=time.substring(5,16);
        TextView meta=tv(memberDisplayName(item.optInt("member_id"),item.optString("name"))
            +" · "+reportScopeLabel(item)+(time.isEmpty()?"":" · "+time),10.5f,SUB,false);
        meta.setSingleLine(true);meta.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(meta);
        // 正文：成员预填助理判断不显示；内部字段清洗；折叠只摘要 2 行。
        String displayBody=ReportCenter.showAssistantJudgment(reportEffBucket(item),item.optString("name"),body)
            ?body:ReportCenter.stripPrefilledJudgment(body,item.optString("name"),item.optInt("member_id"));
        String dedupBody=ReportCenter.sanitizeDisplayText(
            ReportCenter.bodyWithoutTitle(item.optString("title"),displayBody));
        if(!dedupBody.isEmpty()){
            TextView bodyView=tv(expanded?dedupBody:ReportCenter.summaryOf(dedupBody),12f,TEXT,false);
            bodyView.setPadding(0,dp(2),0,0);bodyView.setTextIsSelectable(expanded);
            if(!expanded){bodyView.setMaxLines(2);bodyView.setEllipsize(TextUtils.TruncateAt.END);}
            c.addView(bodyView);
        }
        JSONObject file=item.optJSONObject("file");
        if(file!=null)c.addView(fileCard(file));
        if(expanded){
            addLinkCards(c,body);
            String approvedLevels=prefs().getString("report_approved_levels_"+key,"");
            ApprovalStatus structured=structuredOf(item);
            if(structured!=null&&structured.isDecided()&&!structured.approver.isEmpty())
                approvedLevels=(approvedLevels.isEmpty()?"":approvedLevels+" → ")
                    +structured.approver
                    +(ReportCenter.APPROVAL_APPROVED.equals(structured.status)
                        ?"已批准":"已驳回");
            if(!item.optString("group_decision").isEmpty())
                approvedLevels=(approvedLevels.isEmpty()?"":approvedLevels+" → ")
                    +item.optString("group_decision_by")
                    +("approved".equals(item.optString("group_decision"))?"已批准":"已驳回");
            ReportCenter.StructuredReport sr=ReportCenter.parseStructuredReport(body);
            StringBuilder extra=new StringBuilder();
            if(sr!=null)extra.append("\n").append(ReportCenter.structuredReportLine(
                sr,item.optString("name"),System.currentTimeMillis(),
                item.optString("time"),escalated,
                structured==null?"":structured.escalatedReason));
            else if(escalated)extra.append("\n").append(ReportCenter.escalatedLabel(
                structured==null?"":structured.originalSuperior(),
                structured==null?"":structured.escalatedReason))
                .append(" · 当前层：助理 · 待助理确认");
            if(awaiting)extra.append("\n").append(ReportCenter.awaitingReasonLabel(
                reportAwaitingWhoOf(item),awaitingDecision));
            String reason=structured!=null
                    &&ReportCenter.isSubstantiveReason(structured.reason)
                ?structured.reason
                :!item.optString("group_decision_reason").isEmpty()
                    ?item.optString("group_decision_reason")
                    :approvalRecord?ReportCenter.approvalReasonOf(body):"";
            if(ReportCenter.isSubstantiveReason(reason))
                extra.append("\n理由：").append(ReportCenter.sanitizeDisplayText(reason));
            String routeText="⚖ "+processing.cardLine(route,approvedLevels)
                +(structured==null?"":"\n"+structured.displayLine())
                +extra+"\n审核要求："+DecisionChain.AUDIT;
            TextView routeView=tv(ReportCenter.sanitizeDisplayText(routeText),11.5f,SUB,false);
            routeView.setPadding(0,dp(3),0,0);
            c.addView(routeView);
            String receiptStatus=receiptStatusOf(item);
            if(!receiptStatus.isEmpty()){
                JSONObject raw=receiptRawOf(item);
                boolean receiptOverdue=item.optBoolean("struct_receipt_overdue")
                    ||(raw!=null&&raw.optBoolean("receipt_overdue"));
                String by=item.optString("struct_receipt_by");
                if(by.isEmpty()&&raw!=null)by=raw.optString("receipt_by_name");
                TextView rv=tv("🧾 批准回执："+ReplyHeader.receiptLabel(receiptStatus)
                    +(by.isEmpty()?"":" · 被批准人："+by)
                    +(receiptOverdue?" · ⚠ 已超时未回馈":""),11.5f,
                    receiptOverdue?UiTokens.DANGER
                    :"completed".equals(receiptStatus)?UiTokens.SUCCESS:UiTokens.WARNING_DARK,true);
                rv.setPadding(0,dp(3),0,0);
                c.addView(rv);
            }
        }
        // 助理判断：待拍板折叠 1 行、展开全文；普通汇报不显示不占位。
        if(!autoArchived&&bossPending
                &&ReportCenter.showAssistantJudgment(reportEffBucket(item),item.optString("name"),body)){
            String judgment=ReportCenter.sanitizeDisplayText(
                ReportCenter.judgmentDisplayWithChecklist(body));
            TextView jv=tv("🧭 助理判断："+judgment,11.5f,TEXT,false);
            jv.setPadding(dp(8),dp(4),dp(8),dp(4));
            jv.setBackground(bg(UiTokens.successContainer(dark),10,UiTokens.SUCCESS));
            if(!expanded){jv.setMaxLines(1);jv.setEllipsize(TextUtils.TruncateAt.END);}
            LinearLayout.LayoutParams jlp=new LinearLayout.LayoutParams(-1,-2);
            jlp.topMargin=dp(4);c.addView(jv,jlp);
        }
        LinearLayout row1=hbox();row1.setPadding(0,dp(4),0,0);
        Button expand=reportActionButton(expanded?"收起":"展开",INPUT,TEXT,()->{
            if(expandedReports.contains(key))expandedReports.remove(key);else expandedReports.add(key);
            setReportState("read",key,true);sigReports="";renderReports();refreshNavSel();});
        // 批准/驳回只给待拍板卡（助理提交老板未决）；下层/待补理由只显示状态。
        boolean decisionItem=bossPending;
        boolean lowerLayer=!decisionItem&&!"已处理完".equals(statusLabel)
            &&(awaiting||ReportCenter.APPROVAL_PENDING.equals(approvalState));
        Button approveBtn=reportActionButton("批准",UiTokens.SUCCESS,UiTokens.ON_PRIMARY,
            ()->confirmReportDecision(item,false));
        Button rejectBtn=reportActionButton("驳回",UiTokens.DANGER,UiTokens.ON_PRIMARY,
            ()->confirmReportDecision(item,true));
        Button doneBtn=reportActionButton(autoArchived?"已处理完·已自动归档"
            :handled?"取消归档":"归档（处理完）",
            handled?INPUT:UiTokens.SUCCESS,handled?TEXT:UiTokens.ON_PRIMARY,()->{
                if(autoArchived){toast("旧报告已自动归档，不需要老板同意");return;}
                setReportState("handled",key,!handled);
                if(!handled)setReportState("read",key,true);
                recomputeStableReportCounts();
                sigReports="";renderReports();refreshNavSel();});
        String jumpLabel="群消息".equals(item.optString("source"))?"原消息"
            :"任务".equals(item.optString("source"))?"原任务":"原进展";
        Button moreBtn=reportActionButton("更多",INPUT,TEXT,()->
            new AlertDialog.Builder(this,dlgTheme()).setTitle("汇报操作")
                .setItems(new String[]{pinned?"取消置顶":"置顶",read?"标未读":"标已读","复制",jumpLabel,
                    autoArchived?"已自动归档":handled?"取消归档":"归档"},(d,which)->{
                    if(which==0){setReportState("pinned",key,!pinned);sigReports="";renderReports();}
                    else if(which==1){setReportState("read",key,!read);
                        recomputeStableReportCounts();sigReports="";renderReports();refreshNavSel();}
                    else if(which==2){copyText(memberDisplayName(item.optInt("member_id"),item.optString("name"))+" · "+reportScopeLabel(item)+" · "+item.optString("time")+"\n"+ReportCenter.sanitizeDisplayText(body));toast("汇报已复制");}
                    else if(which==3)jumpToReportSource(item);
                    else if(autoArchived)toast("旧报告已自动归档，不需要老板同意");
                    else{setReportState("handled",key,!handled);
                        if(!handled)setReportState("read",key,true);
                        recomputeStableReportCounts();
                        sigReports="";renderReports();refreshNavSel();}
                }).setNegativeButton("取消",null).show());
        row1.addView(expand,new LinearLayout.LayoutParams(0,dp(32),1));
        if(decisionItem){
            LinearLayout.LayoutParams ra=new LinearLayout.LayoutParams(0,dp(32),1);ra.leftMargin=dp(4);row1.addView(approveBtn,ra);
            LinearLayout.LayoutParams rr=new LinearLayout.LayoutParams(0,dp(32),1);rr.leftMargin=dp(4);row1.addView(rejectBtn,rr);
        }else if(lowerLayer){
            Button layerBtn=reportActionButton(statusLabel,INPUT,SUB,
                ()->toast(awaiting
                    ?"待补理由：由上级补齐批准/驳回理由，补齐才进下一层，不进老板待拍板。"
                    :"当前层："+route.level+"；"+statusLabel+"；下一层："+processing.nextLayer
                    +"。未到老板层不能跳级批准；助理批准并带判断提交后才进老板待拍板。"));
            LinearLayout.LayoutParams r2=new LinearLayout.LayoutParams(0,dp(32),2.15f);r2.leftMargin=dp(4);row1.addView(layerBtn,r2);
        }else{
            LinearLayout.LayoutParams r2=new LinearLayout.LayoutParams(0,dp(32),1.6f);r2.leftMargin=dp(4);row1.addView(doneBtn,r2);
        }
        // 回执只能被批准人本人回馈：老板端只看状态，不代签（服务器同口径拒绝）
        String receiptBy=item.optString("struct_receipt_by");
        int receiptById=item.optInt("struct_receipt_by_id",0);
        if(receiptBy.isEmpty()||receiptById<=0){JSONObject rr=receiptRawOf(item);
            if(rr!=null){if(receiptBy.isEmpty())receiptBy=rr.optString("receipt_by_name");
                if(receiptById<=0)receiptById=rr.optInt("receipt_by_id",
                    rr.optInt("receipt_member_id",0));}}
        // 回执归属按 member_id 判（同名不串），服务器没给 id 才回退名字
        int ownerId=0;
        for(int i=0;i<members.length();i++){JSONObject mm=members.optJSONObject(i);
            if(mm!=null&&"admin".equals(mm.optString("role"))){ownerId=mm.optInt("id");break;}}
        boolean receiptMine=receiptById>0&&ownerId>0?receiptById==ownerId
            :ownerName.equals(receiptBy);
        String receiptAction=expanded&&receiptMine
            ?ReplyHeader.nextReceiptAction(receiptStatusOf(item)):"";
        if(!receiptAction.isEmpty()){
            Button receiptBtn=reportActionButton(receiptAction,UiTokens.WARNING_DARK,UiTokens.ON_PRIMARY,
                ()->sendReceiptFeedback(item));
            LinearLayout.LayoutParams rc=new LinearLayout.LayoutParams(0,dp(32),1.1f);
            rc.leftMargin=dp(4);row1.addView(receiptBtn,rc);
        }
        LinearLayout.LayoutParams r3=new LinearLayout.LayoutParams(0,dp(32),0.85f);r3.leftMargin=dp(4);row1.addView(moreBtn,r3);
        c.addView(row1);
        return c;
    }

    JSONObject receiptRawOf(JSONObject item){
        JSONObject r=structuredRaw.get(item.optString("key"));
        return r;
    }
    String receiptStatusOf(JSONObject item){
        String v=item.optString("struct_receipt_status");
        if(!v.isEmpty())return v;
        JSONObject r=receiptRawOf(item);
        return r==null?"":r.optString("receipt_status");
    }
    void sendReceiptFeedback(JSONObject item){
        String status=receiptStatusOf(item);
        String stage=ReplyHeader.nextReceiptStage(status);
        if(stage.isEmpty()){toast("回执已完成，无需再回馈");return;}
        JSONObject req=new JSONObject();
        try{req.put("key",item.optString("key"));req.put("approval_key",item.optString("key"));
            req.put("stage",stage);req.put("note","手机端回馈："+ReplyHeader.nextReceiptAction(status));}
        catch(Exception ignored){}
        Net.api(server(),token,"POST","approval_receipt",req,(d,e,ch)->{
            if(d!=null&&d.optBoolean("ok")){
                // 以服务器回的 receipt_status 为准，不拿本地 stage 冒充
                String srv=d.optString("receipt_status");
                if(srv.isEmpty())srv=stage;
                try{item.put("struct_receipt_status",srv);}catch(Exception ignored){}
                JSONObject r=receiptRawOf(item);
                if(r!=null)try{r.put("receipt_status",srv);}catch(Exception ignored){}
                toast("回执已回馈："+ReplyHeader.receiptLabel(srv));
                sigReports="";renderReports();fetchStructuredApprovals();
            }else toast("回执回馈失败："+friendlyErr(d,e));
        });
    }
    void confirmReportDecision(JSONObject item,boolean reject){
        EditText in=new EditText(this);in.setHint(reject?"驳回原因（老板可选，填了记录通知）":"批准备注（老板理由可选）");
        in.setTextColor(TEXT);in.setHintTextColor(SUB);in.setPadding(dp(14),dp(10),dp(14),dp(10));
        in.setBackground(bg(INPUT,14,LINE));
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20),dp(8),dp(20),0);f.addView(in);
        f.addView(tv(reject?"老板驳回理由可选；驳回后退回整改，记录同步群里。":"老板批准理由可选；批准后进入下一阶段，记录并通知汇报人。其他上级批准/驳回必须带理由。",12,SUB,false));
        AlertDialog dlg=new AlertDialog.Builder(this,dlgTheme())
            .setTitle(reject?"驳回退回整改":"批准通过").setView(f)
            .setPositiveButton(reject?"确认驳回":"确认批准",null)
            .setNegativeButton("取消",null).create();
        dlg.setOnShowListener(d->dlg.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v->{
                String reason=in.getText().toString().trim();
                dlg.dismiss();sendReportDecision(item,reject,reason);
            }));
        dlg.show();
    }
    void sendReportDecision(JSONObject item,boolean reject,String reason){
        String name=item.optString("name");
        String title=item.optString("title");
        DecisionChain.Route route=DecisionChain.forSubmitter(name,item.optString("category"),item.optString("body"));
        String deviationType=ReportCenter.deviationType(item.optString("body"));
        String body=(name.isEmpty()?"":"@"+name+" ")
            +(deviationType.isEmpty()?"":"【"+deviationType+"·老板拍板】")
            +(reject?"【汇报驳回·退回整改】":"【本层批准·进下一层】当前层："+route.level+"；下一层："+route.nextApprover()+"；")
            +"「"+title+"」"+(reason.isEmpty()?"":" 原因/备注："+reason)
            +"（汇报key="+item.optString("key")+"）";
        // 根因修复：总聊天/主群 session_id=0 是服务器合法会话，旧版 validSessionId>0 把批准拦在本地未发。
        sendReportDecisionTo(item,reject,reason,body,item.optInt("session_id"),false);
    }
    void sendReportDecisionTo(JSONObject item,boolean reject,String reason,String body,int sid,boolean retriedGeneral){
        sendChatRawTo(body,sid,ChatMode.NORMAL,null,
            errMsg->{
                if(!retriedGeneral&&sid!=0&&errMsg!=null&&errMsg.contains("会话不存在")){
                    sendReportDecisionTo(item,reject,reason,body+"（原项目会话已删除，改发总聊天记录）",0,true);
                    return;
                }
                toast((reject?"驳回":"批准")+"发送失败，状态未改变。原因："+errMsg);
            },
            ()->{
                String prevLevels=prefs().getString("report_approved_levels_"+item.optString("key"),"");
                DecisionChain.Route r2=DecisionChain.forSubmitter(item.optString("name"),item.optString("category"),item.optString("body"));
                String nowText=ReportCenter.formatBeijing(System.currentTimeMillis());
                try{
                    item.put("struct_status",reject?"rejected":"approved");
                    item.put("struct_current_level",r2.level);
                    item.put("struct_approver","老板");
                    item.put("struct_next_level",reject?"整改后重新逐级上报":r2.nextApprover());
                    item.put("struct_time",nowText);
                    item.put("struct_reason",reason);
                }catch(Exception ignored){}
                structuredApprovals.put(item.optString("key"),new ApprovalStatus(
                    item.optString("key"),reject?"rejected":"approved",r2.level,"老板",
                    reject?"整改后重新逐级上报":r2.nextApprover(),nowText,reason));
                prefs().edit().putString("report_decision_"+item.optString("key"),
                    reject?"rejected":"approved")
                    .putString("report_decision_time_"+item.optString("key"),nowText)
                    .putString("report_approved_levels_"+item.optString("key"),
                        reject?prevLevels:(prevLevels.isEmpty()?r2.level:prevLevels+" → "+r2.level))
                    .putString("report_decision_reason_"+item.optString("key"),reason).apply();
                setReportState("read",item.optString("key"),true);
                reportSnapshotVersion++;
                recomputeStableReportCounts();
                renderReports();refreshNavSel();
                renderProjectTasks();
                toast(reject?"已驳回退回整改，已同步群里记录":"已批准进入下一阶段，已同步群里记录");
            });
    }
    java.util.List<String> extractUrls(String text){
        java.util.List<String> out=new java.util.ArrayList<>();
        if(text==null)return out;
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("https?://[^\\s，。；;）)]+").matcher(text);
        while(m.find()&&out.size()<3)out.add(m.group());
        return out;
    }
    void jumpToReportSource(JSONObject item){
        setReportState("read",item.optString("key"),true);
        String source=item.optString("source");
        if("群消息".equals(source)){
            int sessionId=item.optInt("session_id");
            if(sessionId!=chatSessionId)switchChatSession(sessionId,true);
            // 落到原消息所在分区：讨论汇报进讨论专区，普通汇报进普通分区
            boolean discuss=ChatMode.PARTITION_DISCUSSION.equals(item.optString("partition"));
            if(isTotalDivisionSession(chatSessionId)){
                chatMode=ChatMode.TOTAL_DIVISION;discussionStarted=false;saveChatMode();
                discuss=false;
            }else{
                if(discuss&&!ChatMode.DISCUSS.equals(chatMode)){chatMode=ChatMode.DISCUSS;saveChatMode();}
                if(!discuss&&(ChatMode.DISCUSS.equals(chatMode)
                        ||ChatMode.TOTAL_DIVISION.equals(chatMode))){
                    chatMode=ChatMode.NORMAL;saveChatMode();}
            }
            updateChatModeTitle();renderChatModes();updateChatPartitionUi();
            showPage(discuss?"discuss":"chat");
            String query=ReportCenter.titleOf(item.optString("body"),"");
            if(query.length()>18)query=query.substring(0,18);
            chatQuery=query;
            if(chatSearchRow!=null)chatSearchRow.setVisibility(View.VISIBLE);
            if(chatSearch!=null)chatSearch.setText(query);
            renderChatFull();
            toast("已定位到原消息，搜索框可清除");
        }else if("任务".equals(source)){
            int sessionId=item.optInt("session_id");
            if(sessionId!=0&&sessionId!=taskSessionId)switchTaskSession(sessionId);
            showPage("tasks");
            toast("已打开原任务："+item.optString("title"));
        }else{
            showPage("split");
            toast("已打开拆分进展");
        }
        sigReports="";refreshNavSel();
    }
    void showReportCategoryManager(){
        LinearLayout outer=new LinearLayout(this);outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(18),dp(8),dp(18),dp(8));
        outer.addView(tv("勾选每个成员归到哪一类。默认：助理=Jarvis，项目经理=凤雏，技术部长=卧龙，技术组=颜良/文丑，测试人员=潘凤。保存只在本机；汇报人多选在汇报页「选汇报人」。",13,SUB,false));
        ScrollView sv=new ScrollView(this);
        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0,dp(10),0,dp(10));
        sv.addView(list);
        outer.addView(sv,new LinearLayout.LayoutParams(-1,dp(430)));
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme())
            .setTitle("汇报分类管理").setView(outer)
            .setPositiveButton("完成",null).create();
        final Runnable[] rebuildHolder=new Runnable[1];
        Runnable rebuild=()->{
            list.removeAllViews();
            boolean any=false;
            for(int i=0;i<members.length();i++){
                JSONObject member=members.optJSONObject(i);
                if(!isVisibleMember(member)||"admin".equals(member.optString("role")))continue;
                any=true;
                LinearLayout rowBox=new LinearLayout(this);rowBox.setOrientation(LinearLayout.VERTICAL);
                rowBox.setPadding(dp(12),dp(10),dp(12),dp(10));
                rowBox.setBackground(bg(INPUT,16,LINE));
                LinearLayout.LayoutParams rowLp=new LinearLayout.LayoutParams(-1,-2);rowLp.bottomMargin=dp(10);
                rowBox.setLayoutParams(rowLp);
                rowBox.addView(tv(memberDisplayName(member),15,TEXT,true));
                String current=reportCategoryOf(member);
                LinearLayout options=null;
                for(int j=0;j<ReportCenter.MEMBER_CATEGORIES.length;j++){
                    if(j%3==0){options=hbox();options.setPadding(0,dp(8),0,0);rowBox.addView(options);}
                    String[] cat=ReportCenter.MEMBER_CATEGORIES[j];
                    boolean sel=cat[0].equals(current);
                    Button option=pill((sel?"✓ ":"")+cat[1],sel?VIOLET:CARD,sel?UiTokens.ON_PRIMARY:TEXT);
                    option.setTextSize(UiTokens.textSize(12f));option.setPadding(dp(3),0,dp(3),0);
                    option.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
                    final int memberId=member.optInt("id");
                    final String category=cat[0];
                    option.setOnClickListener(v->{
                        prefs().edit().putString(ReportCenter.categoryStorageKey(serverMode,memberId),category).apply();
                        refreshSnapshotCategories();
                        sigReports="";renderReports();refreshNavSel();
                        if(rebuildHolder[0]!=null)rebuildHolder[0].run();
                    });
                    LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(50),1);
                    if(j%3>0)lp.leftMargin=dp(6);
                    options.addView(option,lp);
                }
                list.addView(rowBox);
            }
            int hiddenCount=hiddenPlaceholderMembers().size();
            if(hiddenCount>0)list.addView(tv(MemberVisibility.hiddenSummary(hiddenCount),12,SUB,false));
            if(!any)list.addView(tv("暂无成员数据，先刷新成员后再分类。",13,SUB,false));
        };
        rebuildHolder[0]=rebuild;
        rebuild.run();
        dialog.setOnDismissListener(d->{refreshSnapshotCategories();sigReports="";renderReports();refreshNavSel();});
        dialog.show();
    }

    void buildMorePage(LinearLayout body){
        // 全 App 唯一「更多」：原看板弹窗功能（导出/导入账号等）全部并入这里，不重复、不丢功能
        String[][] items={{"⚡","老板指令","command"},{"◔","额度管理","quota"},
            {"✓","任务","tasks"},{"🏠","本地群聊","local"},{"🧩","项目拆分","split"},{"◈","项目任务","projectTasks"},{"⚑","总分工模式","chiefSplit"},{"★","绩效","performance"},
            {"👥","新增成员","member"},{"§","规则","rules"},{"📁","文件","files"},
            {"🧠","群记忆","memory"},{"▦","账号看板","board"},{"◔","用量统计","stats"},
            {"↩","回复汇总","replies"},{"🔑","群主令牌","token"},{"🖥","电脑服务器","server"},{"⇩","导出聊天","expChat"},{"⇩","导出记忆","expMem"},
            {"🔊","语音朗读","voiceRead"},{"⬆","检查更新","updCheck"},{"⇩","导出账号","expAcc"},{"⇪","导入账号","impAcc"},{"↻","立即刷新","refresh"},
            {dark?"☀":"☾",dark?"浅色模式":"深色模式","theme"}};
        int[] colors={UiTokens.PRIMARY,UiTokens.TEAL,UiTokens.INFO,UiTokens.TEAL,UiTokens.PRIMARY,UiTokens.WARNING_DARK,UiTokens.PRIMARY,UiTokens.WARNING_DARK,
            UiTokens.PINK,UiTokens.STATE_UNKNOWN,UiTokens.TEAL,UiTokens.PURPLE,UiTokens.INFO,UiTokens.WARNING,
            UiTokens.CYAN,UiTokens.DANGER,UiTokens.TEAL,UiTokens.SUCCESS,UiTokens.CYAN,UiTokens.SUCCESS,UiTokens.CYAN,UiTokens.PRIMARY,UiTokens.ORANGE,UiTokens.SUCCESS,UiTokens.PINK};
        int rows=(items.length+2)/3;
        for(int r=0;r<rows;r++){LinearLayout row=hbox();row.setGravity(Gravity.CENTER);
            for(int col=0;col<3;col++){int i=r*3+col;
                if(i>=items.length){View sp=new View(this);
                    LinearLayout.LayoutParams splp=new LinearLayout.LayoutParams(0,dp(96),1);
                    splp.setMargins(dp(4),dp(4),dp(4),dp(4));row.addView(sp,splp);continue;}
                LinearLayout tile=new LinearLayout(this);tile.setOrientation(LinearLayout.VERTICAL);tile.setGravity(Gravity.CENTER);
                tile.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),bg(CARD,18,LINE),bg(UiTokens.MASK,18,0)));
                tile.setElevation(dp(3));
                TextView ic=tv(items[i][0],20,colors[i],true);ic.setGravity(Gravity.CENTER);ic.setBackground(bg(UiTokens.surfaceContainerHigh(dark),999,0));tile.addView(ic,new LinearLayout.LayoutParams(dp(48),dp(48)));
                TextView lb=tv(items[i][1],12.5f,TEXT,true);lb.setGravity(Gravity.CENTER);lb.setSingleLine(true);
                lb.setPadding(0,dp(5),0,0);tile.addView(lb);
                pressFx(tile);final String act=items[i][2];
                tile.setOnClickListener(v->{
                    if("board".equals(act)||"stats".equals(act))openBoard(act,null);
                    else if("expAcc".equals(act))openBoard("board","export");
                    else if("impAcc".equals(act))openBoard("board","import");
                    else if("token".equals(act))showTokenDialog();
                    else if("expChat".equals(act))exportText("聊天记录",chatText());
                    else if("expMem".equals(act))exportText("群记忆",memText());
                    else if("quad".equals(act))startActivity(new Intent(this,QuadActivity.class));
                    else if("quota".equals(act))startActivity(new Intent(this,QuotaActivity.class));
                    else if("replies".equals(act))startActivity(new Intent(this,RepliesActivity.class));
                    else if("voiceRead".equals(act))showVoicePage();
                    else if("updCheck".equals(act))UpdateChecker.checkManual(this);
                    else if("refresh".equals(act)){refreshAll();toast("正在刷新…");}
                    else if("theme".equals(act)){dark=!dark;prefs().edit().putBoolean("dark",dark).apply();
                        palette();build();showPage("more");if(!token.isEmpty())refreshAll();}
                    else showPage(act);
                });
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(96),1);
                lp.setMargins(dp(4),dp(4),dp(4),dp(4));row.addView(tile,lp);}
            body.addView(row);}
        LinearLayout note=card();note.addView(ct("连接方式"));
        note.addView(tv("底部：中心看总览、聊天是老板下达要求/普通沟通、讨论是成员内部讨论执行方案、汇报只看最终结果与验收汇总、共享区看共享项目/源码作品文件/谁在操作哪个文件/成员在线（点项目可筛选，3秒自动刷新）、叠话多号并行、更多放其余功能（回复汇总已并入更多，避免重复入口）。项目任务模式在更多→项目任务：阶段拆分→执行→潘凤测试→整改→复测→助理验收→批准完成，驳回退回整改，软件不能跳过潘凤测试复测。"+ChiefSplitFlow.HELP_LINE+"拍板链：颜良/文丑→卧龙拍板、卧龙→凤雏拍板、凤雏→助理拍板、助理→老板拍板（重大/最终）；潘凤不归技术部管、直属凤雏和助理，测试/复测结论报凤雏/助理、问题清单发技术部整改，技术部不能干预潘凤结论，复测结论须凤雏+助理同时同意才报老板、任一不同意退回整改/复测写原因；技术组产出未经潘凤验证不得进入验收/汇报，潘凤严查功能/逻辑/边界/真机模拟区别/未验证项，不过关一律退回不放水；上级拍板下级事项须严格审核证据/风险/结果，超权限或重大继续向上。"+DecisionChain.ASSISTANT_ACTIVE_REPLY+"绩效在更多→绩效：所有员工适应绩效制，上级按评分链给下级打分（卧龙评颜良文丑、凤雏评卧龙和潘凤、助理评凤雏、老板评助理），维度效率/能力/质量/响应/整改落实；员工懈怠先提醒协助、定整改措施期限、复评，未改逐级上报，评分记录只存本机。额度在更多→额度管理。只用电脑服务器（已删 Cloudflare 线路/限额/令牌入口）；下载直链除外先保留、仍走二号直链，只读下载不影响软件运行线路。聊天 1 秒、状态 2 秒刷新。",13,SUB,false));
        body.addView(note);
    }
    protected void onResume(){super.onResume();foreground=true;
        boolean d=prefs().getBoolean("dark",false);
        if(d!=dark){dark=d;palette();build();}
        startPoll();startSse();updatePcStatusAnimation();
        if(buildingView!=null)buildingView.setActive("center".equals(section));
        renderMembers();renderOverview();renderLocalGroup();
        if(!token.isEmpty()){fetchMessages();fetchMembers();fetchSessions();fetchReports();fetchPcStatus(false);fetchFreeChat(false);}UpdateChecker.maybeCheck(this);}
    protected void onPause(){saveChatDraftFor(chatSessionId);foreground=false;stopPoll();stopPcStatusAnimation();if(buildingView!=null)buildingView.setActive(false);stopAudio();pauseInlineVideos();super.onPause();}
    protected void onDestroy(){foreground=false;stopPoll();stopPcStatusAnimation();if(buildingView!=null)buildingView.setActive(false);stopAudio();pauseInlineVideos();handler.removeCallbacksAndMessages(null);super.onDestroy();}
    int pollTick=0;
    final Runnable pollRunnable=new Runnable(){public void run(){
        if(!foreground){pollRunning=false;return;}
        // v2.9.23 分频错峰：聊天页消息1秒/状态2秒不变；其他页降频，
        // 各路不在同一秒扎堆回调抢主线程，浏览滑动不被轮询打断。后台完全停轮询。
        if(!token.isEmpty()){
            pollTick++;
            // SSE 在线时轮询降为兜底（10秒），断线恢复原频率
            if(PerfLogic.messagesDue(section,pollTick)&&(!sseConnected||pollTick%10==0))fetchMessages();
            if(PerfLogic.membersDue(pollTick)&&(!sseConnected||pollTick%15==0))fetchMembers();
            if(PerfLogic.sessionsDue(section,pollTick)&&(!sseConnected||pollTick%15==1))fetchSessions();
            if(PerfLogic.splitsDue(section,pollTick))fetchSplits();
            if(PerfLogic.freeChatDue(section,pollTick))fetchFreeChat(false);
            if(PerfLogic.overviewDue(section,pollTick))fetchOverview();
            if(pollTick%2==0){
                if("tasks".equals(section))fetchTasks();
                if("report".equals(section))fetchReports();
                if("chiefSplit".equals(section))fetchChiefSplits(false);
            }
            if("server".equals(section)||"center".equals(section))fetchPcStatus(false);
            if(PerfLogic.sharedDue(section,pollTick))fetchShared(false); // 共享区3秒轮询，离页停
        }
        checkVisibleMediaLoads();
        handler.postDelayed(this,1000);}};

    // 手机 SSE 推送（v2.9.32）：接电脑服务器 /taskgroup/events，老板令牌鉴权，
    // Last-Event-ID 断线恢复，指数退避重连；事件到即增量拉取，轮询降兜底。
    volatile boolean sseConnected=false; volatile long sseLastEventId=0; Thread sseThread;
    void startSse(){
        if(sseThread!=null&&sseThread.isAlive())return;
        sseLastEventId=prefs().getLong("sse_last_event_id",0);
        sseThread=new Thread(()->{
            long backoff=2000;
            while(foreground){
                java.net.HttpURLConnection c=null;
                try{
                    if(token.isEmpty()){Thread.sleep(3000);continue;}
                    java.net.URL u=new java.net.URL(server()+"/events?agent_version="+BuildVersion.NAME);
                    c=(java.net.HttpURLConnection)u.openConnection();
                    c.setRequestProperty("Authorization","Bearer "+token);
                    c.setRequestProperty("Accept","text/event-stream");
                    if(sseLastEventId>0)c.setRequestProperty("Last-Event-ID",String.valueOf(sseLastEventId));
                    c.setConnectTimeout(10000);c.setReadTimeout(90000);
                    if(c.getResponseCode()!=200)throw new java.io.IOException("sse http "+c.getResponseCode());
                    sseConnected=true;backoff=2000;
                    BufferedReader br=new BufferedReader(new InputStreamReader(c.getInputStream(),"UTF-8"));
                    String line;long lastFetch=0;
                    while(foreground&&(line=br.readLine())!=null){
                        if(line.startsWith("id:")){
                            try{sseLastEventId=Long.parseLong(line.substring(3).trim());
                                prefs().edit().putLong("sse_last_event_id",sseLastEventId).apply();}catch(Exception ignored){}
                        }else if(line.startsWith("event:")||line.startsWith("data:")){
                            long now=System.currentTimeMillis();
                            if(now-lastFetch>800){lastFetch=now;
                                handler.post(()->{if(foreground&&!token.isEmpty()){
                                    fetchMessages();fetchSessions();fetchMembers();
                                    if(SharedArea.SECTION.equals(section))fetchShared(false);}});}
                        }
                    }
                }catch(Exception e){/* 断线退避重连 */}
                sseConnected=false;
                if(c!=null)try{c.disconnect();}catch(Exception ignored){}
                try{Thread.sleep(backoff);}catch(Exception ignored){}
                backoff=Math.min(30000,backoff*2);
            }
        },"muse-sse");
        sseThread.setDaemon(true);sseThread.start();
    }
    void startPoll(){if(pollRunning)return;pollRunning=true;handler.postDelayed(pollRunnable,1000);}
    void stopPoll(){pollRunning=false;handler.removeCallbacks(pollRunnable);}

    TextView tv(String s,float z,int c,boolean bold){TextView t=new TextView(this);t.setText(s);t.setTextSize(UiTokens.textSize(z));t.setTextColor(c);t.setLineSpacing(0,1.12f);t.setIncludeFontPadding(false);if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);return t;}
    GradientDrawable bg(int c,int r,int st){GradientDrawable g=new GradientDrawable();g.setColor(c);g.setCornerRadius(dp(UiTokens.radius(r)));if(st!=0)g.setStroke(Math.max(1,dp(1)),st);return g;}
    Button pill(String s,int c,int tc){Button b=new Button(this);b.setText(s);b.setTextColor(tc);b.setTextSize(UiTokens.textSize(14f));b.setTypeface(Typeface.DEFAULT_BOLD);b.setAllCaps(false);
        b.setSingleLine(true);b.setEllipsize(android.text.TextUtils.TruncateAt.END);b.setIncludeFontPadding(false);b.setGravity(Gravity.CENTER);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),bg(c,999,0),bg(UiTokens.MASK,999,0)));
        b.setPadding(dp(12),0,dp(12),0);b.setMinWidth(0);b.setMinimumWidth(0);b.setMinHeight(dp(48));b.setMinimumHeight(dp(48));b.setStateListAnimator(null);b.setElevation(0);pressFx(b);return b;}
    void pressFx(View v){v.setOnTouchListener((view,ev)->{
        if(ev.getAction()==MotionEvent.ACTION_DOWN)view.animate().scaleX(0.965f).scaleY(0.965f).setDuration(90).start();
        else if(ev.getAction()==MotionEvent.ACTION_UP||ev.getAction()==MotionEvent.ACTION_CANCEL)
            view.animate().scaleX(1f).scaleY(1f).setDuration(160).setInterpolator(new android.view.animation.OvershootInterpolator(1.6f)).start();
        return false;});}
    void entrance(View v,int idx){v.setAlpha(0f);v.setTranslationY(dp(16));
        v.animate().alpha(1f).translationY(0).setDuration(340).setStartDelay(Math.min(idx,7)*55L)
         .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();}
    EditText dlg(EditText e){e.setTextColor(TEXT);e.setHintTextColor(SUB);e.setBackground(bg(INPUT,16,LINE));e.setPadding(dp(14),dp(10),dp(14),dp(10));e.setMinHeight(dp(54));e.setGravity(Gravity.CENTER_VERTICAL);e.setIncludeFontPadding(false);return e;}
    TextView ct(String s){TextView t=tv(s,18,TEXT,true);t.setPadding(0,0,0,dp(10));return t;}
    LinearLayout card(){LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(dp(10),dp(7),dp(10),dp(7));c.setBackground(bg(CARD,18,LINE));c.setElevation(dp(2));if(Build.VERSION.SDK_INT>=28){c.setOutlineSpotShadowColor(dark?UiTokens.SHADOW:UiTokens.PRIMARY);c.setOutlineAmbientShadowColor(dark?UiTokens.SHADOW:UiTokens.PRIMARY_SOFT);}
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);c.setLayoutParams(lp);return c;}
    LinearLayout hbox(){LinearLayout h=new LinearLayout(this);h.setOrientation(LinearLayout.HORIZONTAL); h.setBaselineAligned(false);h.setGravity(Gravity.CENTER_VERTICAL);return h;}

    Drawable chatCircleBg(boolean sel){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            UiTokens.avatarGradient(sel));
        g.setShape(GradientDrawable.OVAL); if(sel)g.setStroke(dp(3),UiTokens.ON_PRIMARY);
        return new RippleDrawable(ColorStateList.valueOf(UiTokens.OVERLAY_ON_DARK),g,bg(UiTokens.ON_PRIMARY,999,0));}
    void showChatPage(boolean show){showPage(show?"chat":"center");}
    // 聊天页装饰背景：斜向渐变 + 两颗半透明光晕圆（纯图形，不拦截触摸）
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
    // 最新消息永远在最下面：无条件滚到底（二次延时滚，兜住图片/文件卡异步撑高）
    void scrollChatBottom(){if(chatScroll==null)return;chatNearBottom=true;
        chatScroll.post(()->chatScroll.fullScroll(View.FOCUS_DOWN));
        chatScroll.postDelayed(()->{chatNearBottom=true;chatScroll.fullScroll(View.FOCUS_DOWN);},160);}
    void pickFile(){if(token.isEmpty()){toast("先填群主令牌");return;}
        Intent it=new Intent(Intent.ACTION_GET_CONTENT);it.setType("*/*");it.addCategory(Intent.CATEGORY_OPENABLE);
        try{startActivityForResult(Intent.createChooser(it,"选择文件发到群里"),7001);}catch(Exception e){toast("没有文件选择器");}}
    protected void onActivityResult(int req,int res,Intent data){super.onActivityResult(req,res,data);
        if(req!=7001||res!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();String name="file";String mime=getContentResolver().getType(uri);
        try(android.database.Cursor cur=getContentResolver().query(uri,null,null,null,null)){
            if(cur!=null&&cur.moveToFirst()){int i=cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if(i>=0&&cur.getString(i)!=null)name=cur.getString(i);}}catch(Exception ignored){}
        final String fname=name;
        final int uploadSessionId=chatSessionId;final String uploadMode=chatMode;
        if(!ChatMode.validUploadSessionId(uploadSessionId)){toast("还没选定会话，文件未发送。先新建或打开一个对话。");fetchSessions();return;}
        new Thread(()->{try{ByteArrayOutputStream bos=new ByteArrayOutputStream();
                try(InputStream is=getContentResolver().openInputStream(uri)){byte[] buf=new byte[16384];int n;
                    while((n=is.read(buf))>0){bos.write(buf,0,n);if(bos.size()>32*1024*1024)throw new Exception("文件超过32MB");}}
                byte[] bytes=bos.toByteArray();
                handler.post(()->{toast("正在上传 "+fname+"…");
                    String note=chatInput.getText().toString().trim();
                    Net.upload(server(),token,fname,mime,bytes,note,uploadSessionId,uploadMode,(d,e,ch)->{
                        if(d!=null&&d.optBoolean("ok")){toast("文件已发到当前会话");
                            // 只清掉随文件发出的那段说明；上传期间新写的草稿不能被误清
                            if(uploadSessionId==chatSessionId&&chatInput!=null&&chatInput.getText().toString().trim().equals(note)){chatInput.setText("");chatDraft="";saveChatDraftFor(uploadSessionId);}
                            if(uploadSessionId==chatSessionId)fetchMessages();}
                        else{err(d,e,ch);toast("文件发送失败："+friendlyErr(d,e));}});});
            }catch(Exception ex){handler.post(()->toast("读取文件失败："+ex.getMessage()));}}).start();
    }
    void showEmoji(){
        String[] items={"😀","😂","👍","👏","🔥","✅","❌","⏰","📌","🎨","🧠","⚡",
            "收到","好的","继续","加快速度","汇报进度","检查在线","做个作品","记住这条"};
        new AlertDialog.Builder(this,dlgTheme()).setTitle("表情 / 常用语").setItems(items,(d,w)->{
            String ins=items[w].length()>2?items[w]+"。":items[w];
            int pos=Math.max(0,chatInput.getSelectionStart());
            chatInput.getText().insert(pos,ins);chatInput.requestFocus();
            chatInput.setSelection(pos+ins.length());}).show();
    }
    /** 回复某条消息时绑定明确任务上下文：消息带 task_id 才记，无 task_id 清空不乱带。 */
    void setPendingReplyContext(JSONObject m,boolean quote){
        pendingReplyToId=quote?m.optLong("id"):0;
        pendingReplySessionId=chatSessionId;
        pendingReplyName=m.optString("name");
        pendingReplyTaskId=m.optLong("task_id",0);
        pendingReplyTaskName=pendingReplyTaskId>0?clean(m,"task_name"):"";
    }
    /** 点回复头看任务：本地任务列表有就弹详情，没有就去任务页刷新，不编造。 */
    void showTaskById(long taskId,String taskName){
        for(int i=0;i<tasks.length();i++){JSONObject t=tasks.optJSONObject(i);
            if(t!=null&&t.optLong("id")==taskId){
                StringBuilder sb=new StringBuilder();
                sb.append("任务ID：#").append(taskId).append("\n");
                sb.append("任务名：").append(t.optString("title")).append("\n");
                sb.append("状态：").append(taskStatusLabel(t.optString("status"))).append("\n");
                if(!clean(t,"assignee_name").isEmpty())
                    sb.append("负责人：").append(memberDisplayName(
                        t.optInt("assignee_id"),clean(t,"assignee_name"))).append("\n");
                if(!clean(t,"acceptance").isEmpty())
                    sb.append("验收标准：").append(clean(t,"acceptance")).append("\n");
                if(!clean(t,"blocked_reason").isEmpty())
                    sb.append("阻塞：").append(clean(t,"blocked_reason")).append("\n");
                String res=t.optString("result");
                if(!res.isEmpty()&&!"null".equals(res))sb.append("结果：").append(res);
                new AlertDialog.Builder(this,dlgTheme())
                    .setTitle("任务 #"+taskId+" · "+t.optString("title"))
                    .setMessage(sb.toString())
                    .setPositiveButton("知道了",null)
                    .setNeutralButton("回复任务",(d,w)->replyToTask(t))
                    .show();
                return;
            }}
        toast("任务 #"+taskId+(taskName==null||taskName.isEmpty()?"":"「"+taskName+"」")
            +" 本地列表还没拉到，去任务页刷新");
        fetchTasks();showPage("tasks");
    }
    /** 任务卡回复：绑定 task_id 上下文到任务所属会话（无所属用当前会话），发送时带 task_id。 */
    void replyToTask(JSONObject t){
        if(t==null)return;
        int sid=t.optInt("session_id",0);
        if(sid>0&&sid!=chatSessionId)switchChatSession(sid,true);
        pendingReplyToId=0;pendingReplySessionId=chatSessionId;
        pendingReplyName=clean(t,"assignee_name");
        pendingReplyTaskId=t.optLong("id",0);
        pendingReplyTaskName=t.optString("title");
        String who=clean(t,"assignee_name");
        showPage("chat");
        if(chatInput!=null){
            chatInput.setText((who.isEmpty()?"":"@"+who+" ")
                +"回复任务 #"+pendingReplyTaskId+"「"+pendingReplyTaskName+"」：");
            chatInput.requestFocus();
            chatInput.setSelection(chatInput.getText().length());
        }
        toast("已绑定任务 #"+pendingReplyTaskId+"，发送将带 task_id");
    }
    void msgMenu(JSONObject m){
        JSONObject f=m.optJSONObject("file");
        java.util.List<String> items=new java.util.ArrayList<>();
        items.add("复制内容");items.add("@"+m.optString("name")+" 回复");items.add("引用回复");items.add("勾选删除");items.add("删除这条");
        if(f!=null){items.add("打开文件");items.add("用其他应用打开");items.add("下载文件");items.add("复制文件链接");}
        new AlertDialog.Builder(this,dlgTheme()).setTitle(memberDisplayName(m.optInt("member_id"),m.optString("name"))).setItems(items.toArray(new String[0]),(d,w)->{
            String it=items.get(w);
            if(it.equals("复制内容")){copyText(m.optString("body"));toast("已复制");}
            else if(it.startsWith("@")){setPendingReplyContext(m,false);
                chatInput.setText("@"+m.optString("name")+" ");chatInput.requestFocus();
                chatInput.setSelection(chatInput.getText().length());}
            else if(it.equals("勾选删除")){chatSelectMode=true;chatSelected.clear();chatSelected.add(m.optLong("id"));updateChatSelBar();renderChatFull();}
            else if(it.equals("删除这条")){confirmDeleteIds(java.util.Collections.singletonList(m.optLong("id")),"删除这条消息？");}
            else if(it.equals("引用回复")){String b=m.optString("body");
                setPendingReplyContext(m,true);
                chatInput.setText("回复「"+b.substring(0,Math.min(30,b.length()))+"」：");chatInput.requestFocus();
                chatInput.setSelection(chatInput.getText().length());}
            else if(f!=null&&it.equals("打开文件"))previewFile(f);
            else if(f!=null&&it.equals("用其他应用打开"))openWithSystem(f);
            else if(f!=null&&it.equals("下载文件"))downloadFile(f);
            else if(f!=null){copyText(fileUrl(f));toast("链接已复制");}
        }).show();
    }
    void updateChatSelBar(){if(chatSelBar!=null)chatSelBar.setVisibility(chatSelectMode?View.VISIBLE:View.GONE);
        if(chatSelInfo!=null)chatSelInfo.setText("已选 "+chatSelected.size()+" 条");}
    void exitChatSelect(){chatSelectMode=false;chatSelected.clear();updateChatSelBar();renderChatFull();}
    void showChatClear(){
        if(token.isEmpty()){toast("先填群主令牌");return;}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("清理聊天")
            .setItems(new String[]{"勾选删除","清空全部聊天"},(d,w)->{
                if(w==0){chatSelectMode=true;chatSelected.clear();updateChatSelBar();renderChatFull();toast("点消息勾选，再点删除所选");}
                else new AlertDialog.Builder(this,dlgTheme()).setTitle("清空全部聊天？")
                    .setMessage("群里全部聊天记录都会删除，成员那边也看不到，不能恢复。")
                    .setPositiveButton("清空",(dd,ww)->clearAllChat())
                    .setNegativeButton("取消",null).show();
            }).show();}
    void confirmDeleteSelected(){
        if(chatSelected.isEmpty()){toast("先勾选要删的消息");return;}
        confirmDeleteIds(new java.util.ArrayList<>(chatSelected),"删除所选 "+chatSelected.size()+" 条消息？");}
    void confirmDeleteIds(java.util.List<Long> ids,String title){
        new AlertDialog.Builder(this,dlgTheme()).setTitle(title)
            .setMessage("删除后群里看不到，不能恢复。")
            .setPositiveButton("删除",(d,w)->deleteMessages(ids))
            .setNegativeButton("取消",null).show();}
    void deleteMessages(java.util.List<Long> ids){
        if(token.isEmpty()){toast("先填群主令牌");return;}
        JSONObject body=new JSONObject();JSONArray arr=new JSONArray();
        for(long id:ids)arr.put(id);
        try{body.put("ids",arr);}catch(Exception ignored){}
        Net.api(server(),token,"POST","delete_messages",body,(d,e,ch)->{
            if(d!=null&&d.optBoolean("ok")){removeLocalMessages(new HashSet<>(ids));
                toast("已删除 "+d.optInt("deleted")+" 条");exitChatSelect();}
            else err(d,e,ch);});}
    void clearAllChat(){
        JSONObject clr=new JSONObject();try{clr.put("session_id",chatSessionId);}catch(Exception ignored){}
        Net.api(server(),token,"POST","clear_messages",clr,(d,e,ch)->{
            if(d!=null&&d.optBoolean("ok")){messages=new JSONArray();clearChatCacheForSession(chatSessionId);lastMsgId=0;firstMsgs=true;markChatSessionSeen(chatSessionId);localDiscussionActive=false;discussionStarted=false;refreshNavSel();
                sigFiles="";renderChatFull();renderFiles();exitChatSelect();
                toast("已清空 "+d.optInt("deleted")+" 条聊天");}
            else err(d,e,ch);});}
    void removeLocalMessages(Set<Long> ids){
        JSONArray keep=new JSONArray();
        for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);
            if(m!=null&&!ids.contains(m.optLong("id")))keep.put(m);}
        messages=keep;sigFiles="";renderChatFull();renderFiles();}
    boolean isStatusMember(JSONObject m){
        if(m==null)return false;
        return MemberVisibility.countedExternalMember(m.optInt("id"),m.optString("role"),clean(m,"name"),
            tokenVerified(m),clean(m,"last_seen"),PresenceControl.connected(m),
            m.has("connection_count")&&!m.isNull("connection_count")?m.optInt("connection_count"):0,
            clean(m,"last_connected_at"),clean(m,"last_ack_at"),m.optBoolean("online"),
            m.optString("state"),PresenceControl.forcedOffline(m),clean(m,"agent_version"),
            locallyKnownMember(m));
    }
    void updateChatStatus(){
        int total=0,on=0,busy=0;
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            if(!isStatusMember(m))continue;
            total++;
            boolean reachable=presenceReachable(m)||PresenceControl.isBusy(m);
            if(reachable){on++;if(PresenceControl.isBusy(m))busy++;}}
        int off=total-on;
        chatOfflineCount=off;
        chatMemberStatus=ChatMode.statusText(on,total,busy,off,false);
        renderChatStatus();
    }
    // 状态栏唯一写入口：成员轮询与消息轮询都只更新各自字段，再由这里拼装；文本没变不 setText
    void renderChatStatus(){
        if(chatStatus==null)return;
        String member=chatMemberStatus.isEmpty()?ChatMode.statusText(0,0,0,0,false):chatMemberStatus;
        String text=chatDiscussionStatus.isEmpty()?member:"讨论中 · "+member;
        if(!text.equals(chatStatus.getText().toString()))chatStatus.setText(text);
        int color=chatOfflineCount>0?(UiTokens.warningText(dark)):TEXT; // 状态在弹窗卡片上，深浅色都保持高对比
        if(chatStatus.getCurrentTextColor()!=color)chatStatus.setTextColor(color);
    }
    void setChatPinned(boolean pinned){
        chatSessionPinned=pinned;
        prefs().edit().putBoolean("chat_session_pinned",pinned).apply();
    }
    // 发送失败恢复草稿：输入框已有新内容时拼在前面，不覆盖新写的内容
    void restoreChatDraft(String t){restoreChatDraft(t,chatSessionId);}
    void restoreChatDraft(String t,int sessionId){
        if(sessionId>0&&sessionId!=chatSessionId){
            // 发送期间已切到别的总聊天/项目：草稿存回原会话，不串到当前输入框
            String old=prefs().getString(ChatScope.draftKey(serverMode,sessionId),"");
            String merged=old==null||old.trim().isEmpty()||old.trim().equals(t)?t:t+"\n"+old;
            prefs().edit().putString(ChatScope.draftKey(serverMode,sessionId),merged).apply();
            toast("发送失败，内容已恢复到原聊天草稿");
            return;
        }
        if(chatInput==null){chatDraft=t;saveChatDraftFor(sessionId);return;}
        String cur=chatInput.getText().toString();
        if(cur.trim().equals(t))return;
        String merged=cur.trim().isEmpty()?t:t+"\n"+cur;
        chatDraft=merged;chatInput.setText(merged);saveChatDraftFor(sessionId);
        chatInput.setSelection(Math.min(t.length(),merged.length()));
        if("chat".equals(section))chatInput.requestFocus();
        toast("发送失败，内容已恢复到输入框");
    }
    void restoreCommandDraft(String t){
        if(input==null)return;
        String cur=input.getText().toString();
        if(cur.trim().equals(t))return;
        String merged=cur.trim().isEmpty()?t:t+"\n"+cur;
        input.setText(merged);input.setSelection(Math.min(t.length(),merged.length()));
        if("command".equals(section))input.requestFocus();
        toast("发送失败，内容已恢复到输入框");
    }
    // 成员管理操作防重入 + 按钮禁用（生成/重置/唤醒ID/删除共用一把锁，避免响应乱序覆盖令牌）
    boolean beginMemberAdminOp(){memberAdminMode=serverMode;
        if(memberAdminBusy){toast("上一个成员操作还在处理中，稍等一下");return false;}
        memberAdminBusy=true;applyMemberAdminBusy();return true;
    }
    void endMemberAdminOp(){memberAdminBusy=false;applyMemberAdminBusy();}
    void applyMemberAdminBusy(){
        if(genMemberBtn!=null){genMemberBtn.setEnabled(!memberAdminBusy);
            genMemberBtn.setAlpha(memberAdminBusy?0.5f:1f);
            genMemberBtn.setText(memberAdminBusy?"正在生成…":"⚡ 一键生成令牌");}
        if(genOfficialBtn!=null){genOfficialBtn.setEnabled(!memberAdminBusy);
            genOfficialBtn.setAlpha(memberAdminBusy?0.5f:1f);
            genOfficialBtn.setText(memberAdminBusy?"正在创建…":"＋ 创建官方连接成员");}
        setEnabledRecursive(memberListBox,!memberAdminBusy);
        setEnabledRecursive(memberResultBox,!memberAdminBusy);
    }
    void setEnabledRecursive(View v,boolean enabled){
        if(v==null)return;
        if(v instanceof Button)v.setEnabled(enabled);
        if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++)setEnabledRecursive(g.getChildAt(i),enabled);}
    }
    void showAtPicker(){
        // 隔离：分组群只@本组成员，总聊天@全员，跨组人不出现在选择里
        java.util.List<String> allowed=sessionMemberNames(findChatSession(chatSessionId));
        java.util.List<String> names=new java.util.ArrayList<>();
        names.add(allowed.isEmpty()?"所有人":"所有人（本组）");
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            if(isVisibleMember(m)&&!"admin".equals(m.optString("role"))
                &&GroupMembers.canMention(clean(m,"name"),allowed))names.add(clean(m,"name"));}
        JSONArray exts=extMembers(); for(int i=0;i<exts.length();i++){JSONObject e=exts.optJSONObject(i); if(e!=null)names.add(clean(e,"name")+"（外部模型）");}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("提醒谁（不@默认所有人）")
            .setItems(names.toArray(new String[0]),(d,w)->{
                String ins="@"+names.get(w).replace("（外部模型）","").replace("（本组）","")+" ";
                int pos=Math.max(0,chatInput.getSelectionStart());
                chatInput.getText().insert(pos,ins);chatInput.requestFocus();
                chatInput.setSelection(pos+ins.length());}).show();
    }
    void build(){stopPcStatusAnimation();pcMetricViews.clear();msgViewCache.clear();msgViewSigs.clear();sigChatScope="";stopAudio();pauseInlineVideos();audioUis.clear();inlineVideos.clear();if(chatInput!=null)saveChatDraftFor(chatSessionId);if(chatSessionId>0)chatDraft=prefs().getString(ChatScope.draftKey(serverMode,chatSessionId),chatDraft==null?"":chatDraft);if(localInput!=null)localDraft=localInput.getText().toString();if(input!=null)commandDraft=input.getText().toString();sigMembers="";sigTasks="";sigMem="";sigFiles="";sigMemberAdmin="";sigRules="";sigOverview="";sigProjectTasks="";sigSharedFilter="";sharedMemberViews.clear();sharedMemberSigs.clear();sharedProjectViews.clear();sharedProjectSigs.clear();sharedActivityViews.clear();sharedActivitySigs.clear();sharedFileViews.clear();sharedFileSigs.clear();
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setClipChildren(false);root.setClipToPadding(false);
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,UiTokens.pageGradient(dark));root.setBackground(g);
        LinearLayout head=new LinearLayout(this);appHead=head;head.setOrientation(LinearLayout.VERTICAL);head.setPadding(dp(18),dp(20),dp(18),dp(16));
        GradientDrawable hg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,UiTokens.headerGradient(dark));
        hg.setCornerRadii(new float[]{0,0,0,0,dp(26),dp(26),dp(26),dp(26)});head.setBackground(hg);head.setElevation(dp(6));
        LinearLayout hrow=hbox();LinearLayout ht=new LinearLayout(this);ht.setOrientation(LinearLayout.VERTICAL);
        ht.addView(tv("Muse 中心",28,UiTokens.ON_PRIMARY,true));
        headerSub=tv("",13,UiTokens.ON_HEADER_SOFT,false);headerSub.setSingleLine(true);headerSub.setEllipsize(TextUtils.TruncateAt.END);headerSub.setEllipsize(null);headerSub.setPadding(0,dp(4),dp(8),0);ht.addView(headerSub);updateHeaderSub();
        hrow.addView(ht,new LinearLayout.LayoutParams(0,-2,1));
        // 顶部只留账号看板快捷（与更多网格里同一页）；规则/深浅色只在底部唯一「更多」里，不再重复入口
        Button boardBtn=pill("账号看板",UiTokens.headerChip(dark),UiTokens.ON_PRIMARY);
        boardBtn.setOnClickListener(v->openBoard("board",null));
        boardBtn.setSingleLine(true);boardBtn.setPadding(dp(8),0,dp(8),0);boardBtn.setAutoSizeTextTypeUniformWithConfiguration(10,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);hrow.addView(boardBtn,new LinearLayout.LayoutParams(dp(108),dp(54)));
        head.addView(hrow);root.addView(head);
        scroll=new ScrollView(this);scroll.setFillViewport(false);
        LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(16),dp(4),dp(16),dp(20));
        body.setLayoutParams(new ScrollView.LayoutParams(-1,-2));scroll.addView(body);
        FrameLayout content=new FrameLayout(this);content.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        chatPage=new LinearLayout(this);chatPage.setOrientation(LinearLayout.VERTICAL);chatPage.setVisibility(View.GONE);
        chatPage.setBackground(decorBg());
        LinearLayout chHead=new LinearLayout(this);chHead.setOrientation(LinearLayout.VERTICAL);
        chHead.setPadding(dp(10),dp(6),dp(10),dp(6));
        GradientDrawable chg=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
            UiTokens.headerGradient(dark));
        chg.setCornerRadii(new float[]{0,0,0,0,dp(20),dp(20),dp(20),dp(20)});
        chHead.setBackground(chg);chHead.setElevation(dp(5));
        // 面包屑行（v2.9.33）：入口 › 会话 › 分区 + 自由交流独立开关 + 分类。
        // 自由交流是独立开关，不与分区选择混排高亮，状态以服务器为准。
        LinearLayout chTop=hbox();chTop.setGravity(Gravity.CENTER_VERTICAL);
        TextView chTitle=tv("聊天 › 总聊天 › 普通聊天",15,UiTokens.ON_PRIMARY,true);chatPageTitle=chTitle;
        chTitle.setGravity(Gravity.CENTER_VERTICAL);chTitle.setSingleLine(true);
        chTitle.setEllipsize(TextUtils.TruncateAt.END);
        chTitle.setAutoSizeTextTypeUniformWithConfiguration(11,14,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        chTop.addView(chTitle,new LinearLayout.LayoutParams(0,dp(36),1));
        freeChatBtn=pill(freeChat.label(),freeChat.bgColor(),UiTokens.ON_PRIMARY);
        freeChatBtn.setTextSize(UiTokens.textSize(12.5f));freeChatBtn.setSingleLine(true);
        freeChatBtn.setPadding(dp(6),0,dp(6),0);
        freeChatBtn.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        freeChatBtn.setContentDescription("全员自由交流独立开关");
        freeChatBtn.setOnClickListener(v->confirmFreeChatToggle());
        LinearLayout.LayoutParams freeTopLp=new LinearLayout.LayoutParams(dp(150),dp(36));
        freeTopLp.leftMargin=dp(6);chTop.addView(freeChatBtn,freeTopLp);
        Button chBoard=pill("分类",UiTokens.headerChip(dark),UiTokens.ON_PRIMARY);chatSessionsBtn=chBoard;
        chBoard.setTextSize(UiTokens.textSize(13f));chBoard.setSingleLine(true);chBoard.setPadding(dp(4),0,dp(4),0);
        chBoard.setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        chBoard.setOnClickListener(v->showPage("chatSessions"));
        LinearLayout.LayoutParams chBoardLp=new LinearLayout.LayoutParams(dp(56),dp(36));
        chBoardLp.leftMargin=dp(6);chTop.addView(chBoard,chBoardLp);
        chHead.addView(chTop,new LinearLayout.LayoutParams(-1,dp(36)));
        // 模式/分区合并一行（v2.9.33）：模式按钮 + 普通/讨论/总分工分区；
        // 总分工聊天页只此一个入口（模式弹窗不再重复设总分工）。
        LinearLayout partRow=hbox();
        chatModeBtn=pill(ChatMode.compactButtonText(chatMode),UiTokens.headerButtonBg(dark),UiTokens.headerButtonText(dark));
        chatModeBtn.setTextSize(UiTokens.textSize(13f));chatModeBtn.setSingleLine(true);
        chatModeBtn.setPadding(dp(4),0,dp(4),0);
        chatModeBtn.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        chatModeBtn.setContentDescription("打开聊天模式与状态选项");
        chatModeBtn.setOnClickListener(v->showChatPanel());
        chatPartNormalBtn=pill("普通聊天",UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);
        chatPartDiscussBtn=pill("讨论专区",UiTokens.headerChip(dark),UiTokens.ON_PRIMARY);
        chatPartTotalBtn=pill("⚑ 总分工",UiTokens.headerChip(dark),UiTokens.ON_PRIMARY);
        for(Button b:new Button[]{chatPartNormalBtn,chatPartDiscussBtn,chatPartTotalBtn}){
            b.setTextSize(UiTokens.textSize(13f));b.setSingleLine(true);b.setPadding(dp(4),0,dp(4),0);
            b.setAutoSizeTextTypeUniformWithConfiguration(10,12,1,android.util.TypedValue.COMPLEX_UNIT_SP);}
        chatPartNormalBtn.setContentDescription("查看普通聊天分区");
        chatPartDiscussBtn.setContentDescription("查看讨论专区");
        chatPartTotalBtn.setContentDescription("进入总分工专属会话");
        chatPartNormalBtn.setOnClickListener(v->selectChatPartition(ChatMode.PARTITION_NORMAL));
        chatPartDiscussBtn.setOnClickListener(v->selectChatPartition(ChatMode.PARTITION_DISCUSSION));
        chatPartTotalBtn.setOnClickListener(v->selectChatPartition(ChatMode.PARTITION_TOTAL_DIVISION));
        partRow.addView(chatModeBtn,new LinearLayout.LayoutParams(dp(104),dp(36)));
        LinearLayout.LayoutParams normalLp=new LinearLayout.LayoutParams(0,dp(36),1);normalLp.leftMargin=dp(6);
        partRow.addView(chatPartNormalBtn,normalLp);
        LinearLayout.LayoutParams partLp=new LinearLayout.LayoutParams(0,dp(36),1);partLp.leftMargin=dp(6);
        partRow.addView(chatPartDiscussBtn,partLp);
        LinearLayout.LayoutParams totalLp=new LinearLayout.LayoutParams(0,dp(36),1);totalLp.leftMargin=dp(6);
        partRow.addView(chatPartTotalBtn,totalLp);
        sigFreeChat="";renderFreeChat();
        LinearLayout.LayoutParams partRowLp=new LinearLayout.LayoutParams(-1,dp(36));partRowLp.topMargin=dp(6);
        chHead.addView(partRow,partRowLp);
        // 聊天分类条：总聊天置顶，项目各自切换，内容/草稿按会话保留不串话
        chatScopeScroll=new HorizontalScrollView(this);
        chatScopeScroll.setHorizontalScrollBarEnabled(false);
        chatScopeRow=new LinearLayout(this);chatScopeRow.setOrientation(LinearLayout.HORIZONTAL);
        chatScopeRow.setGravity(Gravity.CENTER_VERTICAL);
        chatScopeScroll.addView(chatScopeRow,new HorizontalScrollView.LayoutParams(-2,-1));
        LinearLayout.LayoutParams scopeLp=new LinearLayout.LayoutParams(-1,dp(36));scopeLp.topMargin=dp(6);
        chHead.addView(chatScopeScroll,scopeLp);
        sigChatScope="";renderChatScopeChips();
        // 本组成员条：每组都有谁一眼看清，点开看名字/角色/在线状态；跨组不混
        groupMemberBar=tv("",11.5f,UiTokens.ON_HEADER_SOFT,true);
        groupMemberBar.setSingleLine(true);groupMemberBar.setEllipsize(TextUtils.TruncateAt.END);
        groupMemberBar.setPadding(dp(10),dp(4),dp(10),dp(4));
        groupMemberBar.setBackground(bg(UiTokens.headerChip(dark),16,0));
        groupMemberBar.setContentDescription("查看本组成员");
        groupMemberBar.setOnClickListener(v->showGroupMembers());
        LinearLayout.LayoutParams gmLp=new LinearLayout.LayoutParams(-1,dp(30));gmLp.topMargin=dp(6);
        chHead.addView(groupMemberBar,gmLp);updateGroupMemberBar();
        // 老板状态条：一眼看谁收到/谁在讨论/进度/卡点/最终结果/待拍板
        bossStatusBar=tv("",11,UiTokens.ON_HEADER_SOFT,true);
        bossStatusBar.setSingleLine(false);bossStatusBar.setMaxLines(2);bossStatusBar.setEllipsize(null);
        bossStatusBar.setPadding(dp(10),dp(4),dp(10),dp(4));
        bossStatusBar.setBackground(bg(UiTokens.headerChip(dark),16,0));
        LinearLayout.LayoutParams bossLp=new LinearLayout.LayoutParams(-1,dp(40));bossLp.topMargin=dp(6);
        chHead.addView(bossStatusBar,bossLp);
        // 讨论区专属操作：开始/停止/批准/进度卡点，按钮清楚不藏弹窗
        discussActionRow=hbox();discussActionRow.setVisibility(View.GONE);
        Button dStart=pill("开始",UiTokens.AMBER,UiTokens.PRIMARY_DARK);
        Button dStop=pill("停止",UiTokens.DANGER,UiTokens.ON_PRIMARY);
        Button dApprove=pill("批准",UiTokens.SUCCESS,UiTokens.ON_PRIMARY);
        Button dProgress=pill("进度",UiTokens.HEADER_BUTTON_BG,UiTokens.PRIMARY_DARK);
        dStart.setOnClickListener(v->showDiscuss());
        dStop.setOnClickListener(v->confirmStopAll());
        dApprove.setOnClickListener(v->confirmApprove());
        dProgress.setOnClickListener(v->showPage("report"));
        Button[] dBtns={dStart,dStop,dApprove,dProgress};
        for(int i=0;i<dBtns.length;i++){
            dBtns[i].setTextSize(UiTokens.textSize(13f));dBtns[i].setSingleLine(true);dBtns[i].setPadding(dp(4),0,dp(4),0);
            dBtns[i].setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(0,dp(36),1);
            if(i>0)dlp.leftMargin=dp(8);
            discussActionRow.addView(dBtns[i],dlp);
        }
        LinearLayout.LayoutParams dRowLp=new LinearLayout.LayoutParams(-1,dp(36));dRowLp.topMargin=dp(6);
        chHead.addView(discussActionRow,dRowLp);
        updateChatPartitionUi();updateDiscussChrome();updateBossStatus();
        LinearLayout.LayoutParams chHeadLp=new LinearLayout.LayoutParams(-1,-2);chHeadLp.bottomMargin=dp(4);chatPage.addView(chHead,chHeadLp);
        chatSelBar=hbox();chatSelBar.setPadding(dp(16),0,dp(16),dp(6));chatSelBar.setVisibility(View.GONE);
        chatSelInfo=tv("已选 0 条",14,VIOLET,true);
        chatSelBar.addView(chatSelInfo,new LinearLayout.LayoutParams(0,dp(54),1));
        Button selAllB=pill("全选",INPUT,TEXT);selAllB.setOnClickListener(v->{chatSelected.clear();
            for(int i=0;i<messages.length();i++){JSONObject mm=messages.optJSONObject(i);if(mm!=null)chatSelected.add(mm.optLong("id"));}
            updateChatSelBar();renderChatFull();});
        Button selDelB=pill("删除所选",UiTokens.DANGER,UiTokens.ON_PRIMARY);selDelB.setOnClickListener(v->confirmDeleteSelected());
        Button selCancelB=pill("取消",INPUT,TEXT);selCancelB.setOnClickListener(v->exitChatSelect());
        chatSelBar.addView(selAllB,new LinearLayout.LayoutParams(dp(68),dp(54)));
        LinearLayout.LayoutParams sdl=new LinearLayout.LayoutParams(dp(92),dp(54));sdl.leftMargin=dp(8);chatSelBar.addView(selDelB,sdl);
        LinearLayout.LayoutParams scl=new LinearLayout.LayoutParams(dp(68),dp(54));scl.leftMargin=dp(8);chatSelBar.addView(selCancelB,scl);
        chatPage.addView(chatSelBar);
        chatSearchRow=new LinearLayout(this);chatSearchRow.setOrientation(LinearLayout.HORIZONTAL); chatSearchRow.setBaselineAligned(false);
        chatSearchRow.setPadding(dp(16),0,dp(16),dp(6));chatSearchRow.setVisibility(View.GONE);
        chatSearch=new EditText(this);chatSearch.setHint("搜索聊天记录…");chatSearch.setSingleLine(true);
        chatSearch.setTextColor(TEXT);chatSearch.setHintTextColor(SUB);
        chatSearch.setPadding(dp(14),0,dp(14),0);chatSearch.setBackground(bg(INPUT,16,LINE));chatSearch.setGravity(Gravity.CENTER_VERTICAL);
        chatSearch.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence a,int b,int c,int d){}
            public void onTextChanged(CharSequence a,int b,int c,int d){chatQuery=a.toString().trim();
                if(chatSearchDebounce!=null)handler.removeCallbacks(chatSearchDebounce);
                chatSearchDebounce=()->renderChatFull();
                handler.postDelayed(chatSearchDebounce,200);}
            public void afterTextChanged(Editable a){}});
        chatSearchRow.addView(chatSearch,new LinearLayout.LayoutParams(-1,dp(54)));
        chatPage.addView(chatSearchRow);
        chatScroll=new ScrollView(this);chatScroll.setFillViewport(false);
        chatBoxFull=new LinearLayout(this);chatBoxFull.setOrientation(LinearLayout.VERTICAL);
        chatBoxFull.setPadding(dp(16),dp(12),dp(16),dp(12));chatBoxFull.setLayoutParams(new ScrollView.LayoutParams(-1,-2));
        chatScroll.addView(chatBoxFull);
        chatScroll.setOnScrollChangeListener((v,x,y,ox,oy)->{
            View child=chatScroll.getChildAt(0);
            chatNearBottom=child==null||y+chatScroll.getHeight()>=child.getHeight()-dp(80);
            checkVisibleMediaLoads();});
        chatPage.addView(chatScroll,new LinearLayout.LayoutParams(-1,0,1));
        // 发送目标条（v2.9.33）：输入框上方明示发送会话/分区/模式/回复对象，只展示不改发送。
        sendTargetBar=tv("",11.5f,SUB,true);
        sendTargetBar.setSingleLine(true);sendTargetBar.setEllipsize(TextUtils.TruncateAt.END);
        sendTargetBar.setPadding(dp(14),dp(2),dp(14),dp(0));
        chatPage.addView(sendTargetBar,new LinearLayout.LayoutParams(-1,dp(20)));
        LinearLayout bar=hbox();bar.setPadding(dp(8),dp(8),dp(8),dp(8));
        bar.setBackground(bg(UiTokens.inputBarSurface(dark),24,LINE));bar.setElevation(dp(8));
        Button plus=pill("＋",INPUT,VIOLET);plus.setTextSize(UiTokens.textSize(18f));
        plus.setOnClickListener(v->new AlertDialog.Builder(this,dlgTheme()).setTitle("添加")
            .setItems(new String[]{"@ 提醒谁","发文件","表情 / 常用语"},(d,w)->{
                if(w==0)showAtPicker();else if(w==1)pickFile();else showEmoji();}).show());
        bar.addView(plus,new LinearLayout.LayoutParams(dp(44),dp(48)));
        chatInput=new EditText(this);chatInput.setHint("");chatInput.setText(chatDraft);
        chatInput.setTextColor(TEXT);chatInput.setHintTextColor(SUB);chatInput.setMaxLines(3);
        chatInput.setPadding(dp(12),dp(8),dp(12),dp(8));chatInput.setBackground(bg(INPUT,24,LINE));chatInput.setMinHeight(dp(48));chatInput.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams cil=new LinearLayout.LayoutParams(0,-2,1);cil.leftMargin=dp(8);bar.addView(chatInput,cil);
        Button csend=pill("发送",VIOLET,UiTokens.ON_PRIMARY);
        csend.setOnClickListener(v->{String t=chatInput.getText().toString().trim();
            if(!t.isEmpty()){final int sentSessionId=chatSessionId;
                chatInput.setText("");chatDraft="";saveChatDraftFor(sentSessionId);
                boolean starts=ChatMode.startsDiscussion(chatMode,t,discussionStarted);
                String out=ChatMode.outgoingMessage(chatMode,t,discussionStarted);
                if(starts)discussionStarted=true;
                sendGroupChat(out,sentSessionId,chatMode,
                    ()->{if(starts)discussionStarted=false;restoreChatDraft(t,sentSessionId);});
                if(starts){localDiscussionActive=true;showPage("discuss");}
                scrollChatBottom();}});
        Button cvoice=pill("🎤语音",INPUT,VIOLET);cvoice.setTextSize(UiTokens.textSize(12f));cvoice.setSingleLine(true);cvoice.setPadding(dp(2),0,dp(2),0);
        cvoice.setContentDescription("语音识别并直接发送");
        cvoice.setOnClickListener(v->startVoiceSend());
        LinearLayout.LayoutParams cvl=new LinearLayout.LayoutParams(dp(62),dp(48));cvl.leftMargin=dp(6);bar.addView(cvoice,cvl);
        LinearLayout.LayoutParams csl=new LinearLayout.LayoutParams(dp(64),dp(48));csl.leftMargin=dp(6);bar.addView(csend,csl);
        LinearLayout.LayoutParams barLp=new LinearLayout.LayoutParams(-1,-2);
        barLp.setMargins(dp(10),dp(2),dp(10),dp(10));chatPage.addView(bar,barLp);
        content.addView(chatPage,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout[] outBox=new LinearLayout[1];
        splitPage=pageShell("项目拆分","交给凤雏（项目经理）拆分安排 · 进度只看这一页","＋ 新建拆分",()->showSplit(),outBox,"more");splitBody=outBox[0];
        content.addView(splitPage,new FrameLayout.LayoutParams(-1,-1));
        projectTaskPage=pageShell("项目任务模式","拆分→执行→测试→整改→复测→助理验收 · 不能跳过潘凤","＋ 新建项目",()->showSplit(true),outBox,"more");projectTaskBody=outBox[0];
        content.addView(projectTaskPage,new FrameLayout.LayoutParams(-1,-1));
        performancePage=pageShell("绩效","上级评下级 · 懈怠先协助整改 · 未改逐级上报","＋ 录入评分",()->showPerformanceForm(-1),outBox,"more");performanceBody=outBox[0];
        content.addView(performancePage,new FrameLayout.LayoutParams(-1,-1));
        chiefSplitPage=pageShell(ChiefSplitFlow.TITLE,ChiefSplitFlow.PAGE_SUB,"刷新",()->fetchChiefSplits(true),outBox,"more");chiefSplitBody=outBox[0];
        buildChiefSplitPage(chiefSplitBody);
        content.addView(chiefSplitPage,new FrameLayout.LayoutParams(-1,-1));
        taskPage=pageShell("任务","派单与执行进度","＋ 新建任务",()->createSession("task",true),outBox);taskBody=outBox[0];
        content.addView(taskPage,new FrameLayout.LayoutParams(-1,-1));
        chatSessPage=pageShell("聊天分类","总聊天置顶 · 项目各自独立不串话","＋ 新建项目",()->showCreateProject(),outBox,"chat");chatSessBody=outBox[0];
        content.addView(chatSessPage,new FrameLayout.LayoutParams(-1,-1));
        taskSessPage=pageShell("历史任务","以前的任务组都在这里，点开查看","＋ 新建任务",()->createSession("task",true),outBox,"tasks");taskSessBody=outBox[0];
        content.addView(taskSessPage,new FrameLayout.LayoutParams(-1,-1));
        filePage=pageShell("文件","项目成员共享可见 · 不外泄令牌密码隐私",null,null,outBox,"more");fileBody=outBox[0];
        content.addView(filePage,new FrameLayout.LayoutParams(-1,-1));
        memPage=pageShell("群记忆","成员共同记住的事",null,null,outBox,"more");memBody=outBox[0];
        content.addView(memPage,new FrameLayout.LayoutParams(-1,-1));
        memberPage=pageShell("新增成员","一键生成令牌 · 复制配置发给新成员",null,null,outBox,"more");memberBody=outBox[0];
        buildMemberPage(memberBody);
        content.addView(memberPage,new FrameLayout.LayoutParams(-1,-1));
        rulesPage=pageShell("规则","查看现有规则 · 新增后一键上传下发全体","刷新",()->fetchRules(),outBox,"more");rulesBody=outBox[0];
        buildRulesPage(rulesBody);
        content.addView(rulesPage,new FrameLayout.LayoutParams(-1,-1));
        memberManagePage=pageShell("成员","选发送对象 · 老板点名优先 · 在线状态","＋ 新增",()->showPage("member"),outBox);memberManageBody=outBox[0];
        content.addView(memberManagePage,new FrameLayout.LayoutParams(-1,-1));
        commandPage=pageShell("老板指令","快捷指令只发已选成员；项目需求交凤雏拆分",null,null,outBox);commandBody=outBox[0];
        content.addView(commandPage,new FrameLayout.LayoutParams(-1,-1));
        localPage=pageShell("本地群聊（叠号）","账号都在本机 · 与服务器群聊分开",null,null,outBox,"more");localBody=outBox[0];
        buildLocalPage(localBody);if(localBottom!=null)localPage.addView(localBottom);
        content.addView(localPage,new FrameLayout.LayoutParams(-1,-1));
        serverPage=pageShell("电脑服务器","只用电脑服务器 · 请求/在线/健康/数据量",null,null,outBox,"more");serverBody=outBox[0];
        buildServerPage(serverBody);
        content.addView(serverPage,new FrameLayout.LayoutParams(-1,-1));
        buildReportPage();
        content.addView(reportPage,new FrameLayout.LayoutParams(-1,-1));
        sharedPage=pageShell(SharedArea.LABEL,"项目 · 源码/作品文件 · 谁在操作 · 成员在线","刷新",()->fetchShared(true),outBox);
        sharedBody=outBox[0];
        sharedScroll=(ScrollView)sharedPage.getChildAt(1);
        buildSharedPage(sharedBody);
        content.addView(sharedPage,new FrameLayout.LayoutParams(-1,-1));
        morePage=pageShell("更多","每个功能单独一页",null,null,outBox);moreBody=outBox[0];
        buildMorePage(moreBody);
        content.addView(morePage,new FrameLayout.LayoutParams(-1,-1));
        root.addView(content,new LinearLayout.LayoutParams(-1,0,1));
        // Muse大厦动态状态图：中心页顶部，楼层工位与成员真实状态联动，点工位看详情
        buildingView=new BuildingStatusView(this);
        buildingView.setOnSeatClick(this::showBuildingSeat);
        LinearLayout.LayoutParams buildingLp=new LinearLayout.LayoutParams(-1,-2);
        buildingLp.bottomMargin=dp(6);body.addView(buildingView,buildingLp);
        LinearLayout buildingHint=hbox();buildingHint.setGravity(Gravity.CENTER_VERTICAL);
        TextView bhText=tv("点工位看状态 · 忙碌暖光打字 · 在线绿点 · 离线暗屋",12,SUB,false);
        buildingHint.addView(bhText,new LinearLayout.LayoutParams(0,-2,1));
        Button bhBtn=pill("成员页",INPUT,TEXT);bhBtn.setTextSize(UiTokens.textSize(12.5f));
        bhBtn.setOnClickListener(v->showPage("members"));
        buildingHint.addView(bhBtn,new LinearLayout.LayoutParams(dp(76),dp(40)));
        LinearLayout.LayoutParams bhLp=new LinearLayout.LayoutParams(-1,-2);bhLp.bottomMargin=dp(12);
        body.addView(buildingHint,bhLp);
        updateBuilding();
        // token card
        LinearLayout tc=card();tokenCard=tc;if(!token.isEmpty())tc.setVisibility(View.GONE);
        tc.addView(ct("群主令牌"));
        tokenStatusView=tv(maskedToken(token)+" · 只存本机，整段配置文字粘贴也能自动识别令牌",12.5f,SUB,false);
        tokenStatusView.setPadding(0,0,0,dp(10));tc.addView(tokenStatusView);
        EditText tok=tokenField(token);
        tc.addView(tok,new LinearLayout.LayoutParams(-1,dp(56)));
        LinearLayout tr0=hbox();LinearLayout.LayoutParams tr0lp=new LinearLayout.LayoutParams(-1,-2);tr0lp.topMargin=dp(8);
        Button eye=pill("显示",INPUT,TEXT);eye.setOnClickListener(v->toggleTokenVisible(tok,eye));
        Button paste=pill("从剪贴板粘贴",INPUT,TEXT);
        paste.setOnClickListener(v->{
            android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            CharSequence cs=cm!=null&&cm.hasPrimaryClip()&&cm.getPrimaryClip().getItemCount()>0
                ?cm.getPrimaryClip().getItemAt(0).coerceToText(this):null;
            String t=cleanTokenInput(cs==null?"":cs.toString());
            if(t.isEmpty())toast("剪贴板里没有令牌");
            else{tok.setText(t);tok.setSelection(t.length());toast("已识别并填入令牌");}});
        Button clearTok=pill("清除",INPUT,TEXT);clearTok.setOnClickListener(v->tok.setText(""));
        tr0.addView(eye,new LinearLayout.LayoutParams(0,dp(50),1));
        LinearLayout.LayoutParams pp2=new LinearLayout.LayoutParams(0,dp(50),1.5f);pp2.leftMargin=dp(8);tr0.addView(paste,pp2);
        LinearLayout.LayoutParams pp3=new LinearLayout.LayoutParams(0,dp(50),1);pp3.leftMargin=dp(8);tr0.addView(clearTok,pp3);
        tc.addView(tr0,tr0lp);
        LinearLayout tr=hbox();LinearLayout.LayoutParams trlp=new LinearLayout.LayoutParams(-1,-2);trlp.topMargin=dp(8);
        Button save=pill("保存并验证连接",VIOLET,UiTokens.ON_PRIMARY);
        save.setOnClickListener(v->saveTokenAndTest(tok.getText().toString(),null));
        tr.addView(save,new LinearLayout.LayoutParams(-1,dp(54)));
        tc.addView(tr,trlp);body.addView(tc);
        LinearLayout conn=card();conn.addView(ct("电脑服务状态"));
        centerPcStatusView=new PcServerStatusView(this,dark,true);
        conn.addView(centerPcStatusView,new LinearLayout.LayoutParams(-1,dp(104)));
        centerPcStatusText=tv("正在检测电脑服务器…",14,SUB,true);
        centerPcStatusText.setGravity(Gravity.CENTER);centerPcStatusText.setMinHeight(dp(44));
        conn.addView(centerPcStatusText,new LinearLayout.LayoutParams(-1,-2));
        connectionStatus=tv(token.isEmpty()?"未填群主令牌":"电脑服务器 · 连接中…",12.5f,SUB,false);
        connectionStatus.setGravity(Gravity.CENTER);conn.addView(connectionStatus);
        LinearLayout connBtns=hbox();
        Button serverBtn=pill("电脑服务器",INPUT,TEXT);serverBtn.setOnClickListener(v->showPage("server"));
        Button pcRefreshBtn=pill("刷新状态",VIOLET,UiTokens.ON_PRIMARY);pcRefreshBtn.setOnClickListener(v->fetchPcStatus(true));
        connBtns.addView(serverBtn,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams pcRefLp=new LinearLayout.LayoutParams(0,dp(54),1);pcRefLp.leftMargin=dp(8);
        connBtns.addView(pcRefreshBtn,pcRefLp);
        LinearLayout.LayoutParams sbLp=new LinearLayout.LayoutParams(-1,-2);sbLp.topMargin=dp(10);
        conn.addView(connBtns,sbLp);
        body.addView(conn);
        overviewBox=new LinearLayout(this);overviewBox.setOrientation(LinearLayout.VERTICAL);overviewBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));body.addView(overviewBox);
        LinearLayout entry=card();entry.addView(ct("去哪一页"));
        String[][] entries={{"👥 成员","选人 · 状态 · 唤醒","members"},{"⚡ 老板指令","点名优先 · 快捷指令","command"},
            {"💬 服务器群聊","常开 · 规则 · 任务","chat"},{"◈ 项目任务模式","拆分→测试→验收 · 不跳潘凤","projectTasks"}};
        for(int r=0;r<2;r++){LinearLayout row=hbox();
            for(int col=0;col<2;col++){String[] e=entries[r*2+col];
                LinearLayout tile=new LinearLayout(this);tile.setOrientation(LinearLayout.VERTICAL);
                tile.setPadding(dp(14),dp(12),dp(14),dp(12));
                tile.setBackground(new RippleDrawable(ColorStateList.valueOf(dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),bg(INPUT,16,LINE),bg(UiTokens.MASK,16,0)));
                tile.addView(tv(e[0],16,TEXT,true));tile.addView(tv(e[1],12,SUB,false));
                pressFx(tile);final String dest=e[2];
                tile.setOnClickListener(v->showPage(dest));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(78),1);
                lp.setMargins(col==0?0:dp(8),r==0?0:dp(8),0,0);row.addView(tile,lp);}
            entry.addView(row);}
        body.addView(entry);
        // members
        LinearLayout mc=card();mc.addView(ct("成员（点选发送对象，老板点名优先）"));
        commandTarget=tv("老板点名："+recipientText(),14,VIOLET,true);commandTarget.setPadding(0,0,0,dp(8));mc.addView(commandTarget);
        LinearLayout mr2=hbox();
        presenceWakeAllBtn=pill("⚡ 一键唤醒全部",UiTokens.TEAL_DARK,UiTokens.ON_PRIMARY);
        presenceWakeAllBtn.setTextSize(UiTokens.textSize(15f));
        presenceWakeAllBtn.setOnClickListener(v->confirmPresenceControl(PresenceControl.WAKE_ALL,null));
        presenceOfflineAllBtn=pill("⏻ 一键离线全部",UiTokens.DANGER,UiTokens.ON_PRIMARY);
        presenceOfflineAllBtn.setTextSize(UiTokens.textSize(15f));
        presenceOfflineAllBtn.setOnClickListener(v->confirmPresenceControl(PresenceControl.OFFLINE_ALL,null));
        mr2.addView(presenceWakeAllBtn,new LinearLayout.LayoutParams(0,dp(58),1));
        LinearLayout.LayoutParams m3=new LinearLayout.LayoutParams(0,dp(58),1);m3.leftMargin=dp(8);mr2.addView(presenceOfflineAllBtn,m3);
        LinearLayout.LayoutParams mr2lp=new LinearLayout.LayoutParams(-1,-2);mr2lp.topMargin=dp(8);mc.addView(mr2,mr2lp);
        presenceStatusView=tv(isPcMode()?"电脑服务器在线控制：唤醒/离线只作用五名外部成员，老板与 Jarvis 助理受保护"
            :"电脑服务器在线控制：一键唤醒/离线",12.5f,SUB,true);
        presenceStatusView.setPadding(0,dp(8),0,0);presenceStatusView.setMinHeight(dp(36));
        mc.addView(presenceStatusView);
        Button restart=pill("一键重启（发送重启指令）",INPUT,TEXT);restart.setOnClickListener(v->confirmRestart(null));
        LinearLayout.LayoutParams restartLp=new LinearLayout.LayoutParams(-1,dp(50));restartLp.topMargin=dp(4);mc.addView(restart,restartLp);
        applyPresenceBusy();
        EditText mq=new EditText(this);mq.setHint("搜索成员…");mq.setSingleLine(true);mq.setText(memberQuery);
        mq.setTextColor(TEXT);mq.setHintTextColor(SUB);mq.setPadding(dp(14),0,dp(14),0);mq.setBackground(bg(INPUT,16,LINE));mq.setGravity(Gravity.CENTER_VERTICAL);
        mq.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence a,int b,int c,int d){}
            public void onTextChanged(CharSequence a,int b,int c,int d){memberQuery=a.toString().trim();
                if(memberSearchDebounce!=null)handler.removeCallbacks(memberSearchDebounce);
                memberSearchDebounce=()->{sigMembers="";renderMembers();};
                handler.postDelayed(memberSearchDebounce,150);}
            public void afterTextChanged(Editable a){}});
        LinearLayout.LayoutParams mql=new LinearLayout.LayoutParams(-1,dp(54));mql.bottomMargin=dp(8);mc.addView(mq,mql);
        LinearLayout mr=hbox();
        Button all=pill("全选",selectAll?VIOLET:INPUT,selectAll?UiTokens.ON_PRIMARY:TEXT);
        all.setOnClickListener(v->{selectAll=true;selected.clear();sigMembers="";renderMembers();toast("已选全部");});
        Button clear=pill("清空",INPUT,TEXT);clear.setOnClickListener(v->{selectAll=false;selected.clear();sigMembers="";renderMembers();toast("已清空选择");});
        mr.addView(all,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams m2=new LinearLayout.LayoutParams(0,dp(54),1);m2.leftMargin=dp(8);mr.addView(clear,m2);mc.addView(mr);
        opLogView=tv(opLog.isEmpty()?"操作记录：暂无":"操作记录\n"+String.join("\n",opLog),12.5f,SUB,false);
        opLogView.setPadding(0,dp(10),0,0);mc.addView(opLogView);
        memberBox=new LinearLayout(this);memberBox.setOrientation(LinearLayout.VERTICAL);memberBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));mc.addView(memberBox);memberManageBody.addView(mc);
        // merged command area, frequency sorted
        LinearLayout dc=card();dc.addView(ct("老板指令（点名优先）"));
        String[][] row1={{"项目进度","@凤雏 汇报项目进度、节点、卡点和下一步。"},{"检查在线","检查自己是否持久连接在线，回复确认。"}};
        LinearLayout dr=hbox();
        for(int i=0;i<row1.length;i++){final String[] q=row1[i];Button b=pill(q[0],INPUT,TEXT);b.setOnClickListener(v->sendChat(q[1],false));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(54),1);if(i>0)lp.leftMargin=dp(8);dr.addView(b,lp);}
        Button split=pill("验收汇总",VIOLET,UiTokens.ON_PRIMARY);split.setOnClickListener(v->sendChatRaw("@"+assistantName()+" 验收项目并汇总结果，有问题督促整改后复验。"));
        LinearLayout.LayoutParams d3=new LinearLayout.LayoutParams(0,dp(54),1);d3.leftMargin=dp(8);dr.addView(split,d3);dc.addView(dr);
        LinearLayout dr2=hbox();
        Button work=pill("技术问题",INPUT,TEXT);work.setOnClickListener(v->sendChatRaw("@卧龙 处理技术问题，带颜良、文丑一起解决并汇报。"));
        Button memR=pill("测试检验",INPUT,TEXT);memR.setOnClickListener(v->sendChatRaw("@潘凤 测试检验成品：你直属凤雏和助理、不归技术部管，测试结论报凤雏和助理，问题清单发技术部整改，整改后复测，复测结论先报凤雏+助理，两人同时同意才报老板，任一不同意退回整改/复测写原因；技术部不能干预你的结论。"));
        Button sched=pill("定时",INPUT,TEXT);sched.setOnClickListener(v->showSchedule());
        dr2.addView(work,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams d4=new LinearLayout.LayoutParams(0,dp(54),1);d4.leftMargin=dp(8);dr2.addView(memR,d4);
        LinearLayout.LayoutParams d5=new LinearLayout.LayoutParams(0,dp(54),1);d5.leftMargin=dp(8);dr2.addView(sched,d5);
        LinearLayout.LayoutParams dr2lp=new LinearLayout.LayoutParams(-1,-2);dr2lp.topMargin=dp(8);dc.addView(dr2,dr2lp);
        LinearLayout dr3=hbox();
        Button vote=pill("投票",INPUT,TEXT);vote.setOnClickListener(v->showVote());
        Button notice=pill("群公告",INPUT,TEXT);notice.setOnClickListener(v->showNotice());
        Button daily=pill("日报",INPUT,TEXT);daily.setOnClickListener(v->sendChat("每日汇报：每人汇报今日完成/进行中/卡点/明日计划。",true));
        dr3.addView(vote,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams d6=new LinearLayout.LayoutParams(0,dp(54),1);d6.leftMargin=dp(8);dr3.addView(notice,d6);
        LinearLayout.LayoutParams d7=new LinearLayout.LayoutParams(0,dp(54),1);d7.leftMargin=dp(8);dr3.addView(daily,d7);
        LinearLayout.LayoutParams dr3lp=new LinearLayout.LayoutParams(-1,-2);dr3lp.topMargin=dp(8);dc.addView(dr3,dr3lp);
        LinearLayout dr4=hbox();
        Button urgent=pill("紧急",UiTokens.DANGER,UiTokens.ON_PRIMARY);urgent.setOnClickListener(v->confirmEmergency());
        Switch mute=new Switch(this);mute.setText("通知");mute.setTextColor(TEXT);mute.setTextSize(UiTokens.textSize(13f));
        mute.setChecked(!prefs().getBoolean("center_mute",false));
        mute.setOnCheckedChangeListener((b,checked)->{prefs().edit().putBoolean("center_mute",!checked).apply();toast(checked?"通知已开":"通知已静音");});
        dr4.addView(urgent,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams d8=new LinearLayout.LayoutParams(0,dp(54),1);d8.leftMargin=dp(8);dr4.addView(mute,d8);
        LinearLayout.LayoutParams dr4lp=new LinearLayout.LayoutParams(-1,-2);dr4lp.topMargin=dp(8);dc.addView(dr4,dr4lp);
        TextView splitHint=tv("拆分进度在「项目拆分」页单独看，中心页不再拉长。",12.5f,SUB,false);
        splitHint.setPadding(0,dp(10),0,0);dc.addView(splitHint);
        splitBox=new LinearLayout(this);splitBox.setOrientation(LinearLayout.VERTICAL);splitBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        splitBody.addView(splitBox);
        projectTaskBox=new LinearLayout(this);projectTaskBox.setOrientation(LinearLayout.VERTICAL);projectTaskBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        projectTaskBody.addView(projectTaskBox);
        commandBody.addView(dc);
        // search + export
        LinearLayout sc=card();
        searchIn=new EditText(this);searchIn.setHint("搜索聊天…");searchIn.setTextColor(TEXT);searchIn.setHintTextColor(SUB);searchIn.setSingleLine(true);
        searchIn.setPadding(dp(14),0,dp(14),0);searchIn.setBackground(bg(INPUT,16,LINE));searchIn.setGravity(Gravity.CENTER_VERTICAL);
        searchIn.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            public void onTextChanged(CharSequence s,int a,int b,int c){query=s.toString().trim();renderChatFull();}
            public void afterTextChanged(Editable s){}});
        sc.addView(searchIn,new LinearLayout.LayoutParams(-1,dp(54)));
        LinearLayout er=hbox();
        Button expC=pill("导出聊天",INPUT,TEXT);expC.setOnClickListener(v->exportText("聊天记录",chatText()));
        Button expM=pill("导出记忆",INPUT,TEXT);expM.setOnClickListener(v->exportText("群记忆",memText()));
        Button ref=pill("刷新",INPUT,TEXT);ref.setOnClickListener(v->refreshAll());
        er.addView(expC,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams e2=new LinearLayout.LayoutParams(0,dp(54),1);e2.leftMargin=dp(8);er.addView(expM,e2);
        LinearLayout.LayoutParams e3=new LinearLayout.LayoutParams(0,dp(54),1);e3.leftMargin=dp(8);er.addView(ref,e3);
        sc.addView(er);/* 搜索在聊天页、导出在更多，中心页不堆 */
        chatCard=card();LinearLayout chc=chatCard;chc.addView(ct("群聊（成员之间点名交互都在这里）"));
        chatBox=new LinearLayout(this);chatBox.setOrientation(LinearLayout.VERTICAL);chatBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));chc.addView(chatBox);/* 群聊只在聊天页 */
        fileCard=card();LinearLayout fc=fileCard;fc.addView(ct("文件列表"));
        fileBox=new LinearLayout(this);fileBox.setOrientation(LinearLayout.VERTICAL);fileBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));fc.addView(fileBox);fileBody.addView(fc);
        LinearLayout tsBar=new LinearLayout(this);tsBar.setOrientation(LinearLayout.VERTICAL);
        tsBar.setPadding(dp(14),dp(12),dp(14),dp(12));tsBar.setBackground(bg(CARD,20,LINE));tsBar.setElevation(dp(3));
        LinearLayout.LayoutParams tsLp=new LinearLayout.LayoutParams(-1,-2);tsLp.bottomMargin=dp(12);tsBar.setLayoutParams(tsLp);
        taskSessTitle=tv(sessionTitle("task",taskSessionId),16,TEXT,true);taskSessTitle.setSingleLine(true);
        tsBar.addView(taskSessTitle);
        LinearLayout tsBtns=hbox();LinearLayout.LayoutParams tsBtnLp=new LinearLayout.LayoutParams(-1,-2);tsBtnLp.topMargin=dp(10);
        Button tsHist=pill("历史任务",INPUT,TEXT);tsHist.setOnClickListener(v->showPage("taskSessions"));
        Button tsNew=pill("＋ 新建任务",VIOLET,UiTokens.ON_PRIMARY);tsNew.setOnClickListener(v->createSession("task",true));
        Button tsAdd=pill("派任务",UiTokens.TEAL,UiTokens.ON_PRIMARY);tsAdd.setOnClickListener(v->showTaskForm());
        tsBtns.addView(tsHist,new LinearLayout.LayoutParams(0,dp(50),1));
        LinearLayout.LayoutParams tb1=new LinearLayout.LayoutParams(0,dp(50),1);tb1.leftMargin=dp(8);tsBtns.addView(tsNew,tb1);
        LinearLayout.LayoutParams tb2=new LinearLayout.LayoutParams(0,dp(50),0.8f);tb2.leftMargin=dp(8);tsBtns.addView(tsAdd,tb2);
        tsBar.addView(tsBtns,tsBtnLp);taskBody.addView(tsBar);
        taskCard=card();LinearLayout tc2=taskCard;tc2.addView(ct("任务"));
        taskBox=new LinearLayout(this);taskBox.setOrientation(LinearLayout.VERTICAL);taskBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));tc2.addView(taskBox);taskBody.addView(tc2);
        memCard=card();LinearLayout memc=memCard;memc.addView(ct("群记忆"));
        memBox=new LinearLayout(this);memBox.setOrientation(LinearLayout.VERTICAL);memBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));memc.addView(memBox);memBody.addView(memc);
        // sticky command input above bottom nav
        stickyBar=new LinearLayout(this);stickyBar.setOrientation(LinearLayout.VERTICAL);
        stickyBar.setPadding(dp(10),dp(6),dp(10),dp(8));stickyBar.setBackground(bg(UiTokens.inputBarSurface(dark),0,LINE));stickyBar.setElevation(dp(9));
        stickyRecipient=tv("接收人：全部成员",12.5f,VIOLET,true);stickyBar.addView(stickyRecipient);
        LinearLayout sr=hbox();
        input=new EditText(this);input.setHint("");input.setText(commandDraft);input.setTextColor(TEXT);input.setHintTextColor(SUB);input.setMaxLines(3);
        input.setPadding(dp(14),dp(8),dp(14),dp(8));input.setBackground(bg(INPUT,16,LINE));input.setMinHeight(dp(54));input.setGravity(Gravity.CENTER_VERTICAL);
        sr.addView(input,new LinearLayout.LayoutParams(0,-2,1));
        Button send=pill("发送",VIOLET,UiTokens.ON_PRIMARY);send.setOnClickListener(v->{String t=input.getText().toString().trim();if(!t.isEmpty()){input.setText("");sendChat(t,false,()->restoreCommandDraft(t));}});
        LinearLayout.LayoutParams sl=new LinearLayout.LayoutParams(dp(72),dp(54));sl.leftMargin=dp(8);sr.addView(send,sl);
        Button taskB=pill("派任务",UiTokens.TEAL,UiTokens.ON_PRIMARY);taskB.setOnClickListener(v->showTaskForm());
        LinearLayout.LayoutParams tl=new LinearLayout.LayoutParams(dp(76),dp(54));tl.leftMargin=dp(8);sr.addView(taskB,tl);
        Button tmpl=pill("模板",INPUT,TEXT);tmpl.setOnClickListener(v->showTemplates());
        LinearLayout.LayoutParams tpl=new LinearLayout.LayoutParams(dp(64),dp(54));tpl.leftMargin=dp(8);sr.addView(tmpl,tpl);
        stickyBar.addView(sr);root.addView(stickyBar);
        updateSelectionUi();
        // bottom nav: floating rounded bar, equal tiles
        FrameLayout navWrap=new FrameLayout(this);
        navWrap.setPadding(dp(10),dp(4),dp(10),dp(10));navWrap.setClipChildren(false);navWrap.setClipToPadding(false);
        LinearLayout nav=new LinearLayout(this);nav.setOrientation(LinearLayout.HORIZONTAL);nav.setBaselineAligned(false);
        // 苹果毛玻璃底栏：半透明主题底 + 细边 + 大圆角，颜色随深浅主题
        nav.setBackground(bg(dark?UiTokens.NAV_SURFACE_DARK_SOLID:UiTokens.NAV_SURFACE_LIGHT_SOLID,28,UiTokens.outlineVariant(dark)));nav.setElevation(dp(6));
        nav.setPadding(dp(6),dp(5),dp(6),dp(5));nav.setGravity(Gravity.CENTER);nav.setClipChildren(false);
        navTiles.clear();navIcons.clear();navLabels.clear();navSigs.clear();
        String[] navKeys={"center","chat","discuss","report",SharedArea.SECTION,"quad","more"};
        for(String key:navKeys){
            LinearLayout tile=new LinearLayout(this);tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER);tile.setPadding(0,dp(5),0,dp(5));
            String[] meta=navMeta(key);
            NavIconView ic=new NavIconView(this,key);ic.setIconColor(SUB);
            TextView lb=tv(meta[1],11.5f,SUB,true);lb.setGravity(Gravity.CENTER);lb.setSingleLine(true);
            tile.addView(ic,new LinearLayout.LayoutParams(dp(38),dp(34)));tile.addView(lb);pressFx(tile);tile.setContentDescription(meta[1]);
            tile.setOnClickListener(v->{
                if("quad".equals(key)){startActivity(new Intent(this,QuadActivity.class));return;}
                showPage(key);
                if("center".equals(key))scroll.smoothScrollTo(0,0);
            });
            navTiles.put(key,tile);navIcons.put(key,ic);navLabels.put(key,lb);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(64),1);
            lp.setMargins(dp(3),0,dp(3),0);nav.addView(tile,lp);
        }
        navWrap.addView(nav,new FrameLayout.LayoutParams(-1,-2));
        root.addView(navWrap);
        setContentView(root);
        root.setAlpha(0f);root.animate().alpha(1f).setDuration(280).start();
        for(int i=0;i<body.getChildCount();i++)entrance(body.getChildAt(i),i);
        renderMembers();renderChatFull();renderTasks();renderMemory();renderFiles();renderOverview();renderSplits();renderProjectTasks();renderChiefSplits();renderSessions();renderMemberAdmin();renderRules();renderPendingRules();renderPcStatus();renderReports();renderShared();
        showPage(section);
    }



    void updateHeaderSub(){
        if(headerSub!=null)headerSub.setText(BuildVersion.LABEL+" · 电脑服务器 · 聊天1秒 · 状态2秒");
    }
    // ---------- 电脑服务器状态卡（v2.9.14：已删 Cloudflare 限额看板/令牌入口） ----------
    void buildQuotaCard(LinearLayout body){
        LinearLayout card=card();
        LinearLayout head=hbox();
        head.addView(tv("电脑服务器状态",18,TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
        Button refresh=pill("刷新状态",VIOLET,UiTokens.ON_PRIMARY);
        refresh.setPadding(dp(4),0,dp(4),0);
        refresh.setOnClickListener(v->{fetchPcStatus(true);toast("正在刷新电脑服务器状态…");});
        head.addView(refresh,new LinearLayout.LayoutParams(dp(96),dp(54)));
        card.addView(head);
        card.addView(tv("只用电脑服务器：请求数 / 成员在线 / 健康 / 数据量随状态轮询更新，不编造缺失字段。",
            12,SUB,false));
        quotaPcView=tv("",12.5f,SUB,false);quotaPcView.setLineSpacing(0,1.15f);
        card.addView(quotaPcView);
        card.addView(tv("下载直链除外先保留：软件下载直链仍走二号直链，只用于文件下载；"
            +"聊天、任务、汇报、文件上传与语音识别都只走电脑服务器，不影响软件运行线路。",
            12,SUB,false));
        body.addView(card);
        renderQuotaPc();
    }
    void renderQuotaPc(){
        if(quotaPcView==null)return;
        StringBuilder sb=new StringBuilder("电脑服务器 · 不限额\n");
        if(!pcStatusChecked){
            sb.append("正在检测…");
        }else if(!pcStatusOnline){
            sb.append("⚠ 离线/异常")
              .append(pcStatusError==null||pcStatusError.isEmpty()?"":"："+pcStatusError)
              .append("（请求/活跃/SSE/数据量暂无）");
        }else{
            Double today=pcNum("requests_today"),total=pcNum("requests_total");
            if(today!=null)sb.append("今日请求 ").append(fmtPcCount(today));
            else if(total!=null)sb.append("本次运行请求 ").append(fmtPcCount(total))
                .append("（接口无今日字段，不冒充今日）");
            else sb.append("请求 暂无数据");
            sb.append(" · 活跃 ").append(fmtPcCount(pcNum("requests_active")))
              .append(" · SSE ").append(fmtPcCount(pcNum("sse_connections")));
            Double online=pcNum("members_online"),membersTotal=pcNum("members_total");
            sb.append("\n成员在线 ").append(membersTotal==null?"暂无数据"
                    :fmtPcCount(online)+"/"+fmtPcCount(membersTotal));
            String loadLevel=pcText("load_level");
            Double load=pcNum("load_percent");
            sb.append(" · 负载 ").append(load==null&&loadLevel.isEmpty()?"暂无数据"
                    :loadLevel.isEmpty()?fmtPcPercent(load)
                    :load==null?loadLevel:loadLevel+" "+fmtPcPercent(load));
            sb.append(" · 健康 ").append(fmtPcCount(pcNum("health_score")));
            Double usedMb=pcNum("storage_used_mb"),limitMb=pcNum("storage_limit_mb");
            sb.append("\n数据量 ").append(usedMb==null?"暂无数据":fmtPcMemory(usedMb));
            if(limitMb!=null)sb.append(" / ").append(fmtPcMemory(limitMb));
            Double storagePct=pcNum("storage_used_percent");
            if(storagePct!=null)sb.append("（").append(fmtPcPercent(storagePct)).append("）");
            sb.append(" · 消息总数 ").append(fmtPcCount(pcNum("messages_total")));
        }
        String text=sb.toString();
        if(!text.equals(quotaPcView.getText().toString()))quotaPcView.setText(text);
        quotaPcView.setTextColor(pcStatusChecked&&!pcStatusOnline?UiTokens.DANGER:SUB);
    }
    void buildServerPage(LinearLayout body){
        buildQuotaCard(body);
        LinearLayout status=card();
        LinearLayout statusHead=hbox();
        serverPcStatusTitle=tv("电脑服务状态 · 检测中",18,TEXT,true);
        statusHead.addView(serverPcStatusTitle,new LinearLayout.LayoutParams(0,-2,1));
        Button refreshStatus=pill("刷新",INPUT,TEXT);
        refreshStatus.setOnClickListener(v->fetchPcStatus(true));
        statusHead.addView(refreshStatus,new LinearLayout.LayoutParams(dp(76),dp(54)));
        status.addView(statusHead);
        serverPcStatusMeta=tv("电脑服务器 · 正在读取状态…",12.5f,SUB,false);
        serverPcStatusMeta.setMinHeight(dp(38));status.addView(serverPcStatusMeta);
        serverPcStatusView=new PcServerStatusView(this,dark,false);
        status.addView(serverPcStatusView,new LinearLayout.LayoutParams(-1,dp(218)));
        String[][] metrics={
            {"health_score","健康分"},{"load","负荷等级"},{"requests_total","总请求数"},
            {"requests_1m","近1分钟"},{"requests_5m","近5分钟"},{"requests_active","活跃请求"},
            {"error_rate_percent","错误率"},{"avg_latency_ms","平均延迟"},{"p95_latency_ms","P95延迟"},
            {"process_cpu_percent","进程CPU"},{"system_cpu_percent","系统CPU"},{"process_memory_mb","进程内存"},
            {"system_memory_percent","系统内存"},{"storage_used_percent","存储占用"},{"members","成员在线/忙碌"}
        };
        for(int r=0;r<5;r++){
            LinearLayout row=hbox();
            for(int c=0;c<3;c++){
                String[] metric=metrics[r*3+c];
                LinearLayout cell=new LinearLayout(this);cell.setOrientation(LinearLayout.VERTICAL);
                cell.setGravity(Gravity.CENTER);cell.setPadding(dp(6),dp(6),dp(6),dp(6));
                cell.setBackground(bg(INPUT,16,LINE));
                TextView label=tv(metric[1],12,SUB,true);label.setGravity(Gravity.CENTER);label.setSingleLine(true);
                TextView value=tv("暂无数据",15,TEXT,true);value.setGravity(Gravity.CENTER);value.setSingleLine(true);
                value.setEllipsize(android.text.TextUtils.TruncateAt.END);
                cell.addView(label);cell.addView(value);
                pcMetricViews.put(metric[0],value);
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(62),1);
                lp.setMargins(c==0?0:dp(8),r==0?0:dp(8),0,0);
                row.addView(cell,lp);
            }
            status.addView(row);
        }
        serverPcStatusError=tv("",12.5f,SUB,false);
        serverPcStatusError.setMinHeight(dp(38));serverPcStatusError.setPadding(0,dp(8),0,0);
        status.addView(serverPcStatusError);
        body.addView(status);
        LinearLayout choice=card();choice.addView(ct("电脑服务器连接"));
        serverCurrentView=tv("当前：电脑服务器（唯一运行线路）",16,TEXT,true);choice.addView(serverCurrentView);
        choice.addView(tv("已删 Cloudflare 线路选择、限额看板与令牌入口。下载直链除外先保留（仍走二号直链），只读下载不影响运行线路。",13,SUB,false));
        serverTestBtn=pill("测试电脑服务器连接",VIOLET,UiTokens.ON_PRIMARY);
        serverTestBtn.setOnClickListener(v->testPcConnection(null));
        LinearLayout.LayoutParams testLp=new LinearLayout.LayoutParams(-1,dp(56));testLp.topMargin=dp(10);
        choice.addView(serverTestBtn,testLp);
        serverTestView=tv("测试只读访问电脑服务器 health 和成员接口，不发消息。",13,SUB,false);
        serverTestView.setPadding(0,dp(10),0,0);choice.addView(serverTestView);
        // 局域网直连探测兜底（v2.9.33）：只探私有网段 health、不带令牌、不切换主线路。
        Button lanBtn=pill("局域网直连探测",INPUT,TEXT);
        lanBtn.setContentDescription("探测局域网内电脑服务器是否可达");
        lanBtn.setOnClickListener(v->showLanProbe());
        LinearLayout.LayoutParams lanLp=new LinearLayout.LayoutParams(-1,dp(52));lanLp.topMargin=dp(10);
        choice.addView(lanBtn,lanLp);
        choice.addView(tv("填电脑局域网地址（如 192.168.1.10:18767）只探可达性；探通也不自动切换线路、不发送令牌。",
            12,SUB,false));
        body.addView(choice);
        renderServerPage();renderPcStatus();
    }
    void renderServerPage(){
        updateHeaderSub();renderPcStatus();renderQuotaPc();
        if(serverCurrentView!=null)serverCurrentView.setText("当前：电脑服务器（唯一运行线路）");
        if(serverTestBtn!=null){serverTestBtn.setEnabled(!serverBusy);serverTestBtn.setAlpha(serverBusy?0.55f:1f);
            serverTestBtn.setText(serverBusy?"正在测试…":"测试电脑服务器连接");}
    }
    void setServerBusy(boolean busy){serverBusy=busy;renderServerPage();}
    void testPcConnection(Runnable onOk){
        if(serverBusy)return;
        if(token.isEmpty()){toast("先填群主令牌");return;}
        final int gen=++serverGen;setServerBusy(true);
        if(serverTestView!=null)serverTestView.setText("正在测试电脑服务器：health + 老板令牌成员验证…");
        Net.testPcServer(token,(d,e,ch)->{
            if(gen!=serverGen)return;setServerBusy(false);
            if(d!=null&&d.optBoolean("ok")){
                String msg="✅ 电脑服务器连接正常 · "+d.optString("_route")
                    +" · 成员 "+d.optInt("member_count")+" 人 · "+d.optLong("latency_ms")+"ms";
                if(serverTestView!=null){serverTestView.setText(msg);serverTestView.setTextColor(UiTokens.SUCCESS);}
                toast("电脑服务器连接正常");fetchPcStatus(true);
                if(onOk!=null)onOk.run();
            }else{
                String msg="⚠ "+friendlyErr(d,e)+"。令牌未清除，请检查电脑服务器在线。";
                if(serverTestView!=null){serverTestView.setText(msg);serverTestView.setTextColor(UiTokens.DANGER);}
                toast("电脑服务器测试失败");
            }
        });
    }
    void showLanProbe(){
        EditText input=new EditText(this);
        input.setHint("192.168.1.10:18767");
        input.setSingleLine(true);
        input.setText(prefs().getString("lan_probe_addr",""));
        input.setTextColor(TEXT);input.setHintTextColor(SUB);
        input.setPadding(dp(16),dp(12),dp(16),dp(12));
        new AlertDialog.Builder(this,dlgTheme()).setTitle("局域网直连探测")
            .setMessage("只接受私有网段地址，只探 /health，不带令牌、不切换主线路。")
            .setView(input)
            .setPositiveButton("探测",(d,w)->{
                String addr=input.getText().toString().trim();
                prefs().edit().putString("lan_probe_addr",addr).apply();
                if(serverTestView!=null)serverTestView.setText("正在探测局域网地址…");
                Net.probeLan(addr,(data,err,ch)->{
                    String msg=data!=null?data.optString("label",err==null?"":err)
                        :(err==null?"探测失败":err);
                    if(serverTestView!=null){serverTestView.setText(msg);
                        serverTestView.setTextColor(data!=null&&data.optBoolean("reachable")
                            ?UiTokens.SUCCESS:UiTokens.DANGER);}
                    toast(msg);
                });
            }).setNegativeButton("取消",null).show();
    }
    void stopPcStatusAnimation(){
        if(centerPcStatusView!=null)centerPcStatusView.stopAnimation();
        if(serverPcStatusView!=null)serverPcStatusView.stopAnimation();
    }
    void updatePcStatusAnimation(){
        if(centerPcStatusView!=null){
            centerPcStatusView.setDark(dark);
            if(foreground&&"center".equals(section))centerPcStatusView.startAnimation();
            else centerPcStatusView.stopAnimation();
        }
        if(serverPcStatusView!=null){
            serverPcStatusView.setDark(dark);
            if(foreground&&"server".equals(section))serverPcStatusView.startAnimation();
            else serverPcStatusView.stopAnimation();
        }
    }
    void fetchPcStatus(boolean force){
        if(token.isEmpty()){
            pcStatusChecked=true;pcStatusOnline=false;pcStatusError="未填群主令牌，无法检测电脑服务状态";
            renderPcStatus();return;
        }
        long now=System.currentTimeMillis();
        long interval="server".equals(section)?5000L:10000L;
        if(pcStatusFetching||(!force&&now-pcStatusLastFetchAt<interval))return;
        pcStatusFetching=true;pcStatusLastFetchAt=now;
        final int seq=++pcStatusSeq;
        if(!pcStatusChecked)renderPcStatus();
        Net.pcServerStatus(token,(d,e,ch)->{
            if(seq!=pcStatusSeq)return;
            pcStatusFetching=false;pcStatusChecked=true;
            if(d!=null){
                pcStatus=d;pcStatusOnline=d.optBoolean("ok");
                pcStatusError=pcStatusOnline?"":clean(d,"error");
                if(pcStatusError.isEmpty()&&!pcStatusOnline)pcStatusError="电脑服务器状态检测失败";
                if(pcStatusOnline)pcStatusLastSuccessAt=System.currentTimeMillis();
                long latency=d.optLong("latency_ms",-1);
                if(latency>=0){
                    if(centerPcStatusView!=null)centerPcStatusView.addLatency(latency);
                    if(serverPcStatusView!=null)serverPcStatusView.addLatency(latency);
                }
            }else{
                pcStatusOnline=false;
                pcStatusError=e==null||e.isEmpty()?"电脑服务器状态检测失败":e;
            }
            renderPcStatus();updatePcStatusAnimation();
        });
    }
    Double pcNum(String key){
        if(pcStatus==null||!pcStatus.has(key)||pcStatus.isNull(key))return null;
        Object v=pcStatus.opt(key);
        return v instanceof Number?((Number)v).doubleValue():null;
    }
    String pcText(String key){
        if(pcStatus==null||!pcStatus.has(key)||pcStatus.isNull(key))return "";
        String v=clean(pcStatus,key);
        return "null".equalsIgnoreCase(v)?"":v;
    }
    String fmtPcCount(Double v){
        if(v==null)return "暂无数据";
        if(Math.abs(v-Math.rint(v))<0.001d)return String.format(Locale.CHINA,"%,d",Math.round(v));
        return String.format(Locale.CHINA,"%.1f",v);
    }
    String fmtPcPercent(Double v){
        return v==null?"暂无数据":String.format(Locale.CHINA,"%.1f%%",v);
    }
    String fmtPcMs(Double v){
        return v==null?"暂无数据":String.format(Locale.CHINA,"%.0fms",v);
    }
    String fmtPcMemory(Double mb){
        if(mb==null)return "暂无数据";
        return mb>=1024d?String.format(Locale.CHINA,"%.2fGB",mb/1024d)
                :String.format(Locale.CHINA,"%.0fMB",mb);
    }
    String fmtPcUptime(Double sec){
        if(sec==null)return "暂无数据";
        long s=Math.max(0L,Math.round(sec));
        long d=s/86400L,h=(s%86400L)/3600L,m=(s%3600L)/60L;
        if(d>0)return d+"天"+h+"小时";
        if(h>0)return h+"小时"+m+"分钟";
        if(m>0)return m+"分钟";
        return s+"秒";
    }
    void setPcMetric(String key,String value){
        TextView view=pcMetricViews.get(key);
        if(view==null||value.equals(view.getText().toString()))return;
        view.setText(value);
        view.setAlpha(0.35f);view.setScaleX(0.94f);view.setScaleY(0.94f);
        view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).start();
    }
    void renderPcStatus(){
        if(!PerfLogic.shouldRenderNow(section,"center","server")){dirtyPcStatus=true;return;}
        int state=!pcStatusChecked?PcServerStatusView.CHECKING
                :pcStatusOnline?PcServerStatusView.ONLINE:PcServerStatusView.OFFLINE;
        Double health=pcNum("health_score");
        Double load=pcNum("load_percent");
        Double req1m=pcNum("requests_1m");
        Double membersTotal=pcNum("members_total");
        Double membersOnline=pcNum("members_online");
        int total=membersTotal==null?-1:(int)Math.round(membersTotal);
        int online=membersOnline==null?-1:(int)Math.round(membersOnline);
        PcServerStatusView[] views={centerPcStatusView,serverPcStatusView};
        for(PcServerStatusView view:views){
            if(view==null)continue;
            view.setDark(dark);view.setState(state);
            view.setLoadPercent(load==null?-1d:load);
            view.setRequestRate(req1m==null?-1d:req1m);
            view.setMembers(online,total);
        }
        String stateText=!pcStatusChecked?"检测中":pcStatusOnline?"在线":"离线/异常";
        String latency=pcStatus==null?"暂无数据":fmtPcMs(pcNum("latency_ms"));
        String memberText=total<0?"成员暂无数据":"成员 "+Math.max(0,online)+"/"+total+" 在线/忙碌";
        String healthText=health==null?"健康分暂无数据":"健康分 "+fmtPcCount(health);
        if(centerPcStatusText!=null){
            centerPcStatusText.setText("电脑服务器"+stateText+" · "+healthText+" · 延迟 "+latency+"\n"
                    +memberText+" · 电脑服务器");
            centerPcStatusText.setTextColor(pcStatusOnline?UiTokens.SUCCESS
                    :pcStatusChecked?UiTokens.DANGER:SUB);
        }
        if(serverPcStatusTitle!=null){
            serverPcStatusTitle.setText("电脑服务状态 · "+stateText);
            serverPcStatusTitle.setTextColor(pcStatusOnline?UiTokens.SUCCESS
                    :pcStatusChecked?UiTokens.DANGER:TEXT);
        }
        if(serverPcStatusMeta!=null){
            String version=pcText("version");
            String source=pcStatus==null?"":pcText("source");
            String sourceText="summary".equals(source)?"状态接口 /api/server_status"
                    :"fallback".equals(source)?"回退 /health + members":"等待检测";
            String checked=pcStatusLastSuccessAt==0?"最后成功：暂无"
                    :"最后成功："+new java.text.SimpleDateFormat("HH:mm:ss",Locale.CHINA)
                    .format(new java.util.Date(pcStatusLastSuccessAt));
            serverPcStatusMeta.setText("电脑服务器 · 版本 "
                    +(version.isEmpty()?"暂无数据":version)+" · 运行 "+fmtPcUptime(pcNum("uptime_seconds"))
                    +"\n延迟 "+latency+" · "+checked+" · 数据来源："+sourceText);
        }
        String loadLevel=pcText("load_level");
        String loadText=load==null&&loadLevel.isEmpty()?"暂无数据"
                :loadLevel.isEmpty()?fmtPcPercent(load)
                :load==null?loadLevel:loadLevel+" "+fmtPcPercent(load);
        setPcMetric("health_score",health==null?"暂无数据":fmtPcCount(health));
        setPcMetric("load",loadText);
        setPcMetric("requests_total",fmtPcCount(pcNum("requests_total")));
        setPcMetric("requests_1m",fmtPcCount(req1m));
        setPcMetric("requests_5m",fmtPcCount(pcNum("requests_5m")));
        setPcMetric("requests_active",fmtPcCount(pcNum("requests_active")));
        setPcMetric("error_rate_percent",fmtPcPercent(pcNum("error_rate_percent")));
        setPcMetric("avg_latency_ms",fmtPcMs(pcNum("avg_latency_ms")));
        setPcMetric("p95_latency_ms",fmtPcMs(pcNum("p95_latency_ms")));
        setPcMetric("process_cpu_percent",fmtPcPercent(pcNum("process_cpu_percent")));
        setPcMetric("system_cpu_percent",fmtPcPercent(pcNum("system_cpu_percent")));
        setPcMetric("process_memory_mb",fmtPcMemory(pcNum("process_memory_mb")));
        setPcMetric("system_memory_percent",fmtPcPercent(pcNum("system_memory_percent")));
        setPcMetric("storage_used_percent",fmtPcPercent(pcNum("storage_used_percent")));
        setPcMetric("members",total<0?"暂无数据":Math.max(0,online)+"/"+total);
        if(serverPcStatusError!=null){
            String fallback=pcStatus==null?"":pcText("fallback_reason");
            String text="";
            if(!pcStatusError.isEmpty())text="⚠ "+pcStatusError;
            if(!fallback.isEmpty())text+=(text.isEmpty()?"":"\n")+"已回退检测："+fallback;
            if(text.isEmpty()&&pcStatusChecked&&pcStatusOnline)text="电脑服务器状态正常，指标来自真实接口；缺失字段显示“暂无数据”。";
            if(!text.equals(serverPcStatusError.getText().toString()))serverPcStatusError.setText(text);
            serverPcStatusError.setTextColor(!pcStatusError.isEmpty()?UiTokens.DANGER:SUB);
        }
        renderQuotaPc();
    }

    String cleanTokenInput(String raw){
        if(raw==null)return "";
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("tg_[0-9a-fA-F]{16,}").matcher(raw);
        if(m.find())return m.group();
        return raw.replaceAll("\\s+","").replaceAll("^[\"'“”‘’]+|[\"'“”‘’]+$","");
    }
    String maskedToken(String t){
        if(t==null||t.isEmpty())return "未填写";
        return "已保存 · "+"\u2022\u2022\u2022\u2022\u2022\u2022"+(t.length()>4?t.substring(t.length()-4):"")+"（"+t.length()+" 位）";
    }
    EditText tokenField(String value){
        EditText e=new EditText(this);
        e.setHint("粘贴群主令牌，整段配置文字也能自动识别");
        e.setText(value);e.setSingleLine(true);e.setSelectAllOnFocus(true);
        e.setTextColor(TEXT);e.setHintTextColor(SUB);e.setTextSize(UiTokens.textSize(14f));
        e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setPadding(dp(14),0,dp(14),0);e.setBackground(bg(INPUT,16,LINE));
        e.setGravity(Gravity.CENTER_VERTICAL);e.setIncludeFontPadding(false);
        return e;
    }
    void toggleTokenVisible(EditText e,Button b){
        boolean hidden=(e.getInputType()&InputType.TYPE_TEXT_VARIATION_PASSWORD)!=0;
        int pos=e.getSelectionStart();
        e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            |(hidden?InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD:InputType.TYPE_TEXT_VARIATION_PASSWORD));
        b.setText(hidden?"隐藏":"显示");
        try{e.setSelection(Math.max(0,Math.min(pos,e.getText().length())));}catch(Exception ignored){}
    }
    int tokenGen=0;
    void saveTokenAndTest(String raw,Runnable onOk){
        String t=cleanTokenInput(raw);
        if(t.isEmpty()){toast("先粘贴令牌");return;}
        if(!t.startsWith("tg_"))toast("提醒：令牌一般以 tg_ 开头，仍按你填的验证");
        final int gen=++tokenGen;toast("正在验证连接…");
        Net.api(server(),t,"GET","members",null,(d,e,ch)->{
            if(gen!=tokenGen)return;
            if(d!=null&&d.optBoolean("ok")){
                token=t;prefs().edit().putString("center_token",t).apply();
                toast("✅ 令牌正确，"+serverName()+" 已连接");
                if(tokenCard!=null)tokenCard.setVisibility(View.GONE);
                // 旧令牌的在途请求全部作废，回调不得覆盖新令牌数据
                seqMessages++;seqMembers++;seqSessions++;seqSplits++;seqTasks++;seqMemory++;seqRules++;seqChiefSplits++;
                seqFreeChat++;fetchingFreeChat=false;freeChat.reset();sigFreeChat="";renderFreeChat();
                seqShared++;fetchingShared=false;sharedModel=null;sharedLoadedOnce=false;
                sharedState=SharedArea.WAITING;sharedError="";sharedFilterProject="";
                sharedFilterKind="all";sigSharedFilter="";renderShared();
                fetchingMessages=fetchingMembers=fetchingSessions=fetchingSplits=fetchingTasks=false;
                fetchingChiefSplits=false;chiefSplits=new JSONArray();chiefSplitLoaded=false;chiefSplitError="";
                chiefSplitViews.clear();chiefSplitViewSigs.clear();
                sessionsInit=false;refreshAll();
                if(onOk!=null)onOk.run();
            }else{err(d,e,ch);toast("令牌未保存，旧令牌保持不变");
                if(tokenCard!=null)tokenCard.setVisibility(View.VISIBLE);
            }});
    }
    void showTokenDialog(){
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20),dp(8),dp(20),dp(4));
        f.addView(tv(maskedToken(token)+" · 只存本机，不外发",13,SUB,false));
        EditText tok=tokenField(token);
        LinearLayout.LayoutParams tlp=new LinearLayout.LayoutParams(-1,dp(56));tlp.topMargin=dp(10);f.addView(tok,tlp);
        LinearLayout r=hbox();LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2);rlp.topMargin=dp(10);
        Button eye=pill("显示",INPUT,TEXT);eye.setOnClickListener(v->toggleTokenVisible(tok,eye));
        Button paste=pill("从剪贴板粘贴",INPUT,TEXT);
        paste.setOnClickListener(v->{
            android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            CharSequence cs=cm!=null&&cm.hasPrimaryClip()&&cm.getPrimaryClip().getItemCount()>0
                ?cm.getPrimaryClip().getItemAt(0).coerceToText(this):null;
            String t=cleanTokenInput(cs==null?"":cs.toString());
            if(t.isEmpty())toast("剪贴板里没有令牌");
            else{tok.setText(t);tok.setSelection(t.length());toast("已识别并填入令牌");}});
        Button clear=pill("清除",INPUT,TEXT);clear.setOnClickListener(v->tok.setText(""));
        r.addView(eye,new LinearLayout.LayoutParams(0,dp(50),1));
        LinearLayout.LayoutParams p2=new LinearLayout.LayoutParams(0,dp(50),1.5f);p2.leftMargin=dp(8);r.addView(paste,p2);
        LinearLayout.LayoutParams p3=new LinearLayout.LayoutParams(0,dp(50),1);p3.leftMargin=dp(8);r.addView(clear,p3);
        f.addView(r,rlp);
        final AlertDialog[] holder=new AlertDialog[1];
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle("群主令牌").setView(f)
            .setPositiveButton("保存并验证",null)
            .setNegativeButton("取消",null).create();
        holder[0].setOnShowListener(d->holder[0].getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v->saveTokenAndTest(tok.getText().toString(),()->holder[0].dismiss())));
        holder[0].show();
    }

    String savedMemberToken(int id){if(id<=0)return "";
        String v=prefs().getString(serverKey("member_token")+"_"+id,null);
        if(v==null&&!isPcMode())v=prefs().getString("member_token_"+id,"");
        return v==null?"":v;}
    void saveMemberToken(int id,String t){if(id>0&&t!=null&&!t.isEmpty())
        prefs().edit().putString(serverKey("member_token")+"_"+id,t).apply();}
    String savedWakeId(int id){if(id<=0)return "";
        String v=prefs().getString(serverKey("wake_id")+"_"+id,null);
        if(v==null&&!isPcMode())v=prefs().getString("wake_id_"+id,"");
        return v==null?"":v;}
    void saveWakeId(int id,String w){if(id>0&&w!=null&&!w.isEmpty())
        prefs().edit().putString(serverKey("wake_id")+"_"+id,w).apply();}
    JSONObject genMemberJson(){JSONObject fm=findMember(genMemberId);
        if(fm==null){try{fm=new JSONObject();fm.put("id",genMemberId);fm.put("name",genMemberName);
            if(genOfficial)fm.put("duty","官方连接·Jarvis转发");}catch(Exception ignored){}}
        return fm;}
    Button wakeButton(JSONObject m){
        String saved=savedWakeId(m.optInt("id"));
        Button wk=pill(saved.isEmpty()?"生成唤醒ID":"📋 复制唤醒ID",saved.isEmpty()?CARD:VIOLET,saved.isEmpty()?TEXT:UiTokens.ON_PRIMARY);
        wk.setOnClickListener(v->{String cur=savedWakeId(m.optInt("id"));
            if(cur.isEmpty())confirmWakeId(m);else showWakeId(m,cur,0);});
        return wk;}
    void addWakeRow(LinearLayout parent,JSONObject m,int height){
        if(m==null)return;
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(height));lp.topMargin=dp(8);
        parent.addView(wakeButton(m),lp);}
    void copyMemberToken(JSONObject m){
        int id=m.optInt("id");String name=clean(m,"name");
        String t=savedMemberToken(id);
        if(t.isEmpty()&&genMemberId==id&&!genToken.isEmpty()){t=genToken;saveMemberToken(id,t);}
        if(!t.isEmpty()){copyText(t);toast("「"+name+"」的令牌已复制，单独发给本人，不要发群里");return;}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("本机未保存「"+name+"」的令牌")
            .setMessage("这个成员的令牌生成时本机还没保存，服务器只存哈希、无法找回，所以现在复制不了。点「重置并复制」：确认后生成新令牌、保存在本机并自动复制到剪贴板，以后随时能在这里复制。注意重置后旧令牌立刻失效，新令牌要单独发给本人、不要发群里。"+(isOfficial(m)?"重置只换令牌，不改变他的官方连接分工和派任务方式，令牌可以不用。":""))
            .setPositiveButton("重置并复制",(d,w)->confirmResetToken(m,true))
            .setNegativeButton("取消",null).show();
    }
    String configInstruction(){
        String host=Net.PC_HOST;
        String provider=isPcMode()?"owner-pc-server":"owner-taskgroup";
        String events=isPcMode()?StrEnc.d("GxUYEQAXX04WGEgEHEFRXlNCHUJWDgcDAlAaDV5RS0hAA00fXlhfFhVDFRJeGwYRBFgGHhYXCQ8HXg=="):server()+"/events";
        return "【Muse 任务群入群指令】\n"
        +"你好，我是群主「老板」（每个账户的实际使用人）。邀请你加入我的 Muse 任务群，你在群里的名字是「"+genMemberName+"」。\n"
        +"不要你的账号密码；当前服务器为 "+serverName()+"。你的专属令牌只进你自己的安全存储，随时可由群主重置/删除成员使令牌失效；你只访问下面这个任务群接口。\n\n"
        +"【一、连接】\n"
        +"1. 建专用连接：provider 名 "+provider+"，API host 填 "+host+"，auth 用 api_key / bearer_header。\n"
        +"2. 专属令牌不在这段指令里，群主会另行单独发给你。收到后只填进你自己的安全存储；不要写进聊天、记忆、普通文件、环境变量或日志。还没收到就先向群主要，不要猜、不要用别人的。\n"
        +"3. 接口基址："+server()+"/api.php ，请求带 Authorization: Bearer <令牌>。先只读验证 GET ?action=my_inbox，your_name 是「"+genMemberName+"」即连通。\n"
        +"4. 持久连接：用令牌连接 GET "+events+" 建立 SSE 长连接，一直在线，不轮询、不周期 heartbeat、不做10分钟检查。断线自动重连带 Last-Event-ID；本地三层监督互拉。收到有活事件后单次拉完整 my_inbox 处理，处理完恢复监听。\n"
        +"5. 回复 POST ?action=mention_reply（只发 final）；任务 my_tasks / task_claim / task_update；记忆 remember / memory_list。\n\n"
        +"【二、分工】\n"
        +"老板定方向、最终拍板、直接点名优先。凤雏项目经理拆分安排、查进度节点；卧龙技术部长带颜良、文丑处理技术问题；潘凤测试兼检验，不归技术部管、直属凤雏（项目经理）和助理，测试结论报凤雏和助理、问题清单发技术部整改、复测结论报凤雏/助理，技术部不能干预潘凤结论；助理只验收汇总给老板并督促整改，不拆分、不安排日常任务。流程：凤雏拆分→技术执行→潘凤测试→整改复测→助理验收汇总→完成。\n"
        +"拍板链：颜良/文丑事项由卧龙拍板，卧龙事项由凤雏拍板，凤雏事项由助理拍板，助理事项由老板拍板；潘凤不归技术部管、直属凤雏和助理，测试结论报凤雏和助理、问题清单发技术部整改、复测结论报凤雏/助理，助理验收批准/驳回，技术部不能干预潘凤结论。潘凤复测结论先报凤雏+助理，两人同时同意才进入汇报结果报老板；任一不同意退回整改/复测并写原因。潘凤是验证技术组产出问题的最关键一环节，严防死守：技术组产出未经潘凤验证不得进入验收/汇报；潘凤严查功能、逻辑、边界、真机/模拟区别、未验证项，问题不过关一律退回，不放水。每一级上级有权拍板自己下级事项，但必须严格审核证据/风险/结果，不能敷衍放行；超出权限或重大事项继续向上；老板只负责拍板助理提交的事项（重大/最终）。\n"
        +"没有实际内容不要回复，不发确认占位，不发 partial。"+DecisionChain.ASSISTANT_ACTIVE_REPLY+"需要老板批准的事先报告，未批准不执行。对老板诚实报进度、卡点、限制和未验证。最新规则优先于记忆包。\n\n"
        +"【三、入群验收】\n"
        +"1. my_inbox 验证通过；2. SSE 持久连接已建且三层监督已实测；3. 下载记忆包 https://你的备用直链.example.com/download/memory-latest.zip 导入学习，个人信息不外传；4. 在群里汇报连通状态、监督方式、限制；5. 等老板 @ 测试，只回一条有实际内容的回复。做不到就如实报具体错误，不要假装在线。";
    }
    LinearLayout.LayoutParams extLp(int top){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(54));lp.topMargin=dp(top);return lp;}
    EditText extField(String hint){EditText e=new EditText(this);e.setHint(hint);e.setSingleLine(true);
        e.setTextColor(TEXT);e.setHintTextColor(SUB);e.setPadding(dp(14),0,dp(14),0);
        e.setBackground(bg(INPUT,16,LINE));e.setGravity(Gravity.CENTER_VERTICAL);return e;}
    JSONArray extMembers(){try{return new JSONArray(prefs().getString("ext_members","[]"));}catch(Exception e){return new JSONArray();}}
    void saveExtMembers(JSONArray a){prefs().edit().putString("ext_members",a.toString()).apply();}
    String encryptKey(String plain){
        if(plain==null||plain.isEmpty())return "";
        try{
            java.security.KeyStore ks=java.security.KeyStore.getInstance("AndroidKeyStore");ks.load(null);
            if(!ks.containsAlias("ext_model_key")){
                android.security.keystore.KeyGenParameterSpec spec=new android.security.keystore.KeyGenParameterSpec.Builder("ext_model_key",
                    android.security.keystore.KeyProperties.PURPOSE_ENCRYPT|android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE).build();
                javax.crypto.KeyGenerator kg=javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
                kg.init(spec);kg.generateKey();}
            javax.crypto.SecretKey key=(javax.crypto.SecretKey)ks.getKey("ext_model_key",null);
            javax.crypto.Cipher ci=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");ci.init(javax.crypto.Cipher.ENCRYPT_MODE,key);
            byte[] iv=ci.getIV();byte[] ct=ci.doFinal(plain.getBytes("UTF-8"));
            return android.util.Base64.encodeToString(iv,android.util.Base64.NO_WRAP)+"."+android.util.Base64.encodeToString(ct,android.util.Base64.NO_WRAP);
        }catch(Exception e){return "";}
    }
    String decryptKey(String enc){
        if(enc==null||enc.isEmpty()||!enc.contains("."))return "";
        try{
            String[] p=enc.split("\\.",2);
            java.security.KeyStore ks=java.security.KeyStore.getInstance("AndroidKeyStore");ks.load(null);
            javax.crypto.SecretKey key=(javax.crypto.SecretKey)ks.getKey("ext_model_key",null);if(key==null)return "";
            javax.crypto.Cipher ci=javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(javax.crypto.Cipher.DECRYPT_MODE,key,new javax.crypto.spec.GCMParameterSpec(128,android.util.Base64.decode(p[0],android.util.Base64.NO_WRAP)));
            return new String(ci.doFinal(android.util.Base64.decode(p[1],android.util.Base64.NO_WRAP)),"UTF-8");
        }catch(Exception e){return "";}
    }
    void saveExternalMember(){
        String name=extNameIn.getText().toString().trim(),url=extUrlIn.getText().toString().trim(),
            model=extModelIn.getText().toString().trim(),key=extKeyIn.getText().toString().trim();
        if(name.isEmpty()||url.isEmpty()||model.isEmpty()){toast("名字、API 地址、模型名都要填");return;}
        JSONArray a=extMembers();JSONObject found=null;
        for(int i=0;i<a.length();i++){JSONObject e=a.optJSONObject(i);if(e!=null&&name.equals(clean(e,"name")))found=e;}
        try{
            JSONObject e=found==null?new JSONObject():found;
            e.put("name",name);e.put("url",url);e.put("model",model);e.put("proxy",extProxyIn==null?"":extProxyIn.getText().toString().trim());
            if(!key.isEmpty()){String enc=encryptKey(key);if(enc.isEmpty()){toast("Key 加密保存失败，未保存");return;}e.put("key_enc",enc);}
            else if(found==null)e.put("key_enc","");
            if(found==null)a.put(e);
        }catch(Exception ignored){}
        saveExtMembers(a);extKeyIn.setText("");renderExternalMembers();
        toast(key.isEmpty()?"外部成员已保存（还没填 Key，@他时会提示）":"外部成员已保存，Key 已加密存本机");
    }
    void renderExternalMembers(){
        if(extListBox==null)return;extListBox.removeAllViews();
        JSONArray a=extMembers();
        if(a.length()==0){extListBox.addView(tv("还没有外部模型成员。",12.5f,SUB,false));return;}
        for(int i=0;i<a.length();i++){final JSONObject e=a.optJSONObject(i);if(e==null)continue;
            LinearLayout row=hbox();row.setPadding(0,dp(8),0,0);
            boolean hasKey=!clean(e,"key_enc").isEmpty();
            row.addView(tv("🤖 "+clean(e,"name")+" · "+clean(e,"model")+(hasKey?" · Key 已存本机":" · 未填 Key")+(clean(e,"proxy").isEmpty()?"":" · 代理 "+clean(e,"proxy")),13,TEXT,true),new LinearLayout.LayoutParams(0,dp(50),1));
            Button del=pill("删除",INPUT,TEXT);
            del.setOnClickListener(v->{JSONArray n=new JSONArray();JSONArray cur=extMembers();
                for(int j=0;j<cur.length();j++){JSONObject x=cur.optJSONObject(j);if(x!=null&&!clean(x,"name").equals(clean(e,"name")))n.put(x);}
                saveExtMembers(n);renderExternalMembers();toast("已删除外部成员「"+clean(e,"name")+"」");});
            row.addView(del,new LinearLayout.LayoutParams(dp(76),dp(50)));
            extListBox.addView(row);}
    }
    // ---------- 总分工会话 kind 感知（v2.9.21） ----------
    boolean isTotalDivisionSessionObj(JSONObject x){
        return x!=null&&ChatMode.isTotalDivisionFields(clean(x,"kind"),clean(x,"mode"),
            clean(x,"chat_mode"),clean(x,"partition"),clean(x,"channel"));
    }
    boolean sessionKindMatchesObj(String kind,JSONObject x){
        return x!=null&&ChatMode.sessionKindMatches(kind,clean(x,"kind"),
            clean(x,"mode"),clean(x,"partition"));
    }
    JSONObject findSessionById(int id){
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(x!=null&&x.optInt("id")==id)return x;}
        return null;
    }
    java.util.Set<Integer> knownTotalDivisionIds(){
        if(knownTotalDivisionIds==null){
            knownTotalDivisionIds=new java.util.HashSet<>();
            String raw=prefs().getString(serverKey("total_division_session_ids"),"");
            if(raw!=null)for(String part:raw.split(",")){
                try{int v=Integer.parseInt(part.trim());if(v>0)knownTotalDivisionIds.add(v);}
                catch(Exception ignored){}}
        }
        return knownTotalDivisionIds;
    }
    void rememberTotalDivisionSession(int id){
        if(id<=0)return;
        if(knownTotalDivisionIds().add(id)){
            StringBuilder sb=new StringBuilder();
            for(int v:knownTotalDivisionIds()){if(sb.length()>0)sb.append(',');sb.append(v);}
            prefs().edit().putString(serverKey("total_division_session_ids"),sb.toString()).apply();
        }
    }
    void forgetTotalDivisionSession(int id){
        if(knownTotalDivisionIds().remove(id)){
            StringBuilder sb=new StringBuilder();
            for(int v:knownTotalDivisionIds()){if(sb.length()>0)sb.append(',');sb.append(v);}
            prefs().edit().putString(serverKey("total_division_session_ids"),sb.toString()).apply();
        }
    }
    boolean isTotalDivisionSession(int id){
        if(id<=0)return false;
        JSONObject x=findSessionById(id);
        // 服务器字段为准：列表里有这条就只认服务器，本地误记不能把普通项目当总分工；
        // 列表还没到（刚新建/路由）才临时认本地记录，列表到齐后 prune 清误记。
        return ChatMode.resolveTotalDivision(x!=null,isTotalDivisionSessionObj(x),
            knownTotalDivisionIds().contains(id));
    }
    /** 列表到齐后清理 known 误记并持久化；返回是否清掉了误记。 */
    boolean pruneKnownTotalDivisionIds(){
        java.util.Set<Integer> present=new java.util.HashSet<>();
        java.util.Set<Integer> serverTotal=new java.util.HashSet<>();
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(x==null||x.optInt("id")<=0)continue;
            present.add(x.optInt("id"));
            if(isTotalDivisionSessionObj(x))serverTotal.add(x.optInt("id"));}
        java.util.Set<Integer> before=new java.util.HashSet<>(knownTotalDivisionIds());
        java.util.Set<Integer> after=ChatMode.pruneKnownTotalDivision(before,present,serverTotal);
        if(after.equals(before))return false;
        knownTotalDivisionIds.clear();knownTotalDivisionIds.addAll(after);
        StringBuilder sb=new StringBuilder();
        for(int v:after){if(sb.length()>0)sb.append(',');sb.append(v);}
        prefs().edit().putString(serverKey("total_division_session_ids"),sb.toString()).apply();
        sigChatScope=""; // 分类条按服务器字段重画，误记的⚑总分工标签立刻消失
        return true;
    }
    // ---------- 新消息水位（v2.9.27）：总聊天有新消息分类条红标+底部角标 ----------
    java.util.Map<Integer,Long> seenLastBySession(){
        if(seenLastBySession==null){
            seenLastBySession=new java.util.HashMap<>();
            String raw=prefs().getString(serverKey("chat_seen_last_ids"),"");
            if(raw!=null)for(String part:raw.split(",")){
                String[] kv=part.split(":");
                if(kv.length==2)try{seenLastBySession.put(
                    Integer.parseInt(kv[0].trim()),Long.parseLong(kv[1].trim()));}
                    catch(Exception ignored){}}
        }
        return seenLastBySession;
    }
    void saveSeenLastBySession(){
        StringBuilder sb=new StringBuilder();
        for(java.util.Map.Entry<Integer,Long> e:seenLastBySession().entrySet()){
            if(sb.length()>0)sb.append(',');sb.append(e.getKey()).append(':').append(e.getValue());}
        prefs().edit().putString(serverKey("chat_seen_last_ids"),sb.toString()).apply();
    }
    /** 标记某会话已看（水位取服务器列表最后消息 id 与已加载消息较大者），清其新消息标。 */
    void markChatSessionSeen(int id){
        if(id<0)return;
        JSONObject x=findSessionById(id);
        long last=Math.max(x==null?0:sessLastId(x),id==chatSessionId?lastMsgId:0);
        Long old=seenLastBySession().get(id);
        if(old==null||last>old){seenLastBySession().put(id,last);saveSeenLastBySession();}
        if(newChatSessionIds.remove(id))sigChatScope="";
        unreadChat=newChatSessionIds.size();
    }
    /** 按服务器列表重算各会话新消息：眼前正在看的会话不标，其他（含总聊天）有新就红标。 */
    void refreshNewChatSessions(boolean firstLoad){
        boolean viewing="chat".equals(section)||"discuss".equals(section);
        boolean changed=false;
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(!sessionKindMatchesObj("chat",x))continue;
            int id=x.optInt("id");long last=sessLastId(x);
            boolean viewingThis=viewing&&id==chatSessionId;
            Long seen=seenLastBySession().get(id);
            if(seen==null){
                // 首次见到：启动首拉只建水位不报旧消息；之后新出现的有消息会话算新
                seenLastBySession().put(id,firstLoad||viewingThis?last:0L);
                seen=seenLastBySession().get(id);changed=true;
            }
            boolean hasNew=ChatMode.sessionHasNew(last,seen,viewingThis);
            if(hasNew&&newChatSessionIds.add(id))changed=true;
            if(!hasNew&&newChatSessionIds.remove(id))changed=true;
            if(viewingThis&&last>seen){seenLastBySession().put(id,last);changed=true;}
        }
        if(changed){saveSeenLastBySession();sigChatScope="";}
        unreadChat=newChatSessionIds.size();
    }
    /** 已有最新总分工会话 id（按最后消息/更新时间）；没有返回 0。 */
    int latestTotalDivisionSessionId(){
        JSONObject best=null;
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(!isTotalDivisionSessionObj(x))continue;
            // 测试会话不占用总分工入口（老板曾被带进真测会话）
            if(ChatMode.isTestSessionTitle(x.optString("title")))continue;
            if(best==null){best=x;continue;}
            boolean xHas=x.optInt("item_count")>0||sessLastId(x)>0;
            boolean bHas=best.optInt("item_count")>0||sessLastId(best)>0;
            if(xHas&&!bHas){best=x;continue;}
            if(xHas==bHas&&(sessLastId(x)>sessLastId(best)
                ||(sessLastId(x)==sessLastId(best)
                    &&clean(x,"updated_at").compareTo(clean(best,"updated_at"))>0)))best=x;}
        if(best!=null)return best.optInt("id");
        int known=0;
        for(int v:knownTotalDivisionIds())
            // 本地记录只在服务器还没列出时临时可用；已列出的普通/测试项目绝不当入口
            if(!deletedSessionIds.contains(v)&&findSessionById(v)==null)
                known=Math.max(known,v);
        return known;
    }
    void clearPendingReply(){
        pendingReplyToId=0;pendingReplySessionId=0;pendingReplyName="";
        pendingReplyTaskId=0;pendingReplyTaskName="";
    }
    void loadChatMode(){
        // 模式只按会话记 + kind 强绑定：总分工会话强制总分工；
        // 非总分工会话存的总分工回普通，新建/历史会话没记过默认普通，不串话
        String saved=prefs().getString(ChatMode.storageKey(serverMode,chatSessionId),null);
        chatMode=ChatMode.resolveModeForSession(saved,isTotalDivisionSession(chatSessionId));
        discussionStarted=false;
        localDiscussionActive=false;clearPendingReply();
    }
    void saveChatMode(){
        chatMode=ChatMode.normalize(chatMode);
        prefs().edit()
            .putString(ChatMode.storageKey(serverMode,chatSessionId),chatMode)
            .apply();
    }
    String currentPartition(){return ChatMode.partitionForMode(chatMode);}
    /** 服务器分区字段兼容：partition/channel/mode/chat_mode/type 等 + 布尔/讨论id。 */
    String explicitPartitionOf(JSONObject m){
        if(m==null)return null;
        // 分区单轨优先级：partition>channel>chat_mode>mode>message_mode>
        // discussion_partition>type>message_type>category，低优先级字段不能压高优先级
        String v=ChatMode.explicitPartitionPriority(clean(m,"partition"),clean(m,"channel"),
            clean(m,"chat_mode"),clean(m,"mode"),clean(m,"message_mode"),
            clean(m,"discussion_partition"),clean(m,"type"),clean(m,"message_type"),
            clean(m,"category"));
        if(v!=null)return v;
        if(m.optBoolean("is_discussion")||m.optBoolean("discussion_active")
                ||m.optBoolean("in_discussion"))return ChatMode.PARTITION_DISCUSSION;
        if(m.optLong("discussion_id")>0||m.optLong("discussionId")>0
                ||m.optLong("topic_id")>0)return ChatMode.PARTITION_DISCUSSION;
        JSONObject disc=m.optJSONObject("discussion");
        if(disc!=null&&disc.optLong("id")>0)return ChatMode.PARTITION_DISCUSSION;
        return null;
    }
    String partitionOf(JSONObject m){
        if(m==null)return ChatMode.PARTITION_NORMAL;
        // 服务器字段为准，本地缓存分区只作字段缺失时兜底（防旧缓存串话）
        String explicit=explicitPartitionOf(m);
        if(explicit!=null)return explicit;
        String stored=m.optString("_partition","");
        if(ChatMode.PARTITION_DISCUSSION.equals(stored)||ChatMode.PARTITION_NORMAL.equals(stored)
                ||ChatMode.PARTITION_TOTAL_DIVISION.equals(stored)
                ||ChatMode.PARTITION_REPORT.equals(stored))
            return stored;
        return ChatMode.classifyPartition(clean(m,"body"),explicit,localDiscussionActive);
    }
    boolean visibleInCurrentPartition(JSONObject m){
        return currentPartition().equals(partitionOf(m));
    }
    void updateChatPartitionUi(){
        if(chatPartNormalBtn==null||chatPartDiscussBtn==null)return;
        int normal=0,discuss=0,total=0;
        for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);if(m==null)continue;
            String part=partitionOf(m);
            if(ChatMode.PARTITION_DISCUSSION.equals(part))discuss++;
            else if(ChatMode.PARTITION_TOTAL_DIVISION.equals(part))total++;
            else if(ChatMode.PARTITION_NORMAL.equals(part))normal++;}
        String part=currentPartition();
        boolean inNormal=ChatMode.PARTITION_NORMAL.equals(part);
        boolean inDiscuss=ChatMode.PARTITION_DISCUSSION.equals(part);
        boolean inTotal=ChatMode.PARTITION_TOTAL_DIVISION.equals(part);
        chatPartNormalBtn.setText("普通聊天"+(normal>0?" "+normal+"条":""));
        chatPartDiscussBtn.setText("讨论专区"+(discuss>0?" "+discuss+"条":""));
        if(chatPartTotalBtn!=null)chatPartTotalBtn.setText("⚑ 总分工"+(total>0?" "+total:""));
        // 三分区只高亮当前一个：总分工时普通按钮不再假装选中
        Button[] btns={chatPartNormalBtn,chatPartDiscussBtn,chatPartTotalBtn};
        boolean[] sels={inNormal,inDiscuss,inTotal};
        for(int i=0;i<btns.length;i++){if(btns[i]==null)continue;
            btns[i].setBackground(new RippleDrawable(ColorStateList.valueOf(UiTokens.OVERLAY_ON_DARK),
                bg(sels[i]?UiTokens.ON_PRIMARY:(UiTokens.headerChip(dark)),999,0),bg(UiTokens.MASK,999,0)));
            btns[i].setTextColor(sels[i]?UiTokens.PRIMARY_DARK:UiTokens.ON_PRIMARY);}
        if(chatInput!=null)chatInput.setHint("");
        updateDiscussChrome(); // 面包屑/发送目标随分区同步
    }
    /** 切分区只切查看/发送模式，不发送废话；总分工/普通/讨论都走模式与会话强绑定。 */
    void selectChatPartition(String partition){
        if(ChatMode.PARTITION_TOTAL_DIVISION.equals(partition)){
            selectChatMode(ChatMode.TOTAL_DIVISION);return;
        }
        if(ChatMode.PARTITION_DISCUSSION.equals(partition)){
            selectChatMode(ChatMode.DISCUSS);return;
        }
        // 普通分区：讨论/总分工模式回普通（总分工会话先切回总聊天，见 selectChatMode）
        if(ChatMode.DISCUSS.equals(chatMode)||ChatMode.TOTAL_DIVISION.equals(chatMode)
                ||isTotalDivisionSession(chatSessionId)){
            selectChatMode(ChatMode.NORMAL);return;
        }
        updateChatModeTitle();renderChatModes();updateChatPartitionUi();
        if(!"chat".equals(section))showPage("chat");else renderChatFull(true);
    }
    /** 讨论区顶栏状态：标题/操作行随入口切换。 */
    /** 当前在聊天/讨论区时，入口与会话模式保持一致（切历史会话不串区）。 */
    void syncSectionToPartition(){
        if(!"chat".equals(section)&&!"discuss".equals(section))return;
        section=ChatMode.PARTITION_DISCUSSION.equals(currentPartition())?"discuss":"chat";
        refreshNavSel();updateDiscussChrome();
    }
    String desiredChannel(){return ChatMode.channelForMode(chatMode);}
    /** 切聊天/讨论按服务器 channel 重拉：默认普通不混讨论，讨论只看 discussion。 */
    void reloadChatChannelIfNeeded(){
        String want=desiredChannel();
        if(want.equals(loadedChannel))return;
        // 普通/讨论各自保留稳定快照，切换先显示缓存再增量同步，不闪空
        saveChatCache();
        seqMessages++;fetchingMessages=false;
        restoreChatCache(chatSessionId,want);
        sigFiles="";
        if(!token.isEmpty())fetchMessages();
    }
    void fetchOverview(){
        if(token.isEmpty()||fetchingOverview)return;
        fetchingOverview=true;
        final int seq=++seqOverview;final String modeAtStart=serverMode;
        Net.api(server(),token,"GET","overview&lite=1",null,(d,e,ch)->{
            if(seq!=seqOverview||!modeAtStart.equals(serverMode)){fetchingOverview=false;return;}
            if(d!=null&&d.optBoolean("ok")){
                fetchingOverview=false;overviewData=d;overviewAt=System.currentTimeMillis();
                updateBossStatus();sigOverview="";renderOverview();return;
            }
            // 兼容 boss_overview 命名
            Net.api(server(),token,"GET","boss_overview",null,(d2,e2,ch2)->{
                fetchingOverview=false;
                if(seq!=seqOverview||!modeAtStart.equals(serverMode))return;
                if(d2!=null&&d2.optBoolean("ok")){
                    overviewData=d2;overviewAt=System.currentTimeMillis();
                    updateBossStatus();sigOverview="";renderOverview();
                }
            });
        });
    }
    JSONObject overviewRoot(){
        if(overviewData==null)return null;
        JSONObject r=overviewData.optJSONObject("overview");
        if(r==null)r=overviewData.optJSONObject("boss_overview");
        return r==null?overviewData:r;
    }
    String overviewNames(JSONArray a,int max){
        java.util.List<String> names=new java.util.ArrayList<>();
        if(a!=null)for(int i=0;i<a.length()&&names.size()<max;i++){
            Object v=a.opt(i);
            if(v instanceof JSONObject){
                String n=clean((JSONObject)v,"name");
                if(n.isEmpty())n=clean((JSONObject)v,"member_name");
                if(!n.isEmpty())names.add(n);
            }else if(v!=null&&!"null".equals(String.valueOf(v)))names.add(String.valueOf(v));
        }
        return String.join("、",names);
    }
    /** 状态条优先服务器 overview：pending/讨论/频道计数/拆分/最新汇报/待拍板。 */
    String overviewBossText(){
        JSONObject r=overviewRoot();if(r==null)return null;
        // 待回复成员
        java.util.List<String> pendingNames=new java.util.ArrayList<>();
        int pendingTotal=0;
        JSONArray mems=r.optJSONArray("members");
        if(mems!=null)for(int i=0;i<mems.length();i++){JSONObject m=mems.optJSONObject(i);if(m==null)continue;
            int pc=m.optInt("pending_mentions",m.optInt("pending",m.optInt("pending_count",m.optInt("unread",0))));
            if(pc>0){pendingTotal+=pc;String n=clean(m,"name");if(!n.isEmpty())pendingNames.add(n+"×"+pc);}}
        JSONArray pendArr=r.optJSONArray("pending_members");
        if(pendArr!=null&&pendingNames.isEmpty()){
            String names=overviewNames(pendArr,5);
            if(!names.isEmpty())pendingNames.add(names);
            pendingTotal=Math.max(pendingTotal,pendArr.length());
        }
        pendingTotal=Math.max(pendingTotal,r.optInt("pending_total",r.optInt("pending_count",0)));
        // 活跃讨论
        String discussText="未在讨论";
        JSONObject ad=r.optJSONObject("active_discussion");
        if(ad==null)ad=r.optJSONObject("discussion");
        if(ad!=null&&!"closed".equals(ad.optString("status"))&&!"stopped".equals(ad.optString("status"))){
            String topic=clean(ad,"topic");if(topic.isEmpty())topic=clean(ad,"title");
            String who=overviewNames(ad.optJSONArray("participants"),5);
            discussText="讨论中"+(topic.isEmpty()?"":"「"+topic+"」")+(who.isEmpty()?"":" · "+who);
        }else if(r.optBoolean("active_discussion"))discussText="讨论中";
        // 频道计数
        JSONObject counts=r.optJSONObject("channel_counts");
        String countText=counts==null?"":" · 聊天"+counts.optInt("chat")
            +" 讨论"+counts.optInt("discussion")+" 汇报"+counts.optInt("report");
        // 拆分进度
        String splitText="";
        JSONObject split=r.optJSONObject("split");
        if(split==null){JSONArray sp=r.optJSONArray("splits");
            if(sp!=null&&sp.length()>0)split=sp.optJSONObject(0);}
        if(split!=null){
            String st=clean(split,"display_status");
            if(st.isEmpty())st=clean(split,"status_label");
            if(st.isEmpty())st=clean(split,"status");
            if(!st.isEmpty())splitText=" · 拆分："+st;
        }
        // 最新汇报 + 待拍板
        String latestText="";
        JSONArray latest=r.optJSONArray("latest_reports");
        JSONObject firstReport=latest!=null&&latest.length()>0?latest.optJSONObject(0)
            :r.optJSONObject("latest_report");
        if(firstReport!=null){
            String t=clean(firstReport,"title");
            if(t.isEmpty())t=ReportCenter.titleOf(clean(firstReport,"body"),"");
            String who=clean(firstReport,"name");
            if(!t.isEmpty())latestText="最终结果："+(who.isEmpty()?"":who+" · ")+t;
        }
        int decisions=0;String decisionTitle="";
        JSONArray decArr=r.optJSONArray("pending_decisions");
        if(decArr!=null){decisions=decArr.length();
            if(decisions>0&&decArr.optJSONObject(0)!=null){
                decisionTitle=clean(decArr.optJSONObject(0),"title");
                if(decisionTitle.isEmpty())
                    decisionTitle=ReportCenter.titleOf(clean(decArr.optJSONObject(0),"body"),"");}}
        decisions=Math.max(decisions,r.optInt("pending_decisions_count",0));
        if(reportSnapshotReady&&serverMode.equals(reportSnapshotMode)){
            // 状态条待拍板与汇报页待拍板列表同一口径，服务器计数不另报。
            decisions=0;decisionTitle="";
            for(JSONObject item:reportSnapshot())if(reportBossPendingOf(item)){
                decisions++;
                if(decisionTitle.isEmpty())decisionTitle=ReportCenter.displayTitle(
                    item.optString("title"),item.optString("body"));
            }
        }else if(ReportCenter.isTestSyncText(decisionTitle))decisionTitle="";
        return "待回复："+(pendingTotal>0?pendingTotal+" 条"
                +(pendingNames.isEmpty()?"":"（"+String.join("、",pendingNames)+"）"):"无")
            +" · "+discussText+countText
            +"\n"+(latestText.isEmpty()?"最终结果：看汇报页":latestText)
            +splitText+" · 待拍板 "+decisions
            +(decisionTitle.isEmpty()?"":"「"+decisionTitle+"」");
    }
    void updateDiscussChrome(){
        boolean inDiscuss="discuss".equals(section)
            ||ChatMode.PARTITION_DISCUSSION.equals(currentPartition());
        if(discussActionRow!=null)discussActionRow.setVisibility(inDiscuss?View.VISIBLE:View.GONE);
        String sessionLabel=chatSessionId<=0?"总聊天":chatScopeLabel(chatSessionId);
        if(chatPageTitle!=null)chatPageTitle.setText(ChatMode.breadcrumb(
            inDiscuss?"讨论":"聊天",sessionLabel,currentPartition()));
        if(sendTargetBar!=null)sendTargetBar.setText(ChatMode.sendTargetLabel(
            sessionLabel,currentPartition(),chatMode,
            pendingReplyToId>0&&pendingReplySessionId==chatSessionId?pendingReplyName:""));
        updateBossStatus();
    }
    /** 老板视角状态条文案：收到/讨论/进度/卡点负责人/最终结果/待拍板。 */
    String bossStatusText(){
        if(overviewData!=null&&System.currentTimeMillis()-overviewAt<20000){
            String t=overviewBossText();
            if(t!=null&&!t.isEmpty())return t;
        }
        int total=0,on=0;java.util.List<String> busyNames=new java.util.ArrayList<>();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            boolean assistant=m!=null&&m.optInt("id")==2;
            if(!assistant&&!isStatusMember(m))continue;total++;
            if(presenceReachable(m)||PresenceControl.isBusy(m))on++;
            if(PresenceControl.isBusy(m))busyNames.add(memberDisplayName(m));}
        java.util.Set<String> discussNames=new java.util.LinkedHashSet<>();
        for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);if(m==null)continue;
            if(ChatMode.PARTITION_DISCUSSION.equals(partitionOf(m))
                    &&!ownerName.equals(clean(m,"name"))&&!clean(m,"name").isEmpty())
                discussNames.add(memberDisplayName(m.optInt("member_id"),clean(m,"name")));}
        int doing=0,blocked=0,pending=0;String blockedOwner="";
        JSONObject curSess=findSessionById(chatSessionId);
        if(curSess!=null)pending=Math.max(pending,curSess.optInt("pending_reply"));
        for(int i=0;i<tasks.length();i++){JSONObject t=tasks.optJSONObject(i);if(t==null)continue;
            if(chatSessionId>0&&t.has("session_id")&&!t.isNull("session_id")&&t.optInt("session_id")!=chatSessionId)continue;
            String st=t.optString("status");
            if("doing".equals(st)||"processing".equals(st))doing++;
            else if("blocked".equals(st)||"failed".equals(st)){blocked++;
                if(blockedOwner.isEmpty())blockedOwner=clean(t,"assignee_name");}
            else if(!"done".equals(st)&&!"completed".equals(st))pending++;}
        int needDecision=0;
        for(JSONObject item:reportSnapshot())
            if(reportBossPendingOf(item))needDecision++;
        boolean discussing=localDiscussionActive||"active".equals(chatDiscussionStatus);
        String whoDiscuss=discussing
            ?(busyNames.isEmpty()?(discussNames.isEmpty()?"等待成员回复":String.join("、",discussNames))
                :String.join("、",busyNames)+" 忙碌中")
            :"未在讨论";
        return "收到：员工在线 "+on+"/"+total+"（含助理） · 讨论："+whoDiscuss
            +"\n进度：进行中 "+doing+" · 待处理 "+pending
            +" · 卡点 "+blocked+(blocked>0&&!blockedOwner.isEmpty()?"（"+blockedOwner+"负责）":"")
            +" · 最终结果：汇报未读 "+reportUnreadCount()+" · 待拍板 "+needDecision;
    }
    void updateBossStatus(){
        if(bossStatusBar==null)return;
        // 状态条只在聊天/讨论头可见；重算要扫总览+汇报快照，节流合并突发回调
        long now=System.currentTimeMillis();
        if(!PerfLogic.bossStatusDue(section,now,lastBossStatusAt))return;
        lastBossStatusAt=now;
        String t=bossStatusText();
        if(!t.equals(bossStatusBar.getText().toString()))bossStatusBar.setText(t);
    }
    void updateChatModeTitle(){
        if(chatTitle!=null)chatTitle.setText(ChatMode.title(chatMode));
        if(chatModeBtn!=null)chatModeBtn.setText(ChatMode.compactButtonText(chatMode));
        renderChatScopeChips();updateDiscussChrome();
    }
    void showChatTools(){
        String follow=autoFollow?"自动跟随最新：开（点关）":"自动跟随最新：关（点开）";
        new AlertDialog.Builder(this,dlgTheme()).setTitle("聊天工具")
        .setItems(new String[]{"搜索聊天","清理聊天","去最新对话",follow,"批准通过","停止全部对话"},(d,w)->{
            if(w==0){chatSearchRow.setVisibility(View.VISIBLE);chatSearch.requestFocus();}
            else if(w==1)showChatClear();
            else if(w==2){setChatPinned(false);
                if(latestChatSessionId!=0&&latestChatSessionId!=chatSessionId)switchChatSession(latestChatSessionId,false);
                showPage("chat");scrollChatBottom();}
            else if(w==3){autoFollow=!autoFollow;prefs().edit().putBoolean("chat_auto_follow",autoFollow).apply();
                if(autoFollow)setChatPinned(false);
                toast(autoFollow?"有新消息自动切到最新对话":"已关自动跟随，新消息只提醒");
                if(autoFollow)fetchSessions();}
            else if(w==4)confirmApprove();
            else confirmStopAll();
        }).show();
    }
    void showChatPanel(){
        if(chatScroll!=null)savedChatScrollY=chatScroll.getScrollY();
        ScrollView panelScroll=new ScrollView(this);panelScroll.setFillViewport(false);
        LinearLayout panel=new LinearLayout(this);panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18),dp(16),dp(18),dp(18));panel.setBackground(bg(CARD,24,LINE));
        panelScroll.addView(panel,new ScrollView.LayoutParams(-1,-2));
        chatTitle=tv(ChatMode.title(chatMode),20,TEXT,true);
        chatTitle.setSingleLine(false);chatTitle.setMaxLines(2);chatTitle.setEllipsize(null);
        chatTitle.setAutoSizeTextTypeUniformWithConfiguration(17,20,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        panel.addView(chatTitle,new LinearLayout.LayoutParams(-1,-2));
        TextView meta=tv(ChatMode.panelMeta(serverName()),12.5f,SUB,false);
        meta.setSingleLine(false);meta.setMaxLines(2);meta.setEllipsize(null);meta.setPadding(0,dp(6),0,dp(10));
        panel.addView(meta);
        chatStatus=tv("",13,TEXT,true);
        chatStatus.setSingleLine(false);chatStatus.setMaxLines(2);chatStatus.setEllipsize(null);
        chatStatus.setPadding(dp(12),dp(10),dp(12),dp(10));chatStatus.setBackground(bg(INPUT,16,LINE));
        panel.addView(chatStatus,new LinearLayout.LayoutParams(-1,-2));renderChatStatus();
        TextView modeLabel=tv("聊天模式",13,SUB,true);modeLabel.setPadding(0,dp(14),0,dp(8));panel.addView(modeLabel);
        chatModeRow=hbox();panel.addView(chatModeRow,new LinearLayout.LayoutParams(-1,dp(52)));renderChatModes();
        TextView actionLabel=tv("对话操作",13,SUB,true);actionLabel.setPadding(0,dp(14),0,dp(8));panel.addView(actionLabel);
        LinearLayout actions=hbox();
        Button hist=pill("项目",INPUT,TEXT);hist.setTextSize(UiTokens.textSize(14f));hist.setSingleLine(true);hist.setPadding(0,0,0,0);
        hist.setOnClickListener(v->{if(chatPanelDialog!=null)chatPanelDialog.dismiss();showPage("chatSessions");});
        Button create=pill("＋新建项目",UiTokens.AMBER,UiTokens.PRIMARY_DARK);create.setTextSize(UiTokens.textSize(14f));create.setSingleLine(true);create.setPadding(0,0,0,0);
        create.setOnClickListener(v->{if(chatPanelDialog!=null)chatPanelDialog.dismiss();showCreateProject();});
        Button tools=pill("工具",INPUT,TEXT);tools.setTextSize(UiTokens.textSize(14f));tools.setSingleLine(true);tools.setPadding(0,0,0,0);
        tools.setOnClickListener(v->{if(chatPanelDialog!=null)chatPanelDialog.dismiss();showChatTools();});
        actions.addView(hist,new LinearLayout.LayoutParams(0,dp(50),1));
        LinearLayout.LayoutParams a1=new LinearLayout.LayoutParams(0,dp(50),1);a1.leftMargin=dp(8);actions.addView(create,a1);
        LinearLayout.LayoutParams a2=new LinearLayout.LayoutParams(0,dp(50),1);a2.leftMargin=dp(8);actions.addView(tools,a2);
        panel.addView(actions,new LinearLayout.LayoutParams(-1,dp(50)));
        Button close=pill("关闭",VIOLET,UiTokens.ON_PRIMARY);close.setTextSize(UiTokens.textSize(14f));
        close.setOnClickListener(v->{if(chatPanelDialog!=null)chatPanelDialog.dismiss();});
        LinearLayout.LayoutParams closeLp=new LinearLayout.LayoutParams(-1,dp(50));closeLp.topMargin=dp(14);
        panel.addView(close,closeLp);
        chatPanelDialog=new AlertDialog.Builder(this,dlgTheme()).setView(panelScroll).create();
        chatPanelDialog.setOnDismissListener(d->{
            chatPanelDialog=null;
            if(chatScroll!=null)chatScroll.post(()->chatScroll.scrollTo(0,savedChatScrollY));
        });
        chatPanelDialog.show();
        if(chatPanelDialog.getWindow()!=null){
            Window w=chatPanelDialog.getWindow();
            w.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
            WindowManager.LayoutParams lp=w.getAttributes();
            lp.width=WindowManager.LayoutParams.MATCH_PARENT;
            lp.height=WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
            w.setBackgroundDrawable(new ColorDrawable(UiTokens.TRANSPARENT));
        }
    }
    void selectChatMode(String mode){
        if(selectingChatMode)return; // 防递归：切会话/showPage 回调里不再重入选模式
        String next=ChatMode.normalize(mode);
        boolean curTotal=isTotalDivisionSession(chatSessionId);
        int latestTotal=ChatMode.TOTAL_DIVISION.equals(next)&&!curTotal
            ?latestTotalDivisionSessionId():0;
        int action=ChatMode.selectModeAction(next,curTotal,latestTotal>0);
        if(chatPanelDialog!=null)chatPanelDialog.dismiss();
        selectingChatMode=true;
        try{
            if(action==ChatMode.MODE_ACTION_SWITCH_TOTAL){
                // 选总分工：切到已有最新总分工会话，switch 里 loadChatMode 强制总分工
                switchChatSession(latestTotal,true);
                chatMode=ChatMode.TOTAL_DIVISION;discussionStarted=false;saveChatMode();
                updateChatModeTitle();renderChatModes();updateChatPartitionUi();
                if(!"chat".equals(section))showPage("chat");else renderChatFull(true);
                reloadChatChannelIfNeeded();return;
            }
            if(action==ChatMode.MODE_ACTION_CREATE_TOTAL){
                // 没有总分工会话：新建专属会话再切（防重复建，createSession 内有在途锁）
                if(creatingTotalDivisionSession){toast("正在新建总分工会话，请稍等");return;}
                chatMode=ChatMode.TOTAL_DIVISION;discussionStarted=false;
                pendingProjectTitle=""; // 总分工会话不带旧项目名，避免建成同名空项目
                updateChatModeTitle();renderChatModes();updateChatPartitionUi();
                createSession(ChatMode.TOTAL_DIVISION,false);
                return;
            }
            if(action==ChatMode.MODE_ACTION_SWITCH_GENERAL){
                // 在总分工会话选非总分工：先切回总聊天(0)，再在总聊天设模式，普通消息不进总分工会话
                switchChatSession(0,true);
            }
            if(!next.equals(chatMode))discussionStarted=ChatMode.DISCUSS.equals(next)
                &&(localDiscussionActive||"active".equals(chatDiscussionStatus));
            chatMode=next;saveChatMode();updateChatModeTitle();renderChatModes();updateChatPartitionUi();
            // 模式与独立入口对齐：选讨论进讨论区，选其他模式回聊天区，不冲突
            String target=ChatMode.DISCUSS.equals(next)?"discuss":"chat";
            if(!target.equals(section))showPage(target);else renderChatFull(true);
            reloadChatChannelIfNeeded();
        }finally{selectingChatMode=false;}
    }
    void renderChatModes(){
        updateChatModeTitle();
        if(chatModeRow==null)return;
        String msig=dark+"|"+chatMode;
        if(chatModesRow==chatModeRow&&msig.equals(chatModesSig))return;
        chatModesRow=chatModeRow;chatModesSig=msig;
        chatModeRow.removeAllViews();
        String[][] panelModes=ChatMode.panelModes(); // 总分工单入口：弹窗不重复设总分工
        for(int i=0;i<panelModes.length;i++){final String[] mo=panelModes[i];boolean sel=mo[0].equals(chatMode);
            Button b=pill(mo[1],sel?VIOLET:INPUT,sel?UiTokens.ON_PRIMARY:TEXT);
            b.setTextSize(UiTokens.textSize(13f));b.setSingleLine(true);b.setPadding(0,0,0,0);
            b.setAutoSizeTextTypeUniformWithConfiguration(11,13,1,android.util.TypedValue.COMPLEX_UNIT_SP);
            b.setOnClickListener(v->selectChatMode(mo[0]));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(52),1);if(i>0)lp.leftMargin=dp(5);
            chatModeRow.addView(b,lp);}
    }
    // 语音直发：系统识别可用优先；不可用/失败走电脑服务器语音队列（待迁移转写，不走 Cloudflare）。
    android.speech.SpeechRecognizer voiceRec; AlertDialog voiceDlg;
    volatile boolean voiceRecording=false, voiceCancelled=false;
    android.media.AudioRecord voiceRecorder; Thread voiceThread;
    void startVoiceSend(){
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},1003);
            toast("请允许麦克风权限，允许后再点语音");return;}
        if(token==null||token.length()<16){toast("先填群主令牌再用语音");return;}
        if(android.speech.SpeechRecognizer.isRecognitionAvailable(this))startSystemVoice();
        else startServerVoice();
    }
    boolean voiceReplyMode=false;
    void voiceSendText(String t,int sid,String mode){
        t=t==null?"":t.trim();if(t.isEmpty()){toast("没识别到内容，请重试");return;}
        if(voiceReplyMode){voiceReplyMode=false;handleVoiceCommand(t);return;}
        boolean starts=ChatMode.startsDiscussion(mode,t,discussionStarted);
        String out=ChatMode.outgoingMessage(mode,t,discussionStarted);
        if(starts&&sid==chatSessionId)discussionStarted=true;
        final String ft=t;
        sendGroupChat(out,sid,mode,()->toast("语音发送失败："+ft));
        toast("已语音发送："+t);scrollChatBottom();
    }
    void voiceFail(String msg){
        if(voiceDlg!=null){try{voiceDlg.dismiss();}catch(Exception ignored){}voiceDlg=null;}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("语音识别失败")
            .setMessage(msg+"\n\n可重试，或打字发送。")
            .setPositiveButton("重试",(d,w)->startVoiceSend()).setNegativeButton("取消",null).show();
    }
    void startSystemVoice(){
        final int sid=chatSessionId;final String mode=chatMode;
        if(voiceRec!=null){try{voiceRec.destroy();}catch(Exception ignored){}}
        voiceRec=android.speech.SpeechRecognizer.createSpeechRecognizer(this);
        TextView st=tv("🎤 正在听…说完自动发送到当前项目",15,TEXT,true);st.setPadding(dp(20),dp(16),dp(20),dp(16));
        voiceDlg=new AlertDialog.Builder(this,dlgTheme()).setTitle("语音发送").setView(st)
            .setNegativeButton("取消",(d,w)->{try{voiceRec.cancel();}catch(Exception ignored){}}).create();
        voiceRec.setRecognitionListener(new android.speech.RecognitionListener(){
            public void onReadyForSpeech(android.os.Bundle b){st.setText("🎤 正在听…请说话");}
            public void onBeginningOfSpeech(){st.setText("🎤 识别中…");}
            public void onRmsChanged(float v){}
            public void onBufferReceived(byte[] b){}
            public void onEndOfSpeech(){st.setText("识别完成，正在发送…");}
            public void onError(int e){
                // 系统识别临场失败也自动切服务器录音，不让用户卡住
                if(voiceDlg!=null)voiceDlg.dismiss();
                toast("系统识别不可用，改用电脑服务器语音队列");
                startServerVoice();}
            public void onResults(android.os.Bundle b){
                if(voiceDlg!=null)voiceDlg.dismiss();
                java.util.ArrayList<String> r=b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                voiceSendText(r==null||r.isEmpty()?"":r.get(0),sid,mode);}
            public void onPartialResults(android.os.Bundle b){
                java.util.ArrayList<String> r=b.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION);
                if(r!=null&&!r.isEmpty())st.setText("🎤 "+r.get(0));}
            public void onEvent(int e,android.os.Bundle b){}
        });
        android.content.Intent it=new android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        it.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        it.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE,"zh-CN");
        it.putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS,true);
        voiceDlg.show();
        try{voiceRec.startListening(it);}catch(Exception e){if(voiceDlg!=null)voiceDlg.dismiss();startServerVoice();}
    }
    void startServerVoice(){
        if(voiceRecording){toast("正在录音");return;}
        final int sid=chatSessionId;final String mode=chatMode;
        voiceCancelled=false;voiceRecording=true;
        TextView st=tv("🎤 录音中…说完点「说完发送」，最长15秒",15,TEXT,true);
        st.setPadding(dp(20),dp(16),dp(20),dp(16));
        voiceDlg=new AlertDialog.Builder(this,dlgTheme()).setTitle("语音发送（电脑服务器队列·待迁移）").setView(st)
            .setPositiveButton("说完发送",null)
            .setNegativeButton("取消",(d,w)->{voiceCancelled=true;voiceRecording=false;})
            .create();
        voiceDlg.setOnShowListener(d->{
            android.widget.Button b=voiceDlg.getButton(AlertDialog.BUTTON_POSITIVE);
            if(b!=null)b.setOnClickListener(v->{voiceRecording=false;st.setText("正在提交电脑服务器语音队列…");b.setEnabled(false);});
        });
        voiceDlg.show();
        voiceThread=new Thread(()->{
            ByteArrayOutputStream pcm=new ByteArrayOutputStream();
            android.media.AudioRecord rec=null;String err=null;
            try{
                int rate=16000;
                int min=android.media.AudioRecord.getMinBufferSize(rate,
                    android.media.AudioFormat.CHANNEL_IN_MONO,android.media.AudioFormat.ENCODING_PCM_16BIT);
                if(min<=0)throw new Exception("录音设备不可用");
                rec=new android.media.AudioRecord(android.media.MediaRecorder.AudioSource.MIC,rate,
                    android.media.AudioFormat.CHANNEL_IN_MONO,android.media.AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min,rate));
                voiceRecorder=rec;
                if(rec.getState()!=android.media.AudioRecord.STATE_INITIALIZED)
                    throw new Exception("麦克风初始化失败，请检查权限");
                rec.startRecording();
                byte[] buf=new byte[3200];long t0=System.currentTimeMillis();
                while(voiceRecording&&!voiceCancelled&&System.currentTimeMillis()-t0<15000){
                    int n=rec.read(buf,0,buf.length);
                    if(n>0)pcm.write(buf,0,n);
                    else if(n<0)throw new Exception("录音读取失败（"+n+"）");
                    long sec=(System.currentTimeMillis()-t0)/1000;
                    handler.post(()->{if(voiceDlg!=null&&voiceDlg.isShowing()&&voiceRecording)
                        st.setText("🎤 录音中 "+sec+" 秒…说完点「说完发送」");});
                }
            }catch(Exception e){err=e.getMessage();}
            finally{
                voiceRecording=false;
                try{if(rec!=null){try{rec.stop();}catch(Exception ignored){}rec.release();}}catch(Exception ignored){}
                voiceRecorder=null;
            }
            if(voiceCancelled){handler.post(()->{if(voiceDlg!=null)voiceDlg.dismiss();toast("已取消语音");});return;}
            if(err!=null){final String fe=err;handler.post(()->voiceFail(fe));return;}
            if(pcm.size()<3200){handler.post(()->voiceFail("录音太短，没听清"));return;}
            handler.post(()->{if(voiceDlg!=null&&voiceDlg.isShowing())st.setText("正在提交电脑服务器语音队列…");});
            try{
                String text=serverAsr(wavBytes(pcm.toByteArray(),16000));
                handler.post(()->{
                    if(voiceDlg!=null)voiceDlg.dismiss();
                    if(text==null||text.trim().isEmpty())voiceFail("服务器没听清，再说一次");
                    else voiceSendText(text,sid,mode);});
            }catch(Exception e){
                final String fe=e.getMessage()==null?"服务器识别失败":e.getMessage();
                handler.post(()->voiceFail(fe));
            }
        });
        voiceThread.start();
    }
    byte[] wavBytes(byte[] pcm,int rate)throws Exception{
        ByteArrayOutputStream o=new ByteArrayOutputStream();
        int byteRate=rate*2;
        o.write("RIFF".getBytes("US-ASCII"));writeLe32(o,36+pcm.length);
        o.write("WAVEfmt ".getBytes("US-ASCII"));writeLe32(o,16);
        writeLe16(o,1);writeLe16(o,1);writeLe32(o,rate);writeLe32(o,byteRate);
        writeLe16(o,2);writeLe16(o,16);
        o.write("data".getBytes("US-ASCII"));writeLe32(o,pcm.length);o.write(pcm);
        return o.toByteArray();
    }
    void writeLe16(ByteArrayOutputStream o,int v){o.write(v&255);o.write((v>>8)&255);}
    void writeLe32(ByteArrayOutputStream o,int v){o.write(v&255);o.write((v>>8)&255);o.write((v>>16)&255);o.write((v>>24)&255);}
    String serverAsr(byte[] wav)throws Exception{
        // v2.9.14：语音识别改走电脑服务器队列，明确标注待迁移；
        // 不再上传 Cloudflare Whisper。队列返回文本才发送，入队未转写明示不冒充。
        JSONObject body=new JSONObject();
        body.put("audio_b64",android.util.Base64.encodeToString(wav,android.util.Base64.NO_WRAP));
        body.put("format","wav");body.put("language","zh");
        body.put("session_id",chatSessionId);body.put("mode",chatMode);
        byte[] data=body.toString().getBytes("UTF-8");
        String[] urls={
            PC_SERVER+"/api.php?action=voice_queue",
            PC_SERVER+"/api.php?action=voice_transcribe"};
        String last=null;
        for(String u:urls){
            java.net.HttpURLConnection c=null;
            try{
                c=(java.net.HttpURLConnection)new java.net.URL(u).openConnection();
                c.setConnectTimeout(15000);c.setReadTimeout(60000);
                c.setRequestMethod("POST");c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/json");
                c.setRequestProperty("Authorization","Bearer "+token);
                c.setRequestProperty("User-Agent","Mozilla/5.0 (Linux; Android) "+BuildVersion.ua("MuseCenter"));
                try(OutputStream os=c.getOutputStream()){os.write(data);}
                int code=c.getResponseCode();
                InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
                String resp=readAll(is);
                JSONObject d=new JSONObject(resp);
                if(code==200&&d.optBoolean("ok")){
                    String text=d.optString("text","").trim();
                    if(!text.isEmpty())return text;
                    throw new Exception("已提交电脑服务器语音队列，待迁移转写完成后再发送"
                        +"（未走 Cloudflare）"+(d.optString("msg").isEmpty()?"":"："+d.optString("msg")));
                }
                last="电脑服务器语音队列返回 "+code+"："
                    +d.optString("msg",d.optString("error",
                        resp.length()>120?resp.substring(0,120):resp));
                if(code!=404&&code!=501)break;
            }catch(Exception e){
                last=e.getMessage();
                if(last!=null&&last.contains("已提交电脑服务器语音队列"))throw e;
            }finally{if(c!=null)c.disconnect();}
        }
        throw new Exception(last==null
            ?"电脑服务器语音队列待迁移，暂时不能转写（未走 Cloudflare）":last);
    }
    String readAll(InputStream is)throws Exception{
        if(is==null)return "";
        ByteArrayOutputStream o=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;
        try(InputStream in=is){while((n=in.read(b))>0)o.write(b,0,n);}
        return new String(o.toByteArray(),"UTF-8");
    }
    void sendGroupChat(String t){sendGroupChat(t,null);}
    void sendGroupChat(String t,Runnable onFail){sendGroupChat(t,chatSessionId,chatMode,onFail);}
    void sendGroupChat(String t,int sessionId,String mode,Runnable onFail){
        sendChatRawTo(t,sessionId,mode,null,onFail);
        JSONArray a=extMembers();java.util.List<JSONObject> hit=new java.util.ArrayList<>();
        boolean all=ChatMode.hasAllMention(t);
        for(int i=0;i<a.length();i++){JSONObject e=a.optJSONObject(i);if(e==null)continue;
            if(all||t.contains("@"+clean(e,"name")))hit.add(e);}
        if(!hit.isEmpty())callExternalMembers(hit,t,sessionId,mode);
    }
    void callExternalMembers(java.util.List<JSONObject> hit,String prompt,int sessionId,String mode){
        new Thread(()->{
            String prev="";
            for(JSONObject e:hit){
                String name=clean(e,"name"),key=decryptKey(clean(e,"key_enc"));
                if(key.isEmpty()){handler.post(()->new AlertDialog.Builder(this,dlgTheme())
                    .setTitle("外部成员「"+name+"」还没填 Key")
                    .setMessage("他是外部模型成员，需要 API Key 才能回复。去「更多 → 新增成员 → 外部模型成员」补填同名成员的 Key（只加密存本机，不上传服务器），再 @他。")
                    .setPositiveButton("知道了",null).show());continue;}
                try{
                    String sys="你是群聊成员「"+name+"」，只回有实际内容的正式回复，简洁完整。";
                    if(ChatMode.RELAY.equals(chatMode)&&!prev.isEmpty())sys+="上一位回复："+prev;
                    String reply=callOpenAi(clean(e,"url"),clean(e,"model"),key,sys,prompt,clean(e,"proxy"));
                    prev=reply;
                    final String body="【"+name+"·外部模型】"+reply;
                    // 外部成员回复回发送时那个会话/模式，中途切会话不串话
                    handler.post(()->sendChatRawTo(body,sessionId,mode,null,null));
                }catch(Exception ex){
                    final String msg=ex.getMessage()==null?"调用失败":ex.getMessage();
                    handler.post(()->toast("外部成员「"+name+"」调用失败："+msg));
                }
            }
        }).start();
    }
    String callOpenAi(String base,String model,String key,String sys,String prompt,String proxy)throws Exception{
        String url=base.trim();
        if(url.endsWith("/"))url=url.substring(0,url.length()-1);
        if(!url.endsWith("/chat/completions"))url+=url.endsWith("/v1")?"/chat/completions":"/v1/chat/completions";
        JSONObject req=new JSONObject();req.put("model",model);
        JSONArray msgs=new JSONArray();
        msgs.put(new JSONObject().put("role","system").put("content",sys));
        msgs.put(new JSONObject().put("role","user").put("content",prompt));
        req.put("messages",msgs);
        java.net.HttpURLConnection conn;
        if(proxy!=null&&!proxy.trim().isEmpty()){
            String pr=proxy.trim(); if(!pr.contains("://"))pr="http://"+pr;
            java.net.URI pu=java.net.URI.create(pr);
            java.net.Proxy.Type pt="socks5".equalsIgnoreCase(pu.getScheme())||"socks".equalsIgnoreCase(pu.getScheme())
                ?java.net.Proxy.Type.SOCKS:java.net.Proxy.Type.HTTP;
            conn=(java.net.HttpURLConnection)new java.net.URL(url).openConnection(
                new java.net.Proxy(pt,new java.net.InetSocketAddress(pu.getHost(),pu.getPort())));
        }else conn=(java.net.HttpURLConnection)new java.net.URL(url).openConnection();
        conn.setConnectTimeout(15000);conn.setReadTimeout(60000);conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type","application/json");
        conn.setRequestProperty("Authorization","Bearer "+key);
        conn.setDoOutput(true);
        try(java.io.OutputStream os=conn.getOutputStream()){os.write(req.toString().getBytes("UTF-8"));}
        int code=conn.getResponseCode();
        java.io.InputStream is=code>=200&&code<300?conn.getInputStream():conn.getErrorStream();
        StringBuilder sb=new StringBuilder();
        if(is!=null)try(java.io.BufferedReader br=new java.io.BufferedReader(new java.io.InputStreamReader(is,"UTF-8"))){
            String line;while((line=br.readLine())!=null)sb.append(line);}
        if(code<200||code>=300)throw new Exception("HTTP "+code);
        JSONObject d=new JSONObject(sb.toString());
        JSONArray ch=d.optJSONArray("choices");
        if(ch==null||ch.length()==0)throw new Exception("接口没返回内容");
        JSONObject msg=ch.optJSONObject(0).optJSONObject("message");
        String content=msg==null?"":msg.optString("content").trim();
        if(content.isEmpty())throw new Exception("接口返回空内容");
        return content;
    }
    void buildMemberPage(LinearLayout body){
        LinearLayout c=card();c.addView(ct("一键生成新成员令牌"));
        c.addView(tv("一人一令牌。生成后结果卡第一个大按钮就是「📋 复制令牌」，复制后单独发给本人、不要发群里，由他在安全录入里手填；入群指令随后复制（不含令牌）。令牌会保存在本机，之后在成员卡上随时可复制。对方连上即自动验证；规则服务器统一下发。",13,SUB,false));
        memberNameIn=new EditText(this);memberNameIn.setHint("新成员名字，如：小明");memberNameIn.setSingleLine(true);memberNameIn.setText(newMemberName);
        memberNameIn.setTextColor(TEXT);memberNameIn.setHintTextColor(SUB);memberNameIn.setPadding(dp(14),0,dp(14),0);
        memberNameIn.setBackground(bg(INPUT,16,LINE));memberNameIn.setGravity(Gravity.CENTER_VERTICAL);
        memberNameIn.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence a,int b,int c2,int d){}
            public void onTextChanged(CharSequence a,int b,int c2,int d){newMemberName=a.toString();}
            public void afterTextChanged(Editable a){}});
        LinearLayout.LayoutParams nlp=new LinearLayout.LayoutParams(-1,dp(54));nlp.topMargin=dp(12);c.addView(memberNameIn,nlp);
        memberDutyIn=new EditText(this);memberDutyIn.setHint("分工（可空），如：开发 / 调研");memberDutyIn.setSingleLine(true);memberDutyIn.setText(newMemberDuty);
        memberDutyIn.setTextColor(TEXT);memberDutyIn.setHintTextColor(SUB);memberDutyIn.setPadding(dp(14),0,dp(14),0);
        memberDutyIn.setBackground(bg(INPUT,16,LINE));memberDutyIn.setGravity(Gravity.CENTER_VERTICAL);
        memberDutyIn.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence a,int b,int c2,int d){}
            public void onTextChanged(CharSequence a,int b,int c2,int d){newMemberDuty=a.toString();}
            public void afterTextChanged(Editable a){}});
        LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(-1,dp(54));dlp.topMargin=dp(8);c.addView(memberDutyIn,dlp);
        Button gen=pill("⚡ 一键生成令牌",VIOLET,UiTokens.ON_PRIMARY);genMemberBtn=gen;gen.setOnClickListener(v->generateMember(false));
        LinearLayout.LayoutParams glp=new LinearLayout.LayoutParams(-1,dp(56));glp.topMargin=dp(10);c.addView(gen,glp);
        body.addView(c);
        LinearLayout oc=card();oc.addView(ct("🔗 官方连接成员（令牌备好，可不用）"));
        oc.addView(tv("对方走官方连接时用这个：先在 Muse 里与对方建官方连接，再在上面填他的名字，点下面按钮创建。分工自动设为「官方连接·Jarvis转发」；服务器同时自动生成专属令牌并保存在本机，成员卡上随时可复制——可以不用，需要直连时再单独发本人、不要发群。以后在成员卡点「派任务」，Jarvis 通过官方连接转发、结果同步回群。",13,SUB,false));
        Button og=pill("＋ 创建官方连接成员",UiTokens.TEAL,UiTokens.ON_PRIMARY);genOfficialBtn=og;og.setOnClickListener(v->generateMember(true));
        LinearLayout.LayoutParams ogl=new LinearLayout.LayoutParams(-1,dp(56));ogl.topMargin=dp(10);oc.addView(og,ogl);
        body.addView(oc);
        LinearLayout xc=card();xc.addView(ct("🤖 外部模型成员（API / CLI 思路）"));
        xc.addView(tv("借鉴叠号：外部模型走 OpenAI 兼容 API 进群。填名字、API 地址、模型名和 Key 后保存到本机；Key 用 AndroidKeyStore 加密存手机私有存储，不上传服务器、不写日志。群聊 @他的名字，App 直接调 API，回复以「【名字·外部模型】」发回群里。没填 Key 会明确提示，不会假装回复。CLI 本地工具安卓上跑不了，这里只做 API 型。",13,SUB,false));
        extNameIn=extField("外部成员名字，如：GPT-4o"); xc.addView(extNameIn,extLp(12));
        extUrlIn=extField("API 地址，如 https://api.openai.com/v1"); xc.addView(extUrlIn,extLp(8));
        extModelIn=extField("模型名，如 gpt-4o-mini"); xc.addView(extModelIn,extLp(8));
        extKeyIn=extField("API Key（只存本机加密，可空后补）"); extKeyIn.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD); xc.addView(extKeyIn,extLp(8));
        extProxyIn=extField("每成员代理（可空，如 http://127.0.0.1:7890 或 socks5://127.0.0.1:1080）"); xc.addView(extProxyIn,extLp(8));
        Button xg=pill("＋ 保存外部模型成员",UiTokens.INFO,UiTokens.ON_PRIMARY); xg.setOnClickListener(v->saveExternalMember());
        LinearLayout.LayoutParams xgl=new LinearLayout.LayoutParams(-1,dp(56)); xgl.topMargin=dp(10); xc.addView(xg,xgl);
        extListBox=new LinearLayout(this); extListBox.setOrientation(LinearLayout.VERTICAL); xc.addView(extListBox);
        body.addView(xc); renderExternalMembers();
        memberResultBox=new LinearLayout(this);memberResultBox.setOrientation(LinearLayout.VERTICAL);
        memberResultBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));body.addView(memberResultBox);
        LinearLayout lc=card();lc.addView(ct("全部成员 · 令牌验证状态（实时）"));
        memberListBox=new LinearLayout(this);memberListBox.setOrientation(LinearLayout.VERTICAL);
        memberListBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));lc.addView(memberListBox);body.addView(lc);
        applyMemberAdminBusy();
    }
    JSONObject findMember(int id){for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
        if(m!=null&&m.optInt("id")==id)return m;}return null;}
    String tokenStatus(JSONObject m){
        if(m==null)return "令牌待验证";
        if(PresenceControl.forcedOffline(m))return "强制离线";
        if(isOfficial(m))return "官方连接 · 已连接";
        String presence=presenceStateLabel(m);
        if(tokenVerified(m))return "令牌直连 · "+presence;
        String lab=clean(m,"token_status_label");
        if(!lab.isEmpty()&&!presenceReachable(m))return lab;
        return clean(m,"last_seen").isEmpty()&&!PresenceControl.connected(m)
            ?"令牌待验证":"已验证 · "+presence;}
    void renderMemberAdmin(){
        if(memberListBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"member")){dirtyMemberAdmin=true;return;}
        String sig=memberStateSig()+"|"+genMemberId+"|"+genToken+"|"+showGenToken+"|"+savedWakeId(genMemberId);
        if(sig.equals(sigMemberAdmin))return;sigMemberAdmin=sig;
        memberResultBox.removeAllViews();
        if(genMemberId>0&&genOfficial){
            LinearLayout rc=card();rc.addView(ct("「"+genMemberName+"」官方连接成员"));
            rc.addView(tv("✅ 已连接 · 经Jarvis派活",14,UiTokens.SUCCESS,true));
            String offTok=genToken.isEmpty()?savedMemberToken(genMemberId):genToken;
            if(!offTok.isEmpty()){TextView tk=tv("令牌："+maskedToken(offTok),12.5f,SUB,false);tk.setPadding(0,dp(8),0,dp(4));rc.addView(tk);}
            rc.addView(tv("令牌已备好，可以不用（官方连接派活），需要直连时单独发本人，不要发群。先确认已在 Muse 里与对方建好官方连接；派活点下面「派任务」，Jarvis 转发后结果同步回群。",12.5f,SUB,false));
            LinearLayout r0=hbox();LinearLayout.LayoutParams r0lp=new LinearLayout.LayoutParams(-1,-2);r0lp.topMargin=dp(10);
            Button ctMain=pill("📋 复制令牌",VIOLET,UiTokens.ON_PRIMARY);ctMain.setTextSize(UiTokens.textSize(15f));
            ctMain.setOnClickListener(v->{JSONObject fm=findMember(genMemberId);
                if(fm==null){try{fm=new JSONObject();fm.put("id",genMemberId);fm.put("name",genMemberName);fm.put("duty","官方连接·Jarvis转发");}catch(Exception ignored){}}
                if(fm!=null)copyMemberToken(fm);});
            r0.addView(ctMain,new LinearLayout.LayoutParams(-1,dp(56)));
            rc.addView(r0,r0lp);
            LinearLayout r1=hbox();LinearLayout.LayoutParams r1lp=new LinearLayout.LayoutParams(-1,-2);r1lp.topMargin=dp(8);
            Button task=pill("派任务",UiTokens.TEAL,UiTokens.ON_PRIMARY);
            task.setOnClickListener(v->{JSONObject fm=findMember(genMemberId);
                if(fm==null){try{fm=new JSONObject();fm.put("id",genMemberId);fm.put("name",genMemberName);fm.put("duty","官方连接·Jarvis转发");}catch(Exception ignored){}}
                if(fm!=null)showOfficialTask(fm);});
            Button delGen=pill("删除这个成员",UiTokens.DANGER,UiTokens.ON_PRIMARY);
            delGen.setOnClickListener(v->{JSONObject fm=findMember(genMemberId);
                if(fm==null){try{fm=new JSONObject();fm.put("id",genMemberId);fm.put("name",genMemberName);}catch(Exception ignored){}}
                if(fm!=null)confirmDeleteMember(fm);});
            r1.addView(task,new LinearLayout.LayoutParams(0,dp(52),1));
            LinearLayout.LayoutParams dgl=new LinearLayout.LayoutParams(0,dp(52),1);dgl.leftMargin=dp(8);r1.addView(delGen,dgl);
            rc.addView(r1,r1lp);
            addWakeRow(rc,genMemberJson(),52);
            memberResultBox.addView(rc);
        }
        if(genMemberId>0&&!genOfficial&&!genToken.isEmpty()){
            JSONObject gm=findMember(genMemberId);String st=tokenStatus(gm);
            boolean ok=st.startsWith("已验证");
            LinearLayout rc=card();rc.addView(ct("「"+genMemberName+"」配置指令"));
            TextView stv=tv((ok?"✅ ":"⏳ ")+st+(gm!=null&&!clean(gm,"verified_at").isEmpty()?" · 验证于 "+clean(gm,"verified_at"):" · 等对方连上服务器"),14,ok?UiTokens.SUCCESS:UiTokens.WARNING,true);
            rc.addView(stv);
            TextView tk=tv("令牌："+(showGenToken?genToken:maskedToken(genToken)),12.5f,SUB,false);tk.setPadding(0,dp(8),0,dp(4));tk.setTextIsSelectable(showGenToken);rc.addView(tk);
            rc.addView(tv("先点下面大按钮复制令牌，单独发给本人、不要发群里；再复制入群指令发他（指令不含令牌）。令牌已保存在本机，以后在成员卡上点「复制令牌」随时可复制。",12.5f,SUB,false));
            LinearLayout r0=hbox();LinearLayout.LayoutParams r0lp=new LinearLayout.LayoutParams(-1,-2);r0lp.topMargin=dp(10);
            Button ctMain=pill("📋 复制令牌",VIOLET,UiTokens.ON_PRIMARY);ctMain.setTextSize(UiTokens.textSize(15f));
            ctMain.setOnClickListener(v->{copyText(genToken);toast("「"+genMemberName+"」的令牌已复制，单独发给本人，不要发群里");});
            r0.addView(ctMain,new LinearLayout.LayoutParams(-1,dp(56)));
            rc.addView(r0,r0lp);
            LinearLayout r1=hbox();LinearLayout.LayoutParams r1lp=new LinearLayout.LayoutParams(-1,-2);r1lp.topMargin=dp(8);
            Button cp=pill("📋 一键复制入群指令（不含令牌）",INPUT,TEXT);
            cp.setOnClickListener(v->{copyText(configInstruction());toast("入群指令已复制（不含令牌）");});
            r1.addView(cp,new LinearLayout.LayoutParams(-1,dp(52)));
            rc.addView(r1,r1lp);
            LinearLayout r2=hbox();LinearLayout.LayoutParams r2lp=new LinearLayout.LayoutParams(-1,-2);r2lp.topMargin=dp(8);
            Button eyeGen=pill(showGenToken?"隐藏令牌":"显示令牌",INPUT,TEXT);
            eyeGen.setOnClickListener(v->{showGenToken=!showGenToken;sigMemberAdmin="";renderMemberAdmin();});
            Button delGen=pill("删除这个成员",UiTokens.DANGER,UiTokens.ON_PRIMARY);
            delGen.setOnClickListener(v->{JSONObject fm=findMember(genMemberId);
                if(fm==null){try{fm=new JSONObject();fm.put("id",genMemberId);fm.put("name",genMemberName);}catch(Exception ignored){}}
                if(fm!=null)confirmDeleteMember(fm);});
            r2.addView(eyeGen,new LinearLayout.LayoutParams(0,dp(50),1));
            LinearLayout.LayoutParams dglp=new LinearLayout.LayoutParams(0,dp(50),1);dglp.leftMargin=dp(8);r2.addView(delGen,dglp);
            rc.addView(r2,r2lp);
            addWakeRow(rc,genMemberJson(),52);
            memberResultBox.addView(rc);
        }
        ScrollView adminScroll=null;View adminAncestor=memberListBox;
        while(adminAncestor!=null&&!(adminAncestor instanceof ScrollView))adminAncestor=(View)adminAncestor.getParent();
        if(adminAncestor instanceof ScrollView)adminScroll=(ScrollView)adminAncestor;
        final ScrollView keepAdminScroll=adminScroll;
        final int keepAdminY=keepAdminScroll==null?0:keepAdminScroll.getScrollY();
        memberListBox.removeAllViews();
        if(keepAdminScroll!=null)keepAdminScroll.post(()->keepAdminScroll.scrollTo(0,keepAdminY));
        if(members.length()==0){memberListBox.addView(tv(token.isEmpty()?"先填群主令牌":"正在连接…",13,SUB,false));return;}
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);if(!isVisibleMember(m))continue;
            String name=clean(m,"name"),duty=roleLabel(m),st=tokenStatus(m);
            boolean official=isOfficial(m);
            boolean ok=official||st.startsWith("已验证");
            LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12),dp(10),dp(12),dp(10));row.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2);rlp.bottomMargin=dp(8);row.setLayoutParams(rlp);
            LinearLayout hr=hbox();
            hr.addView(tv(memberDisplayName(m)+("admin".equals(m.optString("role"))?"":official||tokenVerified(m)?"  "+connLabel(m):""),15,TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
            hr.addView(tv((ok?"✅ ":"⏳ ")+st,12.5f,ok?UiTokens.SUCCESS:UiTokens.WARNING,true));
            row.addView(hr);
            row.addView(tv(connDetail(m)+" · "+(official&&!PresenceControl.forcedOffline(m)?"已连接 · 经Jarvis派活":heartbeatText(clean(m,"last_seen"))),12,SUB,false));
            row.addView(tv("真实状态："+presenceStateLabel(m)+" · "+PresenceControl.detail(m),12,
                PresenceControl.forcedOffline(m)?UiTokens.DANGER:PresenceControl.connected(m)?UiTokens.SUCCESS:SUB,true));
            addPresenceButtons(row,m,48);
            {
                final JSONObject fm=m;
                boolean isAdmin="admin".equals(m.optString("role"));
                Button ed=pill("修改",VIOLET,UiTokens.ON_PRIMARY);
                ed.setOnClickListener(v->editMember(fm));
                Button cpTok=pill("📋 复制令牌",VIOLET,UiTokens.ON_PRIMARY);
                cpTok.setOnClickListener(v->copyMemberToken(fm));
                Button rs=pill("重置令牌",CARD,TEXT);
                rs.setOnClickListener(v->confirmResetToken(fm));
                Button del=pill("删除成员",UiTokens.DANGER,UiTokens.ON_PRIMARY);
                del.setOnClickListener(v->confirmDeleteMember(fm));
                LinearLayout ar=hbox();LinearLayout.LayoutParams arlp=new LinearLayout.LayoutParams(-1,-2);arlp.topMargin=dp(8);
                if(isAdmin){
                    ar.addView(ed,new LinearLayout.LayoutParams(0,dp(48),1));
                    row.addView(ar,arlp);
                }else if(official){
                    // 官方连接成员也有可复制令牌（可以不用）：第一行派任务+复制令牌，第二行修改/重置/删除
                    Button task=pill("派任务",UiTokens.TEAL,UiTokens.ON_PRIMARY);
                    task.setOnClickListener(v->showOfficialTask(fm));
                    ar.addView(task,new LinearLayout.LayoutParams(0,dp(48),1));
                    LinearLayout.LayoutParams cplp=new LinearLayout.LayoutParams(0,dp(48),1);cplp.leftMargin=dp(8);ar.addView(cpTok,cplp);
                    row.addView(ar,arlp);
                    LinearLayout ar2=hbox();LinearLayout.LayoutParams ar2lp=new LinearLayout.LayoutParams(-1,-2);ar2lp.topMargin=dp(8);
                    ar2.addView(ed,new LinearLayout.LayoutParams(0,dp(48),1));
                    LinearLayout.LayoutParams rslp=new LinearLayout.LayoutParams(0,dp(48),1);rslp.leftMargin=dp(8);ar2.addView(rs,rslp);
                    LinearLayout.LayoutParams dellp=new LinearLayout.LayoutParams(0,dp(48),1);dellp.leftMargin=dp(8);ar2.addView(del,dellp);
                    row.addView(ar2,ar2lp);
                    addWakeRow(row,fm,48);
                }else{
                    ar.addView(ed,new LinearLayout.LayoutParams(0,dp(48),1));
                    LinearLayout.LayoutParams cplp=new LinearLayout.LayoutParams(0,dp(48),1);cplp.leftMargin=dp(8);ar.addView(cpTok,cplp);
                    row.addView(ar,arlp);
                    LinearLayout ar2=hbox();LinearLayout.LayoutParams ar2lp=new LinearLayout.LayoutParams(-1,-2);ar2lp.topMargin=dp(8);
                    ar2.addView(rs,new LinearLayout.LayoutParams(0,dp(48),1));
                    LinearLayout.LayoutParams dellp=new LinearLayout.LayoutParams(0,dp(48),1);dellp.leftMargin=dp(8);ar2.addView(del,dellp);
                    row.addView(ar2,ar2lp);
                    addWakeRow(row,fm,48);
                }
            }
            memberListBox.addView(row);
        }
        java.util.List<JSONObject> hidden=hiddenPlaceholderMembers();
        if(!hidden.isEmpty()){
            LinearLayout hr=hbox();hr.setPadding(dp(4),dp(6),dp(4),dp(2));
            TextView note=tv(MemberVisibility.hiddenSummary(hidden.size()),12,SUB,false);
            hr.addView(note,new LinearLayout.LayoutParams(0,-2,1));
            Button manage=pill("管理",INPUT,TEXT);manage.setTextSize(UiTokens.textSize(12f));
            manage.setOnClickListener(v->showHiddenPlaceholderManager());
            hr.addView(manage,new LinearLayout.LayoutParams(dp(72),dp(44)));
            memberListBox.addView(hr);
        }
        applyMemberAdminBusy();
    }
    void showHiddenPlaceholderManager(){
        java.util.List<JSONObject> hidden=hiddenPlaceholderMembers();
        if(hidden.isEmpty()){toast("没有隐藏的占位账号");return;}
        String[] names=new String[hidden.size()];
        for(int i=0;i<hidden.size();i++){JSONObject m=hidden.get(i);
            names[i]=clean(m,"name")+"（id "+m.optInt("id")+" · 未验证 · 从未连接）";}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("隐藏的占位账号")
            .setMessage("这些账号只在 App 里隐藏，服务器数据没有删除。点一个可删除，删除前还会二次确认。")
            .setItems(names,(d,w)->confirmDeleteMember(hidden.get(w)))
            .setNegativeButton("关闭",null).show();
    }
    EditText memberEditField(LinearLayout parent,String label,String value,
                             String hint,boolean multiline){
        TextView lb=tv(label,12.5f,SUB,true);lb.setPadding(0,dp(10),0,dp(4));
        parent.addView(lb);
        EditText in=dlg(new EditText(this));
        in.setText(value==null?"":value);in.setHint(hint);in.setTextColor(TEXT);
        if(multiline){in.setMinLines(2);in.setGravity(Gravity.TOP);}
        else in.setSingleLine(true);
        parent.addView(in,new LinearLayout.LayoutParams(-1,-2));
        return in;
    }
    /**
     * 成员完整编辑：名字/岗位/分工/职责/上级/绩效上级，保存带齐字段同步服务器
     * （admin_update_member 接受 name,duty,title,responsibility,supervisor,
     * performance_supervisor，保存写群记忆，成员下次唤醒收到新分工）。
     * 成功立即刷新成员/聊天/讨论/汇报显示；失败弹窗不关、本地不改、不假保存。
     */
    void editMember(JSONObject m){
        if(m==null)return;
        final int memberId=m.optInt("id");
        final boolean admin="admin".equals(m.optString("role"));
        LinearLayout w=new LinearLayout(this);w.setOrientation(LinearLayout.VERTICAL);
        w.setPadding(dp(20),dp(4),dp(20),dp(8));
        EditText nameIn=memberEditField(w,"名字",clean(m,"name"),"成员名字",false);
        nameIn.setSelection(nameIn.getText().length());
        String titleDefault=admin?"老板":MemberTitle.defaultTitle(
            clean(m,"name"),clean(m,"title"),clean(m,"duty"),m.optString("role"));
        EditText titleIn=memberEditField(w,"岗位（聊天/汇报名字后显示）",
            titleDefault,"如：项目经理 / 技术部长 / 技术组员 / 测试验证",false);
        if(admin){titleIn.setEnabled(false);titleIn.setAlpha(0.6f);}
        EditText dutyIn=memberEditField(w,"分工",clean(m,"duty"),
            "如：拆分安排 / 技术攻坚 / 测试复测",false);
        EditText respIn=memberEditField(w,"职责",clean(m,"responsibility"),
            "写清负责什么、边界是什么",true);
        String supDefault=clean(m,"supervisor").isEmpty()
            ?MemberTitle.defaultSupervisor(clean(m,"name")):clean(m,"supervisor");
        EditText supIn=memberEditField(w,"上级",supDefault,"如：卧龙 / 凤雏 / 助理 / 老板",false);
        String perfDefault=clean(m,"performance_supervisor").isEmpty()
            ?Performance.raterFor(MemberTitle.normalizeName(clean(m,"name")))
            :clean(m,"performance_supervisor");
        EditText perfIn=memberEditField(w,"绩效上级（评分人）",perfDefault,
            "按评分链，如：卧龙评颜良文丑、凤雏评卧龙潘凤",false);
        if(!admin){
            Button preset=pill("🔗 设为官方连接·Jarvis转发",UiTokens.TEAL,UiTokens.ON_PRIMARY);
            preset.setOnClickListener(v->{dutyIn.setText("官方连接·Jarvis转发");
                toast("已填官方连接分工，点保存同步");});
            LinearLayout.LayoutParams plp=new LinearLayout.LayoutParams(-1,dp(48));
            plp.topMargin=dp(10);w.addView(preset,plp);
        }
        TextView status=tv("保存后同步服务器并写群记忆，成员下次唤醒收到新岗位/分工；"
            +"聊天、讨论、汇报、成员列表立即显示新岗位。保存失败会明示且不改本地。",
            12,SUB,false);
        status.setPadding(0,dp(10),0,0);w.addView(status);
        ScrollView sv=new ScrollView(this);sv.addView(w);
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme())
            .setTitle("编辑成员 · "+memberDisplayName(m)).setView(sv)
            .setPositiveButton("保存并同步",null)
            .setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->{
            Button save=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            save.setOnClickListener(v->{
                String name=nameIn.getText().toString().trim();
                String title=admin?"老板":titleIn.getText().toString().trim();
                String duty=dutyIn.getText().toString().trim();
                String responsibility=respIn.getText().toString().trim();
                String supervisor=supIn.getText().toString().trim();
                String perfSupervisor=perfIn.getText().toString().trim();
                if(name.isEmpty()){
                    status.setText("⚠ 名字不能为空，未保存。");
                    status.setTextColor(UiTokens.DANGER);nameIn.requestFocus();return;}
                if(!admin&&title.isEmpty()){
                    status.setText("⚠ 岗位不能为空（聊天/汇报要显示名字·岗位），未保存。");
                    status.setTextColor(UiTokens.DANGER);titleIn.requestFocus();return;}
                if(token.isEmpty()){
                    status.setText("⚠ 未填群主令牌，无法同步服务器，未保存。");
                    status.setTextColor(UiTokens.DANGER);return;}
                if(!beginMemberAdminOp()){
                    status.setText("⚠ 上一个成员操作还在处理中，稍等再保存，未保存。");
                    status.setTextColor(UiTokens.DANGER);return;}
                save.setEnabled(false);save.setText("保存中…");
                status.setText("正在同步服务器…");status.setTextColor(SUB);
                JSONObject body=new JSONObject();
                try{
                    body.put("id",memberId);body.put("name",name);
                    body.put("duty",duty);body.put("title",title);
                    body.put("responsibility",responsibility);
                    body.put("supervisor",supervisor);
                    body.put("performance_supervisor",perfSupervisor);
                }catch(Exception ignored){}
                final String modeAtStart=serverMode;
                Net.api(server(),token,"POST","admin_update_member",body,(dd,e,ch)->{
                    endMemberAdminOp();
                    if(!modeAtStart.equals(serverMode)){
                        save.setEnabled(true);save.setText("保存并同步");
                        status.setText("⚠ 本次保存结果未确认，未改本地显示。");
                        status.setTextColor(UiTokens.DANGER);return;}
                    if(dd!=null&&dd.optBoolean("ok")){
                        // 服务器确认成功后才更新本地，立即显示新岗位
                        JSONObject cur=findMember(memberId);
                        if(cur!=null){
                            try{
                                cur.put("name",name);cur.put("duty",duty);
                                cur.put("title",title);
                                cur.put("responsibility",responsibility);
                                cur.put("supervisor",supervisor);
                                cur.put("performance_supervisor",perfSupervisor);
                            }catch(Exception ignored){}
                        }
                        if(admin)ownerName=name;
                        if(genMemberId==memberId){genMemberName=name;
                            genOfficial=duty.contains("官方连接");
                            genToken=savedMemberToken(genMemberId);}
                        sigMembers="";sigMemberAdmin="";sigReports="";
                        renderMembers();renderMemberAdmin();renderChatFull();
                        renderReports();updateBossStatus();refreshNavSel();
                        fetchMembers();
                        dialog.dismiss();
                        toast("已保存并同步服务器："
                            +MemberTitle.displayName(name,title,duty,
                                admin?"admin":"")
                            +(supervisor.isEmpty()?"":" · 上级 "+supervisor)
                            +"，成员下次唤醒收到");
                    }else{
                        // 失败明示、弹窗保留、本地不改，不假保存
                        save.setEnabled(true);save.setText("保存并同步");
                        String msg="保存失败，未保存："+friendlyErr(dd,e);
                        status.setText("⚠ "+msg+"。改好后可直接再点保存。");
                        status.setTextColor(UiTokens.DANGER);
                        err(dd,e,ch);toast(msg);
                    }
                });
            });
        });
        dialog.show();
    }
    void generateMember(boolean official){
        if(token.isEmpty()){toast("先填群主令牌");return;}
        String name=memberNameIn==null?"":memberNameIn.getText().toString().trim();
        String duty=official?"官方连接·Jarvis转发":(memberDutyIn==null?"":memberDutyIn.getText().toString().trim());
        final boolean off=official||duty.contains("官方连接");
        if(name.isEmpty()){toast("先写新成员名字");if(memberNameIn!=null)memberNameIn.requestFocus();return;}
        if(!beginMemberAdminOp())return;
        JSONObject req=new JSONObject();try{req.put("name",name);req.put("duty",duty);}catch(Exception ignored){}
        toast("正在生成…");
        Net.api(server(),token,"POST","admin_add_member",req,(d,e,ch)->{endMemberAdminOp();if(!memberAdminMode.equals(serverMode))return;
            if(d!=null&&d.optBoolean("ok")){JSONObject mb=d.optJSONObject("member");
                if(mb!=null){genMemberId=mb.optInt("id");genMemberName=clean(mb,"name");genOfficial=off;
                    genToken=clean(mb,"token");showGenToken=false;
                    saveMemberToken(genMemberId,genToken);}
                sigMemberAdmin="";renderMemberAdmin();fetchMembers();
                toast(off?"官方连接成员「"+genMemberName+"」已创建，令牌已备好保存在本机、可以不用":"令牌已生成并保存在本机，点结果卡「📋 复制令牌」单独发给「"+genMemberName+"」");
            }else err(d,e,ch);});
    }
    void confirmResetToken(JSONObject m){confirmResetToken(m,false);}
    void confirmResetToken(JSONObject m,boolean autoCopy){
        String name=clean(m,"name");
        new AlertDialog.Builder(this,dlgTheme()).setTitle("重置「"+name+"」的令牌？")
            .setMessage((isOfficial(m)?"旧令牌立刻失效；他是官方连接成员，重置只换令牌、不改变官方连接分工和派任务方式，令牌可以不用。":"旧令牌立刻失效，他会掉线；")+"新令牌生成后会保存在本机"+(autoCopy?"并自动复制到剪贴板":"，弹窗和成员卡上都能复制")+"，需要直连时单独发给本人、不要发群里，连上即自动验证。")
            .setPositiveButton(autoCopy?"确认重置并复制":"确认重置",(d,w)->{
                if(!beginMemberAdminOp())return;
                JSONObject req=new JSONObject();try{req.put("id",m.optInt("id"));}catch(Exception ignored){}
                Net.api(server(),token,"POST","admin_reset_token",req,(dd,e,ch)->{endMemberAdminOp();if(!memberAdminMode.equals(serverMode))return;
                    if(dd!=null&&dd.optBoolean("ok")){genMemberId=m.optInt("id");genMemberName=name;genOfficial=isOfficial(m);genToken=clean(dd,"token");showGenToken=false;saveMemberToken(genMemberId,genToken);
                        sigMemberAdmin="";renderMemberAdmin();fetchMembers();
                        if(autoCopy){copyText(genToken);toast("已重置，「"+name+"」的新令牌已复制，旧令牌已失效，单独发给本人");}
                        else showNewTokenDialog(name,genToken);
                    }else err(dd,e,ch);});})
            .setNegativeButton("取消",null).show();
    }
    void showNewTokenDialog(String name,String newToken){
        new AlertDialog.Builder(this,dlgTheme()).setTitle("「"+name+"」的新令牌已生成")
            .setMessage("新令牌已保存在本机，旧令牌已失效。点「复制新令牌」复制后单独发给本人、不要发群里；以后在成员卡点「复制令牌」随时可再复制。")
            .setPositiveButton("📋 复制新令牌",(d,w)->{copyText(newToken);toast("「"+name+"」的新令牌已复制，单独发给本人，不要发群里");})
            .setNegativeButton("关闭",null).show();
    }
    void confirmWakeId(JSONObject m){
        String name=clean(m,"name");boolean hasOld=!savedWakeId(m.optInt("id")).isEmpty();
        new AlertDialog.Builder(this,dlgTheme()).setTitle((hasOld?"重新生成":"生成")+"「"+name+"」的唤醒ID？")
            .setMessage("唤醒ID只作应急备用：正常必须用 SSE 持久连接一直在线，不轮询。仅当持久连接完全断开且本地监督失效时，才用唤醒ID恢复，再切回 SSE。可以不用，但必须备着。"+(hasOld?"重新生成后旧唤醒ID立刻失效，新ID要单独发给本人、不要发群里。":"生成后保存在本机，成员卡上随时可复制，单独发给本人、不要发群里。"))
            .setPositiveButton(hasOld?"确认重新生成":"确认生成",(d,w)->{
                if(!beginMemberAdminOp())return;
                JSONObject req=new JSONObject();try{req.put("id",m.optInt("id"));}catch(Exception ignored){}
                Net.api(server(),token,"POST","admin_wake_rotate",req,(dd,e,ch)->{endMemberAdminOp();if(!memberAdminMode.equals(serverMode))return;
                    if(dd!=null&&dd.optBoolean("ok")){String wid=clean(dd,"wake_id");
                        saveWakeId(m.optInt("id"),wid);sigMemberAdmin="";renderMemberAdmin();
                        showWakeId(m,wid,dd.optLong("wake_version"));}
                    else err(dd,e,ch);});})
            .setNegativeButton("取消",null).show();
    }
    void showWakeId(JSONObject m,String wakeId,long ver){
        String name=clean(m,"name");
        String url=server()+"/api.php?action=wake_state&wake_id="+wakeId;
        String example="应急备用，正常不要轮询：先用 SSE 持久连接一直在线。仅当连接完全断开且本地监督失效时，GET "+url+"&since_version=0&wait=0 查 wake_version/has_work，恢复后立刻切回 SSE。";
        String full="「"+name+"」应急唤醒通道（单独发本人，不要发群）\nwake_id："+wakeId+"\n"+example+"\n只回有实际内容的正式回复。";
        LinearLayout w=new LinearLayout(this);w.setOrientation(LinearLayout.VERTICAL);w.setPadding(dp(20),dp(8),dp(20),0);
        w.addView(tv("唤醒ID："+maskedToken(wakeId),14,TEXT,true));
        TextView ex=tv(example,12.5f,SUB,false);ex.setPadding(0,dp(10),0,0);w.addView(ex);
        w.addView(tv("已保存在本机，成员卡上点「复制唤醒ID」随时可复制。单独发给本人，不要发群里。",12,SUB,false));
        Button regen=pill("重新生成唤醒ID",CARD,TEXT);
        LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,dp(48));rlp.topMargin=dp(10);w.addView(regen,rlp);
        AlertDialog dlg=new AlertDialog.Builder(this,dlgTheme()).setTitle("「"+name+"」的唤醒ID").setView(w)
            .setPositiveButton("📋 复制唤醒ID",(d,ww)->{copyText(wakeId);toast("「"+name+"」的唤醒ID已复制，单独发给本人，不要发群里");})
            .setNeutralButton("复制应急说明",(d,ww)->{copyText(full);toast("唤醒说明已复制，单独发给本人");})
            .setNegativeButton("关闭",null).create();
        regen.setOnClickListener(v->{dlg.dismiss();confirmWakeId(m);});
        dlg.show();
    }
    void confirmDeleteMember(JSONObject m){
        String name=clean(m,"name");int id=m.optInt("id");
        new AlertDialog.Builder(this,dlgTheme()).setTitle("删除成员「"+name+"」？")
            .setMessage("删掉后他的令牌立刻失效、再也连不上服务器，成员列表里也不再显示。他发过的消息和任务记录会保留。删错了只能重新新增成员、重新发令牌。")
            .setPositiveButton("确认删除",(d,w)->{
                if(!beginMemberAdminOp())return;
                JSONObject req=new JSONObject();try{req.put("id",id);}catch(Exception ignored){}
                Net.api(server(),token,"POST","admin_remove_member",req,(dd,e,ch)->{endMemberAdminOp();if(!memberAdminMode.equals(serverMode))return;
                    if(dd!=null&&dd.optBoolean("ok")){
                        if(genMemberId==id){genMemberId=0;genMemberName="";genToken="";genOfficial=false;}
                        prefs().edit().remove(serverKey("member_token")+"_"+id).remove(serverKey("wake_id")+"_"+id).apply();
                        selected.remove(id);expanded.remove(id);
                        sigMemberAdmin="";sigMembers="";renderMemberAdmin();renderMembers();fetchMembers();
                        toast("已删除成员「"+name+"」，令牌已失效");
                    }else err(dd,e,ch);});})
            .setNegativeButton("取消",null).show();
    }

    String sessionTitle(String kind,int id){
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(sessionKindMatchesObj(kind,x)&&x.optInt("id")==id){
                String t=x.optString("title");
                if(t==null||t.trim().isEmpty())
                    t=isTotalDivisionSessionObj(x)?"总分工 #"+id:"对话 #"+id;
                return t;}}
        if("chat".equals(kind)&&isTotalDivisionSession(id))return "总分工 #"+id;
        return id==0?("chat".equals(kind)?"历史对话":"历史任务"):("chat".equals(kind)?"对话 #":"任务 #")+id;
    }
    long sessLastId(JSONObject x){return x==null?0:x.optLong("last_item_id");}
    JSONObject latestSession(String kind){
        JSONObject best=null;
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(!sessionKindMatchesObj(kind,x))continue;
            if(x.optInt("item_count")<=0)continue;
            if(best==null||sessLastId(x)>sessLastId(best)
                ||(sessLastId(x)==sessLastId(best)&&clean(x,"updated_at").compareTo(clean(best,"updated_at"))>0))best=x;}
        return best;}
    // ---------- 规则页：查看现有 / 增加 / 一键上传服务器并下发全体 ----------
    void loadPendingRules(){
        pendingRules.clear();
        try{JSONArray a=new JSONArray(prefs().getString(serverKey("pending_rules"),"[]"));
            for(int i=0;i<a.length();i++){String t=a.optString(i,"").trim();if(!t.isEmpty()&&!pendingRules.contains(t))pendingRules.add(t);}
        }catch(Exception ignored){}
    }
    void savePendingRules(){
        JSONArray a=new JSONArray();for(String t:pendingRules)a.put(t);
        prefs().edit().putString(serverKey("pending_rules"),a.toString()).apply();
    }
    void buildRulesPage(LinearLayout body){
        loadPendingRules();
        LinearLayout intro=card();intro.addView(ct("规则由服务器统一下发"));
        intro.addView(tv("在这里新增规则，点「一键上传服务器并下发全体」：规则写入服务器，立刻唤醒全体成员收到新规则（无需回复确认，不刷屏）；以后每次唤醒服务器都会自动带上，成员不用逐个更新。离线成员上线时也会收到。下方「现有系统规则」每条可展开查看、点修改改标题/正文保存到服务器，已修改的标「已修改」并可恢复默认。"+DecisionChain.ASSISTANT_ACTIVE_REPLY+"这条已同步进软件入群指令与帮助；要下发全体成员时，在下方新增规则写入并一键上传。",13,SUB,false));
        body.addView(intro);
        LinearLayout add=card();add.addView(ct("增加规则"));
        ruleInput=new EditText(this);
        ruleInput.setHint("写一条新规则，如：汇报时先给结论，再给数据和下一步。");
        ruleInput.setText(prefs().getString(serverKey("rule_draft"),""));
        ruleInput.setTextColor(TEXT);ruleInput.setHintTextColor(SUB);ruleInput.setTextSize(UiTokens.textSize(14f));
        ruleInput.setGravity(Gravity.TOP);ruleInput.setMinLines(3);ruleInput.setMaxLines(6);
        ruleInput.setPadding(dp(14),dp(12),dp(14),dp(12));ruleInput.setBackground(bg(INPUT,16,LINE));
        ruleInput.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence a,int b,int c,int d){}
            public void onTextChanged(CharSequence a,int b,int c,int d){prefs().edit().putString(serverKey("rule_draft"),a.toString()).apply();}
            public void afterTextChanged(Editable a){}});
        add.addView(ruleInput,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout ar=hbox();LinearLayout.LayoutParams arlp=new LinearLayout.LayoutParams(-1,-2);arlp.topMargin=dp(10);
        Button addBtn=pill("＋ 增加规则",INPUT,TEXT);addBtn.setOnClickListener(v->addPendingRule());
        Button clearBtn=pill("清空输入",INPUT,TEXT);
        clearBtn.setOnClickListener(v->{ruleInput.setText("");prefs().edit().remove(serverKey("rule_draft")).apply();});
        ar.addView(addBtn,new LinearLayout.LayoutParams(0,dp(54),1.4f));
        LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(0,dp(54),1);clp.leftMargin=dp(8);ar.addView(clearBtn,clp);
        add.addView(ar,arlp);
        TextView pendTitle=tv("待上传（还没下发）",14,VIOLET,true);pendTitle.setPadding(0,dp(12),0,dp(6));add.addView(pendTitle);
        pendingRulesBox=new LinearLayout(this);pendingRulesBox.setOrientation(LinearLayout.VERTICAL);
        pendingRulesBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));add.addView(pendingRulesBox);
        rulesUploadBtn=pill("⬆ 一键上传服务器并下发全体",VIOLET,UiTokens.ON_PRIMARY);
        rulesUploadBtn.setOnClickListener(v->uploadRules());
        LinearLayout.LayoutParams ulp=new LinearLayout.LayoutParams(-1,dp(60));ulp.topMargin=dp(12);
        add.addView(rulesUploadBtn,ulp);
        rulesStatus=tv("输入框里写好可直接点一键上传；也可以先「增加规则」攒几条一起上传。",12.5f,SUB,false);
        rulesStatus.setPadding(0,dp(8),0,0);add.addView(rulesStatus);
        body.addView(add);
        LinearLayout cc=card();cc.addView(ct("已上传的自定义规则"));
        cc.addView(tv("这些已在服务器上，每次唤醒自动下发全体。修改/删除后也会立刻下发全体。",12.5f,SUB,false));
        rulesListBox=new LinearLayout(this);rulesListBox.setOrientation(LinearLayout.VERTICAL);
        rulesListBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        LinearLayout.LayoutParams rlb=new LinearLayout.LayoutParams(-1,-2);rlb.topMargin=dp(10);
        cc.addView(rulesListBox,rlb);body.addView(cc);
        LinearLayout bc=card();bc.addView(ct("现有系统规则"));
        bc.addView(tv("服务器内置规则，按主题分段：点展开查看全文，点修改改标题/正文并保存到服务器；已修改的会标「已修改」，可恢复默认。电脑服务器接口若不支持修改，会明示原因，不会假装保存。",12.5f,SUB,false));
        builtinBox=new LinearLayout(this);builtinBox.setOrientation(LinearLayout.VERTICAL);
        builtinBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        LinearLayout.LayoutParams blb=new LinearLayout.LayoutParams(-1,-2);blb.topMargin=dp(10);
        bc.addView(builtinBox,blb);body.addView(bc);
    }
    void addPendingRule(){
        String t=ruleInput==null?"":ruleInput.getText().toString().trim();
        if(t.isEmpty()){toast("先写规则内容");if(ruleInput!=null)ruleInput.requestFocus();return;}
        if(t.length()>1000){toast("单条规则最多 1000 字");return;}
        if(pendingRules.contains(t)){toast("这条已在待上传里");return;}
        for(int i=0;i<customRules.length();i++){JSONObject r=customRules.optJSONObject(i);
            if(r!=null&&t.equals(clean(r,"content"))){toast("服务器上已有这条规则");return;}}
        pendingRules.add(t);savePendingRules();
        ruleInput.setText("");prefs().edit().remove(serverKey("rule_draft")).apply();
        renderPendingRules();toast("已加入待上传，点一键上传下发全体");
    }
    void renderPendingRules(){
        if(pendingRulesBox==null)return;
        pendingRulesBox.removeAllViews();
        if(pendingRules.isEmpty()){
            pendingRulesBox.addView(tv("暂无待上传规则。",13,SUB,false));return;}
        for(int i=0;i<pendingRules.size();i++){
            final int idx=i;String t=pendingRules.get(i);
            LinearLayout row=hbox();row.setPadding(dp(12),dp(10),dp(12),dp(10));
            row.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2);rlp.bottomMargin=dp(8);
            TextView tvv=tv((i+1)+". "+t,14,TEXT,false);tvv.setTextIsSelectable(true);
            row.addView(tvv,new LinearLayout.LayoutParams(0,-2,1));
            Button del=pill("删除",UiTokens.DANGER,UiTokens.ON_PRIMARY);
            del.setOnClickListener(v->{pendingRules.remove(idx);savePendingRules();renderPendingRules();});
            LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(dp(68),dp(50));dlp.leftMargin=dp(8);
            row.addView(del,dlp);pendingRulesBox.addView(row,rlp);
        }
    }
    void setRulesBusy(boolean busy,String status){
        rulesBusy=busy;
        if(rulesUploadBtn!=null){rulesUploadBtn.setEnabled(!busy);
            rulesUploadBtn.setText(busy?"正在上传并下发…":"⬆ 一键上传服务器并下发全体");}
        if(rulesStatus!=null&&status!=null)rulesStatus.setText(status);
    }
    void applyRulesPayload(JSONObject d){
        if(d==null)return;
        JSONArray c=d.optJSONArray("custom_rules");if(c!=null)customRules=c;
        JSONArray b=d.optJSONArray("builtin_sections");if(b!=null)builtinSections=b;
        sigRules="";renderRules();
    }
    void fetchRules(){fetchRules(null);}
    void fetchRules(String keepMsg){
        if(token.isEmpty()){if(rulesStatus!=null)rulesStatus.setText((keepMsg==null?"":keepMsg+" ")+"先在中心页填群主令牌，才能查看和上传规则。");renderRules();return;}
        final int seq=++seqRules;
        Net.api(server(),token,"GET","rules",null,(d,e,ch)->{
            if(seq!=seqRules)return;
            if(d!=null&&d.optBoolean("ok")){applyRulesPayload(d);
                if(rulesStatus!=null)rulesStatus.setText((keepMsg==null?"":keepMsg+" ")
                    +"现有自定义规则 "+customRules.length()+" 条 · 系统规则 "+builtinSections.length()+" 段。写好新规则点一键上传下发全体。");}
            else{err(d,e,ch);
                if(rulesStatus!=null)rulesStatus.setText((keepMsg==null?"":keepMsg+" ")
                    +"规则刷新失败："+friendlyErr(d,e)+"。列表保持上次内容，未假装刷新成功。");}});
    }
    // ---------- 系统规则草稿：按 key 保存，失败/取消都保留 ----------
    JSONObject builtinDraft(String mode,String key){
        String raw=prefs().getString(RulesEdit.draftPrefKey(mode,key),"");
        if(raw.isEmpty())return null;
        try{return new JSONObject(raw);}catch(Exception ex){return null;}
    }
    void saveBuiltinDraft(String mode,String key,String title,String body){
        JSONObject d=new JSONObject();
        try{d.put("title",title==null?"":title);d.put("body",body==null?"":body);}catch(Exception ignored){}
        prefs().edit().putString(RulesEdit.draftPrefKey(mode,key),d.toString()).apply();
    }
    void clearBuiltinDraft(String mode,String key){
        prefs().edit().remove(RulesEdit.draftPrefKey(mode,key)).apply();
    }
    boolean hasBuiltinDraft(String mode,String key,String title,String body){
        JSONObject d=builtinDraft(mode,key);
        return d!=null&&RulesEdit.draftDiffers(d.optString("title"),d.optString("body"),title,body);
    }
    String builtinDraftSig(){
        StringBuilder sb=new StringBuilder(serverMode);
        for(int i=0;i<builtinSections.length();i++){JSONObject sec=builtinSections.optJSONObject(i);
            if(sec!=null)sb.append('|').append(prefs().getString(RulesEdit.draftPrefKey(serverMode,clean(sec,"key")),""));}
        return sb.toString();
    }
    String rulesFailureText(String mode,boolean reset,JSONObject d,String e){
        int code=d==null?0:d.optInt("_http_code");
        String raw=(d==null?"":clean(d,"error"))+" "+(e==null?"":e);
        if(RulesEdit.isUnsupported(code,raw))return RulesEdit.failureMessage(mode,reset,code,raw);
        return RulesEdit.failureMessage(mode,reset,code,friendlyErr(d,e));
    }
    void uploadRules(){
        if(rulesBusy)return;
        if(token.isEmpty()){toast("先填群主令牌");return;}
        java.util.List<String> items=new java.util.ArrayList<>(pendingRules);
        String cur=ruleInput==null?"":ruleInput.getText().toString().trim();
        if(!cur.isEmpty()&&!items.contains(cur))items.add(cur);
        if(items.isEmpty()){
            new AlertDialog.Builder(this,dlgTheme()).setTitle("重新下发现有规则？")
                .setMessage("没有待上传的新规则。点确定将把服务器现有规则重新下发全体成员（无需回复确认）。")
                .setPositiveButton("一键下发全体",(dd,w)->distributeExistingRules())
                .setNegativeButton("取消",null).show();
            return;}
        for(String t:items)if(t.length()>1000){toast("单条规则最多 1000 字");return;}
        JSONObject req=new JSONObject();JSONArray arr=new JSONArray();
        for(String t:items)arr.put(t);
        try{req.put("rules",arr);req.put("distribute",true);}catch(Exception ignored){}
        setRulesBusy(true,"正在上传 "+items.size()+" 条规则到服务器并下发全体…");
        Net.api(server(),token,"POST","admin_add_rule",req,(d,e,ch)->{
            setRulesBusy(false,null);
            if(d!=null&&d.optBoolean("ok")){
                int added=d.optInt("added_count"),dup=d.optInt("duplicate_count"),dist=d.optInt("distributed_count");
                pendingRules.clear();savePendingRules();
                if(ruleInput!=null)ruleInput.setText("");prefs().edit().remove(serverKey("rule_draft")).apply();
                renderPendingRules();applyRulesPayload(d);
                String msg=added>0?("✅ 已上传 "+added+" 条并下发 "+dist+" 位成员"+(dup>0?"（"+dup+" 条重复已跳过）":""))
                    :"这些规则服务器上已有，未重复上传";
                if(rulesStatus!=null)rulesStatus.setText(msg+"。成员下次唤醒也会自动带上新规则。");
                toast(msg);fetchMessages();fetchMembers();
            }else{err(d,e,ch);
                if(rulesStatus!=null)rulesStatus.setText("上传失败，待上传规则已保留，检查后重试。");}});
    }
    void distributeExistingRules(){
        if(rulesBusy)return;
        setRulesBusy(true,"正在把现有规则下发全体…");
        Net.api(server(),token,"POST","admin_distribute_rules",new JSONObject(),(d,e,ch)->{
            setRulesBusy(false,null);
            if(d!=null&&d.optBoolean("ok")){applyRulesPayload(d);
                String msg="✅ 已下发全体 "+d.optInt("distributed_count")+" 位成员";
                if(rulesStatus!=null)rulesStatus.setText(msg+"（无需回复确认）。");
                toast(msg);fetchMessages();
            }else err(d,e,ch);});
    }
    void renderRules(){
        if(rulesListBox==null||builtinBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"rules")){dirtyRules=true;return;}
        String sig=jsonArrayHash(customRules)+"|"+jsonArrayHash(builtinSections)+"|"+expandedBuiltin+"|"+token.isEmpty()+"|"+builtinDraftSig().hashCode();
        if(sig.equals(sigRules))return;sigRules=sig;
        rulesListBox.removeAllViews();builtinBox.removeAllViews();
        if(token.isEmpty()){
            rulesListBox.addView(tv("先填群主令牌后查看。",13,SUB,false));
            builtinBox.addView(tv("先填群主令牌后查看。",13,SUB,false));return;}
        if(customRules.length()==0)rulesListBox.addView(tv("暂无自定义规则。在上面写一条，一键上传后会出现在这里。",13,SUB,false));
        for(int i=0;i<customRules.length();i++){
            JSONObject r=customRules.optJSONObject(i);if(r==null)continue;
            final int rid=r.optInt("id");final String content=clean(r,"content");
            LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(12),dp(10),dp(12),dp(10));box.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,-2);blp.bottomMargin=dp(8);
            TextView tvv=tv((i+1)+". "+content,14,TEXT,false);tvv.setTextIsSelectable(true);box.addView(tvv);
            String meta=clean(r,"updated_at");String by=clean(r,"updated_by_name");
            if(!meta.isEmpty()){TextView mt=tv("更新 "+meta+(by.isEmpty()?"":" · "+by),11.5f,SUB,false);
                mt.setPadding(0,dp(6),0,0);box.addView(mt);}
            LinearLayout br=hbox();LinearLayout.LayoutParams brlp=new LinearLayout.LayoutParams(-1,-2);brlp.topMargin=dp(8);
            Button edit=pill("修改",CARD,TEXT);edit.setOnClickListener(v->editRule(rid,content));
            Button del=pill("删除",UiTokens.DANGER,UiTokens.ON_PRIMARY);del.setOnClickListener(v->confirmDeleteRule(rid,content));
            br.addView(edit,new LinearLayout.LayoutParams(0,dp(50),1));
            LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(0,dp(36),1);dlp.leftMargin=dp(8);br.addView(del,dlp);
            box.addView(br,brlp);rulesListBox.addView(box,blp);
        }
        if(builtinSections.length()==0)builtinBox.addView(tv("正在加载系统规则…点右上刷新；一直没有请检查电脑服务器连接。",13,SUB,false));
        for(int i=0;i<builtinSections.length();i++){
            JSONObject sec=builtinSections.optJSONObject(i);if(sec==null)continue;
            final int idx=i;
            final String key=clean(sec,"key");
            final String title=clean(sec,"title").isEmpty()?("系统规则 "+(i+1)):clean(sec,"title");
            final String body=RulesEdit.bodyOf(clean(sec,"body"),clean(sec,"content"));
            final boolean overridden=sec.optBoolean("overridden");
            final boolean hasDraft=hasBuiltinDraft(serverMode,key,title,body);
            final String expandKey=RulesEdit.expandKey(key,idx);
            boolean open=expandedBuiltin.contains(expandKey);
            LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(12),dp(10),dp(12),dp(10));box.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,-2);blp.bottomMargin=dp(8);
            LinearLayout hr=hbox();
            hr.addView(tv(title,14.5f,TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
            String badge=RulesEdit.badgeLabel(overridden,hasDraft);
            if(!badge.isEmpty()){
                TextView bv=tv(badge,11.5f,UiTokens.ON_PRIMARY,true);bv.setGravity(Gravity.CENTER);
                bv.setPadding(dp(10),dp(5),dp(10),dp(5));
                bv.setBackground(bg(overridden?VIOLET:UiTokens.WARNING_DARK,999,0));
                LinearLayout.LayoutParams bvlp=new LinearLayout.LayoutParams(-2,-2);bvlp.leftMargin=dp(8);
                hr.addView(bv,bvlp);
            }
            box.addView(hr);
            LinearLayout br=hbox();LinearLayout.LayoutParams brlp=new LinearLayout.LayoutParams(-1,-2);brlp.topMargin=dp(8);
            Button tg=pill(open?"收起":"展开",CARD,TEXT);
            tg.setOnClickListener(v->{if(expandedBuiltin.contains(expandKey))expandedBuiltin.remove(expandKey);else expandedBuiltin.add(expandKey);
                sigRules="";renderRules();});
            br.addView(tg,new LinearLayout.LayoutParams(0,dp(50),1));
            Button ed=pill("修改",VIOLET,UiTokens.ON_PRIMARY);
            ed.setOnClickListener(v->{if(rulesBusy){toast("正在处理上一条规则，请稍等");return;}editBuiltinRule(sec);});
            LinearLayout.LayoutParams edlp=new LinearLayout.LayoutParams(0,dp(50),1);edlp.leftMargin=dp(8);
            br.addView(ed,edlp);
            if(overridden){
                Button rs=pill("恢复默认",CARD,TEXT);
                rs.setOnClickListener(v->{if(rulesBusy){toast("正在处理上一条规则，请稍等");return;}confirmResetBuiltinRule(sec);});
                LinearLayout.LayoutParams rslp=new LinearLayout.LayoutParams(0,dp(50),1);rslp.leftMargin=dp(8);
                br.addView(rs,rslp);
            }
            for(int bi=0;bi<br.getChildCount();bi++){Button bb=(Button)br.getChildAt(bi);
                bb.setTextSize(UiTokens.textSize(13f));bb.setPadding(dp(4),0,dp(4),0);bb.setSingleLine(false);bb.setMaxLines(2);}
            box.addView(br,brlp);
            if(open){TextView cv=tv(body.isEmpty()?"（正文为空）":body,13,SUB,false);cv.setTextIsSelectable(true);
                cv.setPadding(0,dp(8),0,0);box.addView(cv);
                Button cp=pill("复制这一段",CARD,TEXT);
                cp.setOnClickListener(v->{copyText(body);toast("已复制");});
                LinearLayout.LayoutParams cplp=new LinearLayout.LayoutParams(-1,dp(50));cplp.topMargin=dp(8);
                box.addView(cp,cplp);}
            builtinBox.addView(box,blp);
        }
    }
    void editBuiltinRule(JSONObject sec){
        final String key=clean(sec,"key");
        final String curTitle=clean(sec,"title");
        final String curBody=RulesEdit.bodyOf(clean(sec,"body"),clean(sec,"content"));
        final boolean overridden=sec.optBoolean("overridden");
        final String modeAtOpen=serverMode, serverAtOpen=server();
        if(!RulesEdit.editable(key,sec.has("editable"),sec.optBoolean("editable"))){
            String msg=key.isEmpty()
                ? RulesEdit.unsupportedMessage(modeAtOpen,false)+"（服务器未下发这条规则的 key，无法定位保存。）"
                : "这条系统规则服务器标记为不可修改（editable=false），未保存。";
            if(rulesStatus!=null)rulesStatus.setText(msg);
            new AlertDialog.Builder(this,dlgTheme()).setTitle("不能修改这条系统规则")
                .setMessage(msg).setPositiveButton("知道了",null).show();
            return;
        }
        JSONObject draft=builtinDraft(modeAtOpen,key);
        boolean draftDiff=draft!=null&&RulesEdit.draftDiffers(draft.optString("title"),draft.optString("body"),curTitle,curBody);
        String initTitle=draftDiff?draft.optString("title"):curTitle;
        String initBody=draftDiff?draft.optString("body"):curBody;
        // 外层固定高：字段区可滚动，状态+按钮固定在底部，窄屏/大字体也点得到保存
        LinearLayout outer=new LinearLayout(this);outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(18),dp(8),dp(18),dp(12));
        ScrollView sv=new ScrollView(this);sv.setFillViewport(false);
        LinearLayout wrap=new LinearLayout(this);wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0,0,0,dp(6));
        wrap.addView(tv("当前：电脑服务器"
            +(overridden?" · 已修改（可恢复默认）":" · 当前为默认规则")
            +"。保存后写入服务器并刷新规则列表；失败会明示原因，草稿已保留。",12.5f,SUB,false));
        TextView titleLabel=tv("标题",14,TEXT,true);titleLabel.setPadding(0,dp(12),0,dp(6));wrap.addView(titleLabel);
        EditText titleIn=dlg(new EditText(this));titleIn.setHint("规则标题");
        titleIn.setText(initTitle);titleIn.setTextSize(UiTokens.textSize(15f));titleIn.setMaxLines(3);
        titleIn.setGravity(Gravity.CENTER_VERTICAL);
        wrap.addView(titleIn,new LinearLayout.LayoutParams(-1,-2));
        TextView bodyLabel=tv("正文",14,TEXT,true);bodyLabel.setPadding(0,dp(12),0,dp(6));wrap.addView(bodyLabel);
        EditText bodyIn=dlg(new EditText(this));bodyIn.setHint("规则正文");
        bodyIn.setText(initBody);bodyIn.setTextSize(UiTokens.textSize(14.5f));
        bodyIn.setGravity(Gravity.TOP);bodyIn.setMinLines(8);
        bodyIn.setPadding(dp(14),dp(12),dp(14),dp(12));
        wrap.addView(bodyIn,new LinearLayout.LayoutParams(-1,-2));
        sv.addView(wrap,new ScrollView.LayoutParams(-1,-2));
        int maxH=(int)(getResources().getDisplayMetrics().heightPixels*0.78f);
        outer.addView(sv,new LinearLayout.LayoutParams(-1,Math.max(dp(160),maxH-dp(190))));
        TextView status=tv(draftDiff?"已载入未保存草稿，改好后点保存；点取消草稿仍保留。":"",12.5f,
            UiTokens.warningText(dark),false);
        status.setPadding(0,dp(8),0,0);status.setMaxLines(5);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);outer.addView(status);
        LinearLayout btnRow=hbox();LinearLayout.LayoutParams brlp=new LinearLayout.LayoutParams(-1,-2);brlp.topMargin=dp(10);
        Button cancelBtn=pill("取消",INPUT,TEXT);
        Button saveBtn=pill("保存到服务器",VIOLET,UiTokens.ON_PRIMARY);
        cancelBtn.setTextSize(UiTokens.textSize(13.5f));cancelBtn.setPadding(dp(4),0,dp(4),0);
        cancelBtn.setSingleLine(false);cancelBtn.setMaxLines(2);
        saveBtn.setTextSize(UiTokens.textSize(13.5f));saveBtn.setPadding(dp(4),0,dp(4),0);
        saveBtn.setSingleLine(false);saveBtn.setMaxLines(2); // 320dp+大字体时换行不截断
        btnRow.addView(cancelBtn,new LinearLayout.LayoutParams(0,dp(56),1));
        LinearLayout.LayoutParams svlp=new LinearLayout.LayoutParams(0,dp(56),1);svlp.leftMargin=dp(8);
        btnRow.addView(saveBtn,svlp);outer.addView(btnRow,brlp);
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme()).setTitle("修改系统规则")
            .setView(outer).create();
        dialog.setCanceledOnTouchOutside(false);
        TextWatcher watcher=new TextWatcher(){
            public void beforeTextChanged(CharSequence a,int b,int c,int d){}
            public void onTextChanged(CharSequence a,int b,int c,int d){
                saveBuiltinDraft(modeAtOpen,key,titleIn.getText().toString(),bodyIn.getText().toString());}
            public void afterTextChanged(Editable a){}};
        titleIn.addTextChangedListener(watcher);bodyIn.addTextChangedListener(watcher);
        cancelBtn.setOnClickListener(v->{
            String t=titleIn.getText().toString(),b=bodyIn.getText().toString();
            if(RulesEdit.draftDiffers(t,b,curTitle,curBody)){
                saveBuiltinDraft(modeAtOpen,key,t,b);
                if(rulesStatus!=null)rulesStatus.setText("已取消保存，草稿已按当前线路保留，下次点修改可继续。");
                toast("草稿已保留");
            }else clearBuiltinDraft(modeAtOpen,key);
            dialog.dismiss();sigRules="";renderRules();
        });
        saveBtn.setOnClickListener(v->{
            if(rulesBusy){toast("正在处理上一条规则，请稍等");return;}
            final String t=titleIn.getText().toString().trim();
            final String b=bodyIn.getText().toString().trim();
            String bad=RulesEdit.validate(key,t,b);
            if(!bad.isEmpty()){
                status.setText("⚠ "+bad+"编辑内容已保留。");status.setTextColor(UiTokens.DANGER);
                toast(bad);
                if(t.isEmpty()||t.length()>RulesEdit.MAX_TITLE)titleIn.requestFocus();else bodyIn.requestFocus();
                return;
            }
            saveBuiltinDraft(modeAtOpen,key,t,b);
            JSONObject req=new JSONObject();
            try{req.put("key",key);req.put("title",t);req.put("body",b);}catch(Exception ignored){}
            setRulesBusy(true,"正在保存系统规则「"+t+"」到电脑服务器…");
            saveBtn.setEnabled(false);cancelBtn.setEnabled(false);saveBtn.setText("保存中…");
            status.setText("正在保存到服务器…");status.setTextColor(SUB);
            Net.api(serverAtOpen,token,"POST",RulesEdit.ACTION_UPDATE,req,(d,e,ch)->{
                setRulesBusy(false,null);
                boolean sameLine=modeAtOpen.equals(serverMode);
                if(d!=null&&d.optBoolean("ok")){
                    clearBuiltinDraft(modeAtOpen,key);
                    expandedBuiltin.add(RulesEdit.expandKey(key,0));
                    String msg=RulesEdit.successMessage(false,t,d.optInt("distributed_count"));
                    dialog.dismiss();
                    if(rulesStatus!=null)rulesStatus.setText(msg);
                    toast(msg);
                    if(sameLine){applyRulesPayload(d);fetchRules(msg);fetchMessages();}
                    else{toast("已保存到电脑服务器"
                        +"，当前线路列表按当前服务器刷新");fetchRules();}
                }else{
                    String msg=rulesFailureText(modeAtOpen,false,d,e);
                    saveBuiltinDraft(modeAtOpen,key,titleIn.getText().toString(),bodyIn.getText().toString());
                    saveBtn.setEnabled(true);cancelBtn.setEnabled(true);saveBtn.setText("保存到服务器");
                    status.setText("⚠ "+msg);status.setTextColor(UiTokens.DANGER);
                    if(rulesStatus!=null)rulesStatus.setText(msg);
                    setConnection(false,msg);toast(msg);
                    sigRules="";renderRules();
                }
            });
        });
        dialog.show();
        if(dialog.getWindow()!=null)dialog.getWindow().setLayout(
            (int)(getResources().getDisplayMetrics().widthPixels*0.94f),
            android.view.WindowManager.LayoutParams.WRAP_CONTENT);
    }
    void confirmResetBuiltinRule(JSONObject sec){
        final String key=clean(sec,"key");
        final String title=clean(sec,"title").isEmpty()?"这条系统规则":clean(sec,"title");
        final String modeAtOpen=serverMode, serverAtOpen=server();
        if(key.isEmpty()){
            String msg=RulesEdit.unsupportedMessage(modeAtOpen,true)+"（服务器未下发这条规则的 key。）";
            if(rulesStatus!=null)rulesStatus.setText(msg);
            new AlertDialog.Builder(this,dlgTheme()).setTitle("不能恢复默认")
                .setMessage(msg).setPositiveButton("知道了",null).show();
            return;
        }
        new AlertDialog.Builder(this,dlgTheme()).setTitle("恢复默认规则？")
            .setMessage("「"+title+"」已修改的内容将被清除，恢复服务器默认标题和正文；这条的草稿也会清除。确定恢复吗？")
            .setPositiveButton("恢复默认",(dd,w)->{
                if(rulesBusy){toast("正在处理上一条规则，请稍等");return;}
                JSONObject req=new JSONObject();try{req.put("key",key);}catch(Exception ignored){}
                setRulesBusy(true,"正在恢复默认「"+title+"」…");
                Net.api(serverAtOpen,token,"POST",RulesEdit.ACTION_RESET,req,(d,e,ch)->{
                    setRulesBusy(false,null);
                    boolean sameLine=modeAtOpen.equals(serverMode);
                    if(d!=null&&d.optBoolean("ok")){
                        clearBuiltinDraft(modeAtOpen,key);
                        String msg=RulesEdit.successMessage(true,title,d.optInt("distributed_count"));
                        if(rulesStatus!=null)rulesStatus.setText(msg);
                        toast(msg);
                        if(sameLine){applyRulesPayload(d);fetchRules(msg);fetchMessages();}
                        else fetchRules();
                    }else{
                        String msg=rulesFailureText(modeAtOpen,true,d,e);
                        if(rulesStatus!=null)rulesStatus.setText(msg);
                        setConnection(false,msg);toast(msg);
                        sigRules="";renderRules();
                    }
                });
            }).setNegativeButton("取消",null).show();
    }
    void editRule(int rid,String content){
        EditText in=new EditText(this);in.setText(content);in.setSelection(content.length());
        in.setTextColor(TEXT);in.setHintTextColor(SUB);in.setGravity(Gravity.TOP);
        in.setMinLines(3);in.setMaxLines(6);in.setPadding(dp(14),dp(12),dp(14),dp(12));
        in.setBackground(bg(INPUT,16,LINE));
        TextView status=tv("",12.5f,UiTokens.DANGER,false);status.setPadding(0,dp(8),0,0);
        LinearLayout wrap=new LinearLayout(this);wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16),dp(6),dp(16),dp(6));wrap.addView(in);wrap.addView(status);
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme()).setTitle("修改规则").setView(wrap)
            .setPositiveButton("保存并下发全体",null).setNegativeButton("取消",null).create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnShowListener(dd->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(rulesBusy){toast("正在处理上一条规则，请稍等");return;}
            String t=in.getText().toString().trim();
            if(t.isEmpty()){status.setText("⚠ 规则不能为空，编辑内容已保留。");toast("规则不能为空");in.requestFocus();return;}
            if(t.length()>1000){status.setText("⚠ 单条规则最多 1000 字，编辑内容已保留。");toast("单条规则最多 1000 字");return;}
            JSONObject req=new JSONObject();
            try{req.put("id",rid);req.put("content",t);req.put("distribute",true);}catch(Exception ignored){}
            setRulesBusy(true,"正在保存修改并下发全体…");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            status.setText("正在保存…");status.setTextColor(SUB);
            Net.api(server(),token,"POST","admin_update_rule",req,(res,e,ch)->{
                setRulesBusy(false,null);
                if(res!=null&&res.optBoolean("ok")){applyRulesPayload(res);dialog.dismiss();
                    String msg="✅ 已修改并下发 "+res.optInt("distributed_count")+" 位成员";
                    if(rulesStatus!=null)rulesStatus.setText(msg);toast(msg);fetchMessages();
                }else{
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                    String msg="保存失败，未保存："+friendlyErr(res,e)+"。编辑内容已保留，可改好后重试。";
                    status.setText("⚠ "+msg);status.setTextColor(UiTokens.DANGER);
                    if(rulesStatus!=null)rulesStatus.setText(msg);
                    setConnection(false,msg);toast(msg);
                }});
        }));
        dialog.show();
    }
    void confirmDeleteRule(int rid,String content){
        new AlertDialog.Builder(this,dlgTheme()).setTitle("删除这条规则？")
            .setMessage(content+"\n\n删除后立刻下发全体作废，不能恢复。")
            .setPositiveButton("删除并下发",(d,w)->{
                JSONObject req=new JSONObject();try{req.put("id",rid);}catch(Exception ignored){}
                setRulesBusy(true,"正在删除并下发全体…");
                Net.api(server(),token,"POST","admin_delete_rule",req,(dd,e,ch)->{
                    setRulesBusy(false,null);
                    if(dd!=null&&dd.optBoolean("ok")){applyRulesPayload(dd);
                        String msg="✅ 已删除并下发 "+dd.optInt("distributed_count")+" 位成员";
                        if(rulesStatus!=null)rulesStatus.setText(msg);toast(msg);fetchMessages();
                    }else{String msg="删除失败，未删除："+friendlyErr(dd,e);
                        if(rulesStatus!=null)rulesStatus.setText(msg);
                        setConnection(false,msg);toast(msg);}});
            }).setNegativeButton("取消",null).show();
    }
    // ---------- 聊天分类：总聊天置顶 + 项目各自独立（v2.9.13） ----------
    java.util.List<ChatScope.SessionRef> chatSessionRefs(){
        java.util.List<ChatScope.SessionRef> out=new java.util.ArrayList<>();
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(!sessionKindMatchesObj("chat",x))continue;
            // 服务器字段为准：普通项目不再因本地误记挂⚑总分工标签
            boolean total=isTotalDivisionSessionObj(x);
            String hint=clean(x,"scope")+" "+clean(x,"chat_scope")+" "+clean(x,"category");
            boolean flag=!total&&(x.optBoolean("is_general")||x.optBoolean("general")
                ||x.optBoolean("is_main"));
            String gs=clean(x,"group_scope");
            int pin=x.has("pin_order")?x.optInt("pin_order",999)
                :"tech".equals(gs)?1:"test".equals(gs)?2:999;
            out.add(new ChatScope.SessionRef(x.optInt("id"),x.optString("title"),
                hint.trim(),flag&&gs.isEmpty(),total,gs,pin));
        }
        return out;
    }
    int generalChatSessionId(){return ChatScope.generalSessionId(chatSessionRefs());}
    boolean isGeneralChat(int sessionId){
        return ChatScope.isGeneral(sessionId,generalChatSessionId());
    }
    String chatScopeLabel(int sessionId){
        return ChatScope.labelOf(sessionId,generalChatSessionId(),
            sessionTitle("chat",sessionId),isTotalDivisionSession(sessionId));
    }
    JSONObject findChatSession(int sessionId){
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(sessionKindMatchesObj("chat",x)&&x.optInt("id")==sessionId)return x;}
        return null;
    }
    /** 每会话独立草稿：切换前保存旧会话、切换后恢复新会话，互不覆盖。 */
    void saveChatDraftFor(int sessionId){
        if(sessionId<=0)return;
        String text=chatInput!=null?chatInput.getText().toString():chatDraft;
        if(text==null)text="";
        prefs().edit().putString(ChatScope.draftKey(serverMode,sessionId),text).apply();
        if(sessionId==chatSessionId)chatDraft=text;
    }
    void loadChatDraftFor(int sessionId){
        chatDraft=sessionId<=0?"":prefs().getString(ChatScope.draftKey(serverMode,sessionId),"");
        if(chatDraft==null)chatDraft="";
        if(chatInput!=null){
            if(!chatDraft.equals(chatInput.getText().toString()))chatInput.setText(chatDraft);
            chatInput.setSelection(chatInput.getText().length());
            chatInput.setHint("");
        }
    }
    /** 内容缓存按会话+频道隔离：先显示上次稳定快照，再增量同步。 */
    void saveChatCache(){
        if(chatSessionId<=0)return;
        String channel=loadedChannel==null||loadedChannel.isEmpty()
            ?desiredChannel():loadedChannel;
        String key=ChatScope.cacheKey(serverMode,chatSessionId,channel);
        chatMsgCache.put(key,messages);
        chatMsgCacheLast.put(key,lastMsgId);
        chatMsgCacheDiscuss.put(key,localDiscussionActive);
    }
    void restoreChatCache(int sessionId,String channel){
        String key=ChatScope.cacheKey(serverMode,sessionId,channel);
        JSONArray cached=chatMsgCache.get(key);
        messages=cached==null?new JSONArray():cached;
        Long last=chatMsgCacheLast.get(key);
        lastMsgId=last==null?0:last;
        // 缓存里已有消息时水位取缓存最大 id，增量只拉更新的，不重复拉全量
        for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);
            if(m!=null)lastMsgId=Math.max(lastMsgId,m.optLong("id"));}
        firstMsgs=messages.length()==0;
        Boolean disc=chatMsgCacheDiscuss.get(key);
        localDiscussionActive=disc!=null&&disc;
        if(localDiscussionActive)discussionStarted=true;
        loadedChannel=channel;
    }
    void clearChatCacheForSession(int sessionId){
        java.util.Iterator<String> it=chatMsgCache.keySet().iterator();
        while(it.hasNext()){String k=it.next();
            if(k.contains(":"+sessionId+":")){it.remove();
                chatMsgCacheLast.remove(k);chatMsgCacheDiscuss.remove(k);}}
    }
    java.util.List<String> sessionMemberNames(JSONObject x){
        java.util.List<String> out=new java.util.ArrayList<>();
        if(x!=null){JSONArray a=x.optJSONArray("member_names");
            if(a!=null)for(int i=0;i<a.length();i++)out.add(a.optString(i));}
        out=GroupMembers.dedupe(out);
        if(out.isEmpty()&&x!=null){
            boolean general=x.optBoolean("is_general")||x.optInt("id")==generalChatSessionId();
            out=GroupMembers.fallbackNames(clean(x,"group_scope"),x.optString("title"),general);
        }
        return out;
    }
    java.util.Map<String,String> sessionMemberRoles(JSONObject x){
        java.util.Map<String,String> out=new java.util.LinkedHashMap<>();
        if(x!=null){JSONObject r=x.optJSONObject("member_roles");
            if(r!=null){java.util.Iterator<String> it=r.keys();
                while(it.hasNext()){String k=it.next();out.put(k,r.optString(k));}}}
        if(out.isEmpty()&&x!=null){
            boolean general=x.optBoolean("is_general")||x.optInt("id")==generalChatSessionId();
            out=GroupMembers.fallbackRoles(clean(x,"group_scope"),x.optString("title"),general);
        }
        return out;
    }
    String sessionDisplayTitle(JSONObject x){
        if(x==null)return "总聊天";
        if(x.optBoolean("is_general")||x.optInt("id")==generalChatSessionId())return "总聊天";
        String t=x.optString("title");return t.isEmpty()?"项目 #"+x.optInt("id"):t;
    }
    void updateGroupMemberBar(){
        if(groupMemberBar==null)return;
        JSONObject x=findChatSession(chatSessionId);
        java.util.List<String> names=sessionMemberNames(x);
        if(names.isEmpty()){groupMemberBar.setVisibility(View.GONE);return;}
        groupMemberBar.setVisibility(View.VISIBLE);
        String t="👥 "+GroupMembers.barText(sessionDisplayTitle(x),names,
            sessionMemberRoles(x),x==null?"":clean(x,"leader"))+"  ›";
        if(!t.equals(groupMemberBar.getText().toString()))groupMemberBar.setText(t);
    }
    void showGroupMembers(){
        JSONObject x=findChatSession(chatSessionId);
        java.util.List<String> names=sessionMemberNames(x);
        java.util.Map<String,String> roles=sessionMemberRoles(x);
        String leader=x==null?"":clean(x,"leader");
        StringBuilder b=new StringBuilder();
        for(String n:names){
            String role=GroupMembers.shortRole(n,roles,leader);
            String st="";
            for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
                if(m!=null&&n.equals(clean(m,"name"))){
                    String v=clean(m,"presence");if(v.isEmpty())v=clean(m,"status");
                    st="online".equals(v)?" · 在线":"busy".equals(v)?" · 忙碌"
                        :"offline".equals(v)?" · 离线":v.isEmpty()?"":" · "+v;break;}}
            if("老板".equals(n))st=" · 群主";
            b.append(n);if(!role.isEmpty()&&!role.equals(n))b.append("（").append(role).append("）");
            b.append(st).append("\n");
        }
        String scope=x==null?"":clean(x,"group_scope");
        b.append("\n").append("tech".equals(scope)?"隔离：只有技术组成员、老板、助理、凤雏能看能发，测试组看不到。"
            :"test".equals(scope)?"隔离：只有测试组成员、老板、助理、凤雏能看能发，技术组看不到。"
            :"总群只发需全员知道的消息，平时在自己归属群聊天。");
        new AlertDialog.Builder(this,dlgTheme())
            .setTitle(sessionDisplayTitle(x)+"成员（"+names.size()+"人）")
            .setMessage(b.toString().trim()).setPositiveButton("知道了",null).show();
    }
    /** 聊天页分类条：总聊天→技术组→测试组置顶隔离 + 项目；签名不变不重建不跳。 */
    void renderChatScopeChips(){
        updateGroupMemberBar();
        if(chatScopeRow==null)return;
        java.util.List<ChatScope.SessionRef> ordered=
            ChatScope.orderedForList(chatSessionRefs());
        int generalId=generalChatSessionId();
        StringBuilder sig=new StringBuilder();
        sig.append(dark).append('|').append(serverMode).append('|').append(chatSessionId)
            .append('|').append(newChatSessionIds);
        for(ChatScope.SessionRef r:ordered){sig.append('|').append(r.id).append(':').append(r.title)
            .append(r.totalDivision?":total":"").append(':').append(r.groupScope)
            .append(':').append(sessionMemberNames(findChatSession(r.id)).size());}
        if(sig.toString().equals(sigChatScope))return;
        sigChatScope=sig.toString();
        int keepX=chatScopeScroll==null?0:chatScopeScroll.getScrollX();
        chatScopeRow.removeAllViews();
        if(ordered.isEmpty()){
            TextView t=tv("🏠 总聊天",12.5f,UiTokens.ON_PRIMARY,true);
            t.setGravity(Gravity.CENTER);t.setPadding(dp(12),0,dp(12),0);
            t.setBackground(bg(UiTokens.HEADER_BUTTON_BG,999,0));t.setTextColor(UiTokens.PRIMARY_DARK);
            chatScopeRow.addView(t,new LinearLayout.LayoutParams(-2,dp(36)));
        }
        for(ChatScope.SessionRef r:ordered){
            boolean general=r.id==generalId;
            boolean cur=r.id==chatSessionId;
            int mc=sessionMemberNames(findChatSession(r.id)).size();
            String cnt=mc>0?" ("+mc+"人)":"";
            String label=general?"🏠 总聊天"+cnt:r.isGroup()?"◈ "+r.title+cnt:r.totalDivision
                ?ChatMode.sessionListTitle(r.title.length()>10?r.title.substring(0,10)+"…":r.title,true,r.id)
                :"◈ "+(r.title.isEmpty()?"项目 #"+r.id
                :r.title.length()>10?r.title.substring(0,10)+"…":r.title);
            boolean hasNew=!cur&&newChatSessionIds.contains(r.id);
            Button chip=pill((cur?"✓ ":"")+ChatMode.chipLabelWithNew(label,hasNew),
                cur?UiTokens.ON_PRIMARY:hasNew?UiTokens.DANGER:(UiTokens.headerChip(dark)),
                cur?UiTokens.PRIMARY_DARK:UiTokens.ON_PRIMARY);
            chip.setTextSize(UiTokens.textSize(12.5f));chip.setSingleLine(true);
            chip.setPadding(dp(10),0,dp(10),0);chip.setMinHeight(dp(36));chip.setMinimumHeight(dp(36));
            chip.setContentDescription(general?ChatScope.GENERAL_DESC
                :r.totalDivision?"总分工专属会话，消息只进总分工，不串普通聊天"
                :ChatScope.projectDesc(r.title));
            final int fid=r.id;
            final boolean fTotal=r.totalDivision;
            chip.setOnClickListener(v->{
                if(fid!=chatSessionId)switchChatSession(fid,true);
                showPage(!fTotal&&"discuss".equals(section)?"discuss":"chat");
                scrollChatBottom();
            });
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(36));
            if(chatScopeRow.getChildCount()>0)lp.leftMargin=dp(6);
            chatScopeRow.addView(chip,lp);
        }
        if(chatSessionsBtn!=null){
            boolean anyNew=!newChatSessionIds.isEmpty();
            chatSessionsBtn.setText(anyNew?"分类 ●新":"分类");
            chatSessionsBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(UiTokens.OVERLAY_ON_DARK),
                bg(anyNew?UiTokens.DANGER:(UiTokens.headerChip(dark)),999,0),bg(UiTokens.MASK,999,0)));
            chatSessionsBtn.setTextColor(UiTokens.ON_PRIMARY);}
        Button add=pill("＋ 新建项目",UiTokens.headerChip(dark),UiTokens.ON_PRIMARY);
        add.setTextSize(UiTokens.textSize(12.5f));add.setSingleLine(true);
        add.setPadding(dp(10),0,dp(10),0);add.setMinHeight(dp(36));add.setMinimumHeight(dp(36));
        add.setOnClickListener(v->showCreateProject());
        LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(-2,dp(36));alp.leftMargin=dp(6);
        chatScopeRow.addView(add,alp);
        if(chatScopeScroll!=null&&keepX>0)
            chatScopeScroll.post(()->chatScopeScroll.scrollTo(keepX,0));
    }
    /** 成员显示名统一入口：名字·岗位（服务器新岗位优先），@提醒仍用原名。 */
    String memberDisplayName(int memberId,String name){
        JSONObject m=memberId>0?findMember(memberId):null;
        if(m==null&&name!=null&&!name.trim().isEmpty()){
            for(int i=0;i<members.length();i++){JSONObject x=members.optJSONObject(i);
                if(x!=null&&name.trim().equals(clean(x,"name"))){m=x;break;}}
        }
        if(m!=null)return MemberTitle.displayName(clean(m,"name"),clean(m,"title"),
            clean(m,"duty"),m.optString("role"));
        return MemberTitle.displayName(name,"","","");
    }
    String memberDisplayName(JSONObject m){
        if(m==null)return "成员";
        return MemberTitle.displayName(clean(m,"name"),clean(m,"title"),
            clean(m,"duty"),m.optString("role"));
    }
    boolean sessionExists(String kind,int id){
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(sessionKindMatchesObj(kind,x)&&x.optInt("id")==id)return true;}
        return false;
    }
    // 用户正在用聊天页时不抢：打字/有草稿、搜索、勾选、上翻看历史、手动锁定旧会话、在别的页面，都只提醒
    boolean chatBusyForAutoFollow(){
        if(chatSessionPinned)return true;
        if(!"chat".equals(section))return true;
        if(chatSelectMode||!chatQuery.isEmpty())return true;
        if(chatSearchRow!=null&&chatSearchRow.getVisibility()==View.VISIBLE)return true;
        if(chatInput!=null&&!chatInput.getText().toString().trim().isEmpty())return true;
        return !chatNearBottom;
    }
    void fetchSessions(){if(token.isEmpty()||fetchingSessions)return;fetchingSessions=true;
        final int seq=++seqSessions;
        Net.api(server(),token,"GET","sessions",null,(d,e,ch)->{
        if(seq!=seqSessions)return;fetchingSessions=false;
        if(d!=null&&d.optBoolean("ok")){JSONArray a=d.optJSONArray("sessions");if(a!=null){JSONArray kept=new JSONArray();for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x!=null&&deletedSessionIds.contains(x.optInt("id"))&&x.optInt("id")>0)continue;kept.put(x);}sessions=kept;}
            for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
                if(isTotalDivisionSessionObj(x))rememberTotalDivisionSession(x.optInt("id"));}
            // 服务器字段为准：清掉 known 里把普通项目误记成总分工的 stale 记录
            pruneKnownTotalDivisionIds();
            // 总分工模式却停在服务器确认的空普通项目：不假装总分工，去总分工看板
            JSONObject curSess=findSessionById(chatSessionId);
            if(ChatMode.TOTAL_DIVISION.equals(chatMode)&&curSess!=null
                    &&!isTotalDivisionSessionObj(curSess)
                    &&ChatMode.isEmptyOrdinaryProject(curSess.optInt("item_count"),
                        sessLastId(curSess),chatSessionId==generalChatSessionId(),false)
                    &&("chat".equals(section)||"discuss".equals(section))){
                chatMode=ChatMode.NORMAL;discussionStarted=false;saveChatMode();
                toast("该项目不是总分工会话，已打开总分工看板");
                showPage("chiefSplit");
            }
            // 列表到齐后校正当前模式：总分工会话强制总分工，非总分工残留总分工回普通
            String resolved=ChatMode.resolveModeForSession(chatMode,
                isTotalDivisionSession(chatSessionId));
            if(!resolved.equals(chatMode)){chatMode=resolved;discussionStarted=false;
                saveChatMode();updateChatModeTitle();renderChatModes();updateChatPartitionUi();}
            JSONObject latest=latestSession("chat");
            if(latest!=null){latestChatSessionId=latest.optInt("id");latestChatLastId=sessLastId(latest);}
            boolean firstSessionsLoad=!sessionsInit;
            if(firstSessionsLoad){
                sessionsInit=true;
                chatArrivalBaseline=latestChatLastId;
                // 默认启动落总聊天：停在空普通项目/已不存在会话都落总聊天；
                // 有内容的项目与总分工会话保持上次位置，不抢不串
                int generalId=generalChatSessionId();
                JSONObject cur0=findSessionById(chatSessionId);
                boolean emptyOrdinary=cur0!=null&&ChatMode.isEmptyOrdinaryProject(
                    cur0.optInt("item_count"),sessLastId(cur0),
                    chatSessionId==generalId,isTotalDivisionSessionObj(cur0));
                int landing=ChatMode.landingChatSessionId(chatSessionId,generalId,
                    cur0!=null||knownTotalDivisionIds().contains(chatSessionId),
                    emptyOrdinary);
                if(landing!=chatSessionId)
                    // 落总聊天即锁定，项目新消息只提醒不抢切；用户可在工具里开自动跟随
                    switchChatSession(landing,true);
                else{
                    for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
                        if(sessionKindMatchesObj("chat",x)&&x.optInt("id")==chatSessionId)
                            seenChatLastId=Math.max(seenChatLastId,sessLastId(x));}
                }
                JSONObject lt=latestSession("task");
                if(lt!=null&&(taskSessionId==0||!sessionExists("task",taskSessionId))
                        &&lt.optInt("id")!=taskSessionId)
                    switchTaskSession(lt.optInt("id"));
            }else if(latest!=null&&latestChatSessionId!=chatSessionId&&latestChatLastId>chatArrivalBaseline){
                chatArrivalBaseline=latestChatLastId;
            }
            // 新消息水位重算：总聊天/其他项目有新消息只红标+角标提醒，不抢切当前项目
            refreshNewChatSessions(firstSessionsLoad);refreshNavSel();
            updateChatModeTitle();renderChatScopeChips();
            if(taskSessTitle!=null&&!sessionTitle("task",taskSessionId).equals(taskSessTitle.getText().toString()))
                taskSessTitle.setText(sessionTitle("task",taskSessionId));
            renderSessions();if("report".equals(section))renderReports();}});}
    void showCreateProject(){
        EditText name=new EditText(this);name.setHint("项目名称");name.setSingleLine(true);
        name.setTextColor(TEXT);name.setHintTextColor(SUB);name.setPadding(dp(14),dp(10),dp(14),dp(10));
        name.setBackground(bg(INPUT,14,LINE));
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);f.setPadding(dp(20),dp(8),dp(20),0);f.addView(name);
        f.addView(tv("新建项目单独聊天，只讨论当前项目；总聊天（全体成员、规则更新等杂事）和其他项目保留并行，不串话。",12,SUB,false));
        new AlertDialog.Builder(this,dlgTheme()).setTitle("＋ 新建项目").setView(f)
            .setPositiveButton("新建", (d,w)->{pendingProjectTitle=name.getText().toString().trim();createSession("chat",false);})
            .setNegativeButton("取消",null).show();
    }
    void createSession(String kind,boolean thenTaskForm){
        // 当前总分工模式新建项目建 total_division 专属会话；普通模式照旧 chat
        final String effKind=ChatMode.createKindForMode(chatMode,kind);
        final boolean total=ChatMode.isTotalDivisionKind(effKind);
        if(total&&creatingTotalDivisionSession){toast("正在新建总分工会话，请稍等");return;}
        if(token.isEmpty()){toast("先填群主令牌");
            if(total&&!isTotalDivisionSession(chatSessionId)){
                chatMode=ChatMode.NORMAL;updateChatModeTitle();renderChatModes();}
            return;}
        if(total)creatingTotalDivisionSession=true;
        JSONObject req=new JSONObject();try{req.put("kind",effKind);
            if(ChatMode.isChatLikeKind(effKind)){req.put("scope",ChatScope.PROJECT);req.put("chat_scope",ChatScope.PROJECT);req.put("is_general",false);}
            if(total){req.put("mode",ChatMode.TOTAL_DIVISION);req.put("chat_mode",ChatMode.TOTAL_DIVISION);
                req.put("partition",ChatMode.PARTITION_TOTAL_DIVISION);
                req.put("channel",ChatMode.TOTAL_DIVISION);}
            if(pendingProjectTitle!=null&&!pendingProjectTitle.isEmpty())req.put("title",pendingProjectTitle);
            else if(total)req.put("title","总分工");
        }catch(Exception ignored){} pendingProjectTitle="";
        final String modeAtStart=serverMode;
        final java.util.Set<Integer> preExistingIds=new java.util.HashSet<>();
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(x!=null)preExistingIds.add(x.optInt("id"));}
        Net.api(server(),token,"POST","session_create",req,(d,e,ch)->{
            if(total)creatingTotalDivisionSession=false;
            if(!modeAtStart.equals(serverMode))return;
            if(d!=null&&d.optBoolean("ok")){JSONObject sess=d.optJSONObject("session");
                int id=sess==null?0:sess.optInt("id");
                if(id<=0)id=d.optInt("session_id",0);
                if(!ChatMode.validSessionId(id)){
                    toast("新建失败：服务器没返回会话编号，未切换会话，请重试");
                    if(total&&!isTotalDivisionSession(chatSessionId)){
                        chatMode=ChatMode.NORMAL;updateChatModeTitle();renderChatModes();}
                    err(d,"session_create 未返回有效 session id",ch);return;}
                if(ChatMode.isChatLikeKind(effKind)){
                    // 服务器字段为准：请求总分工但服务器返回普通项目时绝不误记/不进入空项目，
                    // 打开总分工看板；刚新建的空普通项目顺手清理，原有项目绝不删。
                    boolean respTotal=isTotalDivisionSessionObj(sess);
                    if(total&&sess!=null&&!respTotal){
                        forgetTotalDivisionSession(id);
                        if(!isTotalDivisionSession(chatSessionId)){
                            chatMode=ChatMode.NORMAL;discussionStarted=false;
                            updateChatModeTitle();renderChatModes();updateChatPartitionUi();}
                        toast("服务器没建成总分工专属会话，未进入空普通项目，已打开总分工看板");
                        showPage("chiefSplit");fetchChiefSplits(false);
                        if(!preExistingIds.contains(id)){
                            deletedSessionIds.add(id);
                            JSONObject del=new JSONObject();
                            try{del.put("id",id);del.put("session_id",id);}catch(Exception ignored){}
                            Net.api(server(),token,"POST","session_delete",del,
                                (dd,ee,cc)->fetchSessions());
                        }else fetchSessions();
                        return;
                    }
                    // sess 缺失时暂按请求记录，列表到齐后服务器字段校正/清误记
                    if(respTotal||total)rememberTotalDivisionSession(id);
                    // 先锁定新会话再拉列表，避免自动跟随把人抢回旧会话；
                    // 总分工新会话 loadChatMode 强制总分工，模式保持不串普通
                    switchChatSession(id,true);
                    if(respTotal||total){chatMode=ChatMode.TOTAL_DIVISION;discussionStarted=false;saveChatMode();
                        updateChatModeTitle();renderChatModes();updateChatPartitionUi();}
                    showPage("chat");
                    toast(respTotal||total?"已新建总分工会话，消息只进总分工，不串普通聊天"
                        :"已新建项目聊天，只讨论本项目；总聊天和其他项目不受影响");
                }else{switchTaskSession(id);showPage("tasks");toast("已新建任务，旧任务在历史里");
                    if(thenTaskForm)showTaskForm();}
                fetchSessions();
            }else{err(d,e,ch);toast("新建失败："+friendlyErr(d,e));
                if(total&&!isTotalDivisionSession(chatSessionId)){
                    chatMode=ChatMode.NORMAL;updateChatModeTitle();renderChatModes();}}});
    }
    void switchChatSession(int id){switchChatSession(id,true);}
    void switchChatSession(int id,boolean manual){
        if(manual)lastManualChatSwitchAt=System.currentTimeMillis();
        if(id==chatSessionId&&manual){
            // 手动点当前分类：只锁定当前总聊天/项目，不清空重拉、不丢草稿
            setChatPinned(true);renderChatScopeChips();updateDiscussChrome();
            return;
        }
        // 切换前保存旧会话的模式/草稿/内容快照，切换后恢复新会话各自的，绝不串话
        saveChatMode();saveChatDraftFor(chatSessionId);saveChatCache();
        chatSelectMode=false;chatSelected.clear();updateChatSelBar();
        chatQuery="";if(chatSearch!=null&&chatSearch.getText().length()>0)chatSearch.setText("");
        if(chatSearchRow!=null)chatSearchRow.setVisibility(View.GONE);
        chatSessionId=id;chatWindow=PerfLogic.CHAT_WINDOW;fileWindow=PerfLogic.FILE_WINDOW;
        prefs().edit().putInt(serverKey("chat_session_id"),id).apply();
        loadChatMode();chatDiscussionStatus="";
        loadChatDraftFor(id);
        // 手动选定总聊天/项目即锁定，自动跟随不抢切；自动落点不锁定
        setChatPinned(manual);
        for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
            if(sessionKindMatchesObj("chat",x)&&x.optInt("id")==id)
                seenChatLastId=Math.max(seenChatLastId,sessLastId(x));}
        if(id==latestChatSessionId)chatArrivalBaseline=Math.max(chatArrivalBaseline,latestChatLastId);
        // 眼前切到该会话才清它的新消息标；启动落点等非聊天页切换不误清总聊天提醒
        if("chat".equals(section)||"discuss".equals(section))markChatSessionSeen(id);
        else unreadChat=newChatSessionIds.size();
        // 作废旧会话在途请求；先恢复本会话稳定快照，再增量同步新消息
        seqMessages++;fetchingMessages=false;
        restoreChatCache(id,desiredChannel());
        sigFiles="";
        updateChatModeTitle();renderChatModes();renderChatStatus();syncSectionToPartition();
        renderChatScopeChips();updateDiscussChrome();
        renderChatFull(true);renderFiles();fetchMessages();refreshNavSel();renderSessions();
    }
    void switchTaskSession(int id){
        if(id==taskSessionId)return;
        taskSessionId=id;prefs().edit().putInt(serverKey("task_session_id"),id).apply();sigTasks="";
        seqTasks++;fetchingTasks=false;
        if(taskSessTitle!=null)taskSessTitle.setText(sessionTitle("task",id));
        tasks=new JSONArray();renderTasks();fetchTasks();refreshNavSel();renderSessions();
    }
    // 增量列表对齐：只增删/移动/替换变化的卡片，不整表 removeAllViews，保滚动位置与焦点
    void reconcileList(LinearLayout box,java.util.List<View> desired){
        ScrollView sv=null;View cur=box;
        while(cur!=null){if(cur instanceof ScrollView){sv=(ScrollView)cur;break;}
            ViewParent par=cur.getParent();cur=par instanceof View?(View)par:null;}
        final int keepY=sv==null?0:sv.getScrollY();
        boolean mutated=false;
        // 先移除不在 desired 里的旧项，再插入缺项/移动错位项：
        // 中间删一条、顶部插一条只动那一条，不把后面全部 remove+add 触发布局风暴
        java.util.Set<View> want=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        want.addAll(desired);
        for(int i=box.getChildCount()-1;i>=0;i--){
            if(!want.contains(box.getChildAt(i))){box.removeViewAt(i);mutated=true;}}
        for(int i=0;i<desired.size();i++){
            View v=desired.get(i);
            if(i<box.getChildCount()&&box.getChildAt(i)==v)continue;
            mutated=true;
            ViewParent par=v.getParent();
            if(par instanceof ViewGroup)((ViewGroup)par).removeView(v);
            box.addView(v,Math.min(i,box.getChildCount()));
        }
        if(mutated&&sv!=null&&keepY>0){final ScrollView fsv=sv;
            fsv.post(()->{if(fsv.getScrollY()!=keepY)fsv.scrollTo(fsv.getScrollX(),keepY);});}
        checkVisibleMediaLoads();
    }
    /** 媒体懒加载：图片缩略图/内嵌网页进视口才真加载，列表外不抢网络与主线程。 */
    void scheduleMediaLoad(View view,Runnable load){
        if(view==null||load==null)return;
        pendingMediaLoads.put(view,load);
        view.post(this::checkVisibleMediaLoads);
    }
    void checkVisibleMediaLoads(){
        if(pendingMediaLoads.isEmpty())return;
        java.util.List<View> ready=new java.util.ArrayList<>();
        for(java.util.Map.Entry<View,Runnable> e:pendingMediaLoads.entrySet()){
            View v=e.getKey();
            if(v==null||!v.isAttachedToWindow())continue;
            android.graphics.Rect r=new android.graphics.Rect();
            if(v.getGlobalVisibleRect(r)&&r.height()>0)ready.add(v);
        }
        for(View v:ready){
            Runnable load=pendingMediaLoads.remove(v);
            if(load!=null)load.run();
        }
    }
    void renderSessions(){
        if(!PerfLogic.shouldRenderNow(section,"chatSessions","taskSessions")){dirtySessions=true;return;}
        renderSessionList(chatSessBody,"chat");renderSessionList(taskSessBody,"task");
    }
    View sessionSectionHeader(String key,String text,java.util.Set<String> alive){
        alive.add(key);
        String sig=dark+"|"+text;
        View cached=sessionViews.get(key);
        if(cached==null||!sig.equals(sessionViewSigs.get(key))){
            TextView t=tv(text,13.5f,VIOLET,true);
            t.setPadding(dp(2),dp(6),dp(2),dp(8));
            cached=t;sessionViews.put(key,cached);sessionViewSigs.put(key,sig);
        }
        return cached;
    }
    void renderSessionList(LinearLayout box,String kind){
        if(box==null)return;
        java.util.List<View> desired=new java.util.ArrayList<>();
        java.util.Set<String> alive=new java.util.HashSet<>();
        // 聊天分类顺序：总聊天置顶，项目按新建在前；任务列表保持服务器顺序
        java.util.List<JSONObject> ordered=new java.util.ArrayList<>();
        if("chat".equals(kind)){
            java.util.Map<Integer,JSONObject> byId=new java.util.HashMap<>();
            for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
                if(sessionKindMatchesObj("chat",x))byId.put(x.optInt("id"),x);}
            for(ChatScope.SessionRef r:ChatScope.orderedForList(chatSessionRefs())){
                JSONObject x=byId.get(r.id);if(x!=null)ordered.add(x);}
        }else{
            for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
                if(x!=null&&kind.equals(x.optString("kind")))ordered.add(x);}
        }
        int generalId="chat".equals(kind)?generalChatSessionId():0;
        boolean projectHeaderAdded=false,groupHeaderAdded=false;
        for(JSONObject x:ordered){
            int id=x.optInt("id");
            boolean general="chat".equals(kind)&&id==generalId;
            if("chat".equals(kind)&&general)
                desired.add(sessionSectionHeader("chat:head-general",
                    "🏠 总聊天（置顶）",alive));
            boolean isGroup="chat".equals(kind)&&!clean(x,"group_scope").isEmpty();
            if(isGroup&&!groupHeaderAdded){
                groupHeaderAdded=true;
                desired.add(sessionSectionHeader("chat:head-group",
                    "◈ 分组群聊（隔离 · 只本组可见）",alive));
            }
            if("chat".equals(kind)&&!general&&!isGroup&&!projectHeaderAdded){
                projectHeaderAdded=true;
                desired.add(sessionSectionHeader("chat:head-project",
                    "◈ 项目聊天（每个项目单独聊）",alive));
            }
            boolean cur="chat".equals(kind)?id==chatSessionId:id==taskSessionId;
            boolean isLatest="chat".equals(kind)&&id==latestChatSessionId&&x.optInt("item_count")>0;
            boolean hasNew="chat".equals(kind)&&!cur&&(newChatSessionIds.contains(id)
                ||sessLastId(x)>seenChatLastId&&sessLastId(x)>chatArrivalBaseline-1&&unreadChat>0);
            boolean hasDraft="chat".equals(kind)
                &&!prefs().getString(ChatScope.draftKey(serverMode,id),"").trim().isEmpty();
            String key=kind+":"+id;alive.add(key);
            boolean totalSess="chat".equals(kind)&&isTotalDivisionSession(id);
            String sig=dark+"|"+x.optString("title")+"|"+x.optInt("item_count")+"|"+clean(x,"updated_at")
                +"|"+cur+"|"+isLatest+"|"+hasNew+"|"+general+"|"+hasDraft+"|"+totalSess
                +"|"+sessionMemberNames(x)+"|"+sessionMemberRoles(x)+"|"+clean(x,"leader");
            View cached=sessionViews.get(key);
            if(cached!=null&&sig.equals(sessionViewSigs.get(key))){
                desired.add(cached);continue;
            }
            LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(dp(10),dp(7),dp(10),dp(7));
            c.setBackground(bg(cur?(UiTokens.selectedContainer(dark)):CARD,20,cur?VIOLET:LINE));
            c.setElevation(dp(3));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(6);c.setLayoutParams(lp);
            LinearLayout hr=hbox();
            int mcount="chat".equals(kind)?sessionMemberNames(x).size():0;
            String mcnt=mcount>0?" ("+mcount+"人)":"";
            String title="chat".equals(kind)
                ?(general?"🏠 总聊天"+mcnt:isGroup?"◈ "+x.optString("title")+mcnt:totalSess
                    ?ChatMode.sessionListTitle(x.optString("title"),true,id)
                    :"◈ "+x.optString("title"))
                :x.optString("title");
            hr.addView(tv(title,14.5f,TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
            if(hasDraft)hr.addView(tv("有草稿  ",12.5f,UiTokens.WARNING,true));
            if(hasNew)hr.addView(tv("● 新消息  ",12.5f,UiTokens.DANGER,true));
            if(isLatest)hr.addView(tv("最新  ",12.5f,UiTokens.SUCCESS,true));
            if(cur)hr.addView(tv("当前",12.5f,VIOLET,true));
            boolean protectedSess=x.optBoolean("protected")||x.optBoolean("fixed")
                ||("chat".equals(kind)&&x.has("deletable")&&!x.optBoolean("deletable",true));
            if(id>0&&!protectedSess){Button del=pill("删除",UiTokens.DANGER,UiTokens.ON_PRIMARY);del.setTextSize(UiTokens.textSize(11.5f));del.setMinHeight(dp(30));del.setMinimumHeight(dp(30));del.setPadding(dp(8),0,dp(8),0);
                final int did=id;final String dtitle=x.optString("title");
                del.setOnClickListener(v->confirmDeleteSession(kind,did,dtitle));hr.addView(del);}
            c.addView(hr);
            if("chat".equals(kind)){
                c.addView(tv(general?"全体成员 · 只发需全员知道的消息，平时在归属群聊"
                    :isGroup?"隔离群聊 · 跨组看不到、发不了、不会被唤醒"
                    :totalSess?"总分工专属会话 · 消息只进总分工，不串普通聊天"
                    :ChatScope.projectDesc(x.optString("title")),11.5f,SUB,false));
                java.util.List<String> mnames=sessionMemberNames(x);
                if(!mnames.isEmpty()){
                    TextView mt=tv("👥 "+GroupMembers.barText(sessionDisplayTitle(x),mnames,
                        sessionMemberRoles(x),clean(x,"leader")),12,TEXT,false);
                    mt.setMaxLines(2);mt.setEllipsize(TextUtils.TruncateAt.END);
                    c.addView(mt);
                }
            }
            String upd=clean(x,"updated_at");
            String st=x.optString("discussion_status",""); if(st.isEmpty())st=x.optString("status","active");
            String stLabel="active".equals(st)?"进行中":"stopped".equals(st)?"已停止":"approved".equals(st)?"已批准":st;
            int localDecision=x.optInt("pending_decision");
            if("chat".equals(kind)&&reportSnapshotReady){
                // 会话卡待拍板与汇报页同一口径（只助理提交、测试项不计）。
                localDecision=0;
                for(JSONObject ri:reportSnapshot())
                    if(reportBossPendingOf(ri)&&ReportCenter.belongsToApprovalProject(
                            ri.optInt("session_id"),id,generalChatSessionId()))localDecision++;
            }
            c.addView(tv(("chat".equals(kind)?stLabel+" · 待回复 "+x.optInt("pending_reply")+" · 待拍板 "+localDecision+" · 未读 "+x.optInt("unread_count")+" · ":"")
                +x.optInt("item_count")+("chat".equals(kind)?" 条":" 个任务")
                +(upd.isEmpty()?"":" · "+upd),12,SUB,false));
            pressFx(c);
            final int fid=id;
            if(id>0&&!protectedSess)c.setOnLongClickListener(v->{confirmDeleteSession(kind,fid,x.optString("title"));return true;});
            final boolean fTotalSess=totalSess;
            c.setOnClickListener(v->{
                if("chat".equals(kind)){switchChatSession(fid,true);
                    showPage(!fTotalSess&&"discuss".equals(section)?"discuss":"chat");scrollChatBottom();}
                else{switchTaskSession(fid);showPage("tasks");}
            });
            sessionViews.put(key,c);sessionViewSigs.put(key,sig);
            desired.add(c);
        }
        if(ordered.isEmpty()){
            String key=kind+":empty";alive.add(key);
            String sig=dark+"|empty";
            View cached=sessionViews.get(key);
            if(cached==null||!sig.equals(sessionViewSigs.get(key))){
                cached=tv("chat".equals(kind)
                    ?"暂无聊天记录。第一个会话将是总聊天，点右上角新建项目单独聊。"
                    :"暂无记录，点右上角新建。",14,SUB,false);
                sessionViews.put(key,cached);sessionViewSigs.put(key,sig);
            }
            desired.add(cached);
        }
        // 清掉已不存在会话的缓存，避免无限增长
        java.util.Iterator<String> it=sessionViews.keySet().iterator();
        while(it.hasNext()){String k=it.next();
            if(k.startsWith(kind+":")&&!alive.contains(k)){it.remove();sessionViewSigs.remove(k);}}
        reconcileList(box,desired);
    }

    void confirmDeleteSession(String kind,int id,String title){
        if(id<=0){toast("总聊天不可删除");return;}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("删除会话？")
            .setMessage("删除「"+title+"」及其消息？删除后同步服务器，不可恢复。")
            .setPositiveButton("删除",(d,w)->deleteSession(kind,id))
            .setNegativeButton("取消",null).show();
    }
    void deleteSession(String kind,int id){
        JSONObject req=new JSONObject();try{req.put("id",id);req.put("session_id",id);}catch(Exception ignored){}
        Net.api(server(),token,"POST","session_delete",req,(d,e,ch)->{
            if(d!=null&&d.optBoolean("ok")){
                deletedSessionIds.add(id);
                JSONArray kept=new JSONArray();
                for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
                    if(x!=null&&x.optInt("id")==id&&sessionKindMatchesObj(kind,x))continue;kept.put(x);}
                sessions=kept;sessionViews.remove(kind+":"+id);sessionViewSigs.remove(kind+":"+id);
                forgetTotalDivisionSession(id);
                clearChatCacheForSession(id);
                prefs().edit().remove(ChatScope.draftKey(serverMode,id)).apply();
                if("chat".equals(kind)&&chatSessionId==id)switchChatSession(0,true);
                if("task".equals(kind)&&taskSessionId==id){taskSessionId=0;prefs().edit().putInt(serverKey("task_session_id"),0).apply();}
                sigChatScope="";renderChatScopeChips();renderSessions();toast("会话已删除");
                fetchSessions();
            }else{err(d,e,ch);toast("删除失败："+friendlyErr(d,e));}
        });
    }
    void showDiscuss(){showDiscuss("");}
    void showDiscuss(String prefill){
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);f.setPadding(dp(20),dp(8),dp(20),0);
        EditText topic=dlg(new EditText(this));topic.setHint("讨论话题，例如：这个方案怎么做最好");topic.setText(prefill);topic.setMinLines(3);
        f.addView(topic);
        f.addView(tv("当前模式：讨论模式",12.5f,SUB,false));
        new AlertDialog.Builder(this,dlgTheme()).setTitle("发起讨论").setView(f)
            .setPositiveButton("开始讨论",(d,w)->{String t=topic.getText().toString().trim();
                if(t.isEmpty()){toast("先写话题");return;}
                if(isTotalDivisionSession(chatSessionId))switchChatSession(0,true);
                chatMode=ChatMode.DISCUSS;discussionStarted=true;localDiscussionActive=true;
                saveChatMode();updateChatModeTitle();renderChatModes();updateDiscussChrome();
                if(!"discuss".equals(section))showPage("discuss");
                sendGroupChat(ChatMode.discussionMessage(t),chatSessionId,ChatMode.DISCUSS,
                    ()->{discussionStarted=false;localDiscussionActive=false;showDiscuss(t);});
                scrollChatBottom();})
            .setNegativeButton("取消",null).show();
    }
    void confirmApprove(){
        new AlertDialog.Builder(this,dlgTheme()).setTitle("批准通过？")
            .setMessage("批准通过？")
            .setPositiveButton("批准",(d,w)->{
                int sid=chatSessionId;
                sendGroupChat(ChatMode.approveMessage(),sid,ChatMode.DISCUSS,null);
                chatMode=isTotalDivisionSession(sid)?ChatMode.TOTAL_DIVISION:ChatMode.NORMAL;discussionStarted=false;localDiscussionActive=false;
                saveChatMode();updateChatModeTitle();renderChatModes();updateDiscussChrome();
                showPage("chat");toast("已批准通过，讨论结束，最终结果看汇报");})
            .setNegativeButton("取消",null).show();
    }
    void confirmStopAll(){
        new AlertDialog.Builder(this,dlgTheme()).setTitle("停止全部对话？")
            .setMessage("停止全部对话？")
            .setPositiveButton("停止全部",(d,w)->{addOpLog("已停止全部对话");
                int sid=chatSessionId;
                sendGroupChat(ChatMode.stopMessage(),sid,ChatMode.DISCUSS,null);
                chatMode=isTotalDivisionSession(sid)?ChatMode.TOTAL_DIVISION:ChatMode.NORMAL;discussionStarted=false;localDiscussionActive=false;
                saveChatMode();updateChatModeTitle();renderChatModes();updateDiscussChrome();
                showPage("chat");toast("已停止讨论");})
            .setNegativeButton("取消",null).show();
    }
    // ---------- 全员自由交流开关：服务器真实状态同步，失败明示不假显示 ----------
    void renderFreeChat(){
        if(freeChatBtn==null)return;
        String sig=freeChat.signature()+(token.isEmpty()?"|notoken":"");
        if(sig.equals(sigFreeChat))return; // 签名不变不重绘，轮询不闪不跳屏
        sigFreeChat=sig;
        freeChatBtn.setText(freeChat.label());
        freeChatBtn.setTextColor(UiTokens.ON_PRIMARY);
        freeChatBtn.setBackground(new RippleDrawable(ColorStateList.valueOf(UiTokens.OVERLAY_ON_DARK),
            bg(freeChat.bgColor(),999,0),bg(UiTokens.MASK,999,0)));
        freeChatBtn.setEnabled(!freeChat.busy);
        freeChatBtn.setAlpha(freeChat.busy?0.65f:1f);
        freeChatBtn.setContentDescription(freeChat.label()
            +(freeChat.known?"，点按"+(freeChat.enabled?"关闭":"开启"):"，点按读取服务器状态"));
    }
    Boolean freeChatEnabledOf(JSONObject d){
        if(d==null)return null;
        Boolean en=PresenceControl.boolField(d,"free_chat_enabled");
        if(en==null)en=PresenceControl.boolField(d,"enabled");
        return en;
    }
    void fetchFreeChat(boolean manual){
        if(token.isEmpty()){renderFreeChat();
            if(manual)toast("先填群主令牌，才能读取全员自由交流状态");return;}
        if(fetchingFreeChat||freeChat.busy)return;
        fetchingFreeChat=true;final int seq=++seqFreeChat;final String tok=token;
        Net.api(server(),tok,"GET",FreeChat.ACTION_STATUS,null,(d,e,ch)->{
            if(seq!=seqFreeChat||!tok.equals(token))return; // 旧回包不覆盖切换/新令牌状态
            fetchingFreeChat=false;
            boolean ok=d!=null&&d.optBoolean("ok");
            if(freeChat.applyServer(ok,freeChatEnabledOf(d),
                    clean(d,"updated_at"),clean(d,"updated_by"),System.currentTimeMillis())){
                renderFreeChat();return;
            }
            String msg=FreeChat.statusErrorMessage(d==null?0:d.optInt("_http_code"),
                clean(d,"error"),e,freeChat.known);
            freeChat.markStale(msg);renderFreeChat();
            long now=System.currentTimeMillis();
            if(manual||(("chat".equals(section)||"discuss".equals(section))
                    &&now-lastFreeChatErrToastAt>30000)){
                lastFreeChatErrToastAt=now;toast(msg);}
        });
    }
    void confirmFreeChatToggle(){
        if(token.isEmpty()){toast("先填群主令牌，才能切换全员自由交流");return;}
        if(freeChat.busy){toast("全员自由交流正在切换中，请稍等服务器返回");return;}
        if(!freeChat.known){
            toast("正在读取服务器全员自由交流状态，读到真实状态后再切换");
            fetchFreeChat(true);return;
        }
        final boolean target=!freeChat.enabled;
        new AlertDialog.Builder(this,dlgTheme())
            .setTitle(FreeChat.confirmTitle(target))
            .setMessage(FreeChat.confirmMessage(target,freeChat.detailLine()))
            .setPositiveButton(FreeChat.confirmPositive(target),(d,w)->doFreeChatToggle(target))
            .setNegativeButton("取消",null).show();
    }
    void doFreeChatToggle(boolean target){
        String block=freeChat.toggleBlockReason(target);
        if(!block.isEmpty()){toast(block);renderFreeChat();fetchFreeChat(false);return;}
        if(freeChat.beginToggle(target)==null)return;
        seqFreeChat++;fetchingFreeChat=false; // 作废在途状态读取，防旧回包覆盖切换结果
        final int seq=seqFreeChat;final String tok=token;
        final boolean wasEnabled=freeChat.enabled;
        renderFreeChat(); // 显示「切换中…」并禁用，不乐观假显示新状态
        JSONObject body=new JSONObject();
        try{body.put("enabled",target);}catch(Exception ignored){}
        Net.api(server(),tok,"POST",FreeChat.ACTION_TOGGLE,body,(d,e,ch)->{
            if(seq!=seqFreeChat||!tok.equals(token))return;
            boolean ok=d!=null&&d.optBoolean("ok");
            Boolean en=freeChatEnabledOf(d);
            if(ok&&en!=null&&freeChat.finishToggleSuccess(en,
                    clean(d,"updated_at"),clean(d,"updated_by"),System.currentTimeMillis())){
                renderFreeChat();
                toast(FreeChat.successToast(en.booleanValue(),target));
                return;
            }
            String msg=ok
                ?"切换结果未确认，已保持原状态（全员自由交流："+(wasEnabled?"开":"关")
                    +"）：服务器没返回 free_chat_enabled，正在重新同步真实状态"
                :FreeChat.errorMessage(d==null?0:d.optInt("_http_code"),
                    clean(d,"error"),e,wasEnabled);
            freeChat.finishToggleFailure(msg); // 回滚显示到切换前状态
            renderFreeChat();
            lastFreeChatErrToastAt=System.currentTimeMillis();
            toast(msg);
            fetchFreeChat(false); // 回包丢失时服务器可能已生效，立刻按真实状态再同步
        });
    }
    void refreshAll(){fetchSessions();fetchMembers();fetchMessages();fetchTasks();fetchMemory();fetchSplits();fetchReports(true);fetchFreeChat(false);if("rules".equals(section))fetchRules();if("chiefSplit".equals(section))fetchChiefSplits(false);if(SharedArea.SECTION.equals(section))fetchShared(false);}
    void setConnection(boolean ok,String msg){
        if(ok)lastSyncAt=System.currentTimeMillis();
        if(connectionStatus==null)return;
        long now=System.currentTimeMillis();
        // 同状态只每5秒刷同步时间文字，避免每路回调 setText 触发布局打断滑动
        if(!PerfLogic.connectionTextDue(now,lastConnTextAt,!connTextInit||ok!=lastConnOk))return;
        connTextInit=true;lastConnOk=ok;lastConnTextAt=now;
        String t=new java.text.SimpleDateFormat("HH:mm:ss",Locale.CHINA).format(new java.util.Date(lastSyncAt==0?now:lastSyncAt));
        String text=ok?("电脑服务器 · ✅ 已连接"+(Net.lastRoute.isEmpty()?"":" · "+Net.lastRoute)+" · 最近同步 "+t):("电脑服务器 · ⚠ "+msg);
        if(!text.equals(connectionStatus.getText().toString()))connectionStatus.setText(text);
        int color=ok?UiTokens.SUCCESS:UiTokens.DANGER;
        if(connectionStatus.getCurrentTextColor()!=color)connectionStatus.setTextColor(color);}
    String friendlyErr(JSONObject d,String e){
        int code=d==null?0:d.optInt("_http_code");
        String msg=d!=null?clean(d,"error"):"";
        if(code==501||msg.contains("501")||msg.contains("R2")||msg.contains("文件存储"))
            return "电脑服务器文件存储暂不可用；聊天/任务/规则正常";
        if(code==401||msg.contains("令牌"))return "令牌不对或已失效，请在「更多→群主令牌」重新填写";
        if(code==403)return "服务器拒绝了这个操作（权限不够），不是验证问题";
        if(code==429)return "请求太频繁被限流，稍等几秒自动恢复";
        if(code>=500)return serverName()+" 服务暂时异常（HTTP "+code+"），稍后自动重试";
        if(!msg.isEmpty())return msg;
        return e==null||e.isEmpty()?"连不上服务器，检查网络后重试":e;}
    void err(JSONObject d,String e,boolean ch){
        String msg=friendlyErr(d,e);
        setConnection(false,msg);
        long now=System.currentTimeMillis();
        if(now-lastErrToastAt>15000){lastErrToastAt=now;toast(msg);}}
    void fetchMembers(){if(token.isEmpty()||fetchingMembers)return;fetchingMembers=true;
        final int seq=++seqMembers;
        Net.api(server(),token,"GET","members",null,(d,e,ch)->{
        if(seq!=seqMembers)return;fetchingMembers=false;
        if(d!=null&&d.optBoolean("ok")){setConnection(true,"");JSONArray a=d.optJSONArray("members");if(a!=null){members=a;pruneHiddenMemberSelection();for(int i=0;i<a.length();i++){JSONObject mm=a.optJSONObject(i);if(mm!=null&&"admin".equals(mm.optString("role")))ownerName=clean(mm,"name");}}renderMembers();renderOverview();renderMemberAdmin();renderReports();refreshNavSel();updateBossStatus();updateBuilding();}
        else err(d,e,ch);
        if(presenceRefreshQueued){presenceRefreshQueued=false;handler.postDelayed(()->fetchMembers(),250);}
        });}
    /**
     * 消息增量同步（v2.9.13）：1 秒轮询 after_id 增量拉取；本批先按时间+ID 排序，
     * 按 ID 去重合并（含迟到/乱序消息不丢），合并出新快照后才一次性提交界面；
     * 失败/中间态保持上一份稳定快照，不闪、不丢、不重复、不跳序。
     */
    void fetchMessages(){if(token.isEmpty()||fetchingMessages)return;fetchingMessages=true;
        final int sess=chatSessionId;final int seq=++seqMessages;
        final String channel=desiredChannel();loadedChannel=channel;
        final String modeAtStart=serverMode;
        Net.api(server(),token,"GET","messages&lite=1&limit=120&after_id="+lastMsgId+"&session_id="+sess
            +"&channel="+channel,null,(d,e,ch)->{
        if(seq!=seqMessages||sess!=chatSessionId||!modeAtStart.equals(serverMode)
                ||!channel.equals(desiredChannel()))return;
        fetchingMessages=false;
        if(d!=null&&d.optBoolean("ok")){setConnection(true,"");
            JSONObject disc=d.optJSONObject("discussion");
            boolean discForThisSession=disc==null||disc.optInt("session_id")==0
                ||disc.optInt("session_id")==sess;
            chatDiscussionStatus=(discForThisSession&&disc!=null
                &&"active".equals(disc.optString("status")))?"active":"";
            if("active".equals(chatDiscussionStatus)){localDiscussionActive=true;discussionStarted=true;}
            renderChatStatus();
            JSONArray a=d.optJSONArray("messages");if(a==null)return;
            if(a.length()==0){firstMsgs=false;return;} // 空批次不扫全量快照，主线程零合并
            final boolean wasFirst=firstMsgs;
            final boolean wasNearBottom=chatNearBottom;
            // 本批过滤会话隔离后按时间+ID 排序，乱序到达不影响合并顺序
            java.util.List<JSONObject> incoming=new java.util.ArrayList<>();
            for(int i=0;i<a.length();i++){JSONObject m=a.optJSONObject(i);if(m==null)continue;
                boolean hasSess=m.has("session_id")&&!m.isNull("session_id");
                int msgSession=hasSess?m.optInt("session_id"):-1;
                // 缺 session_id 不默认当前项目会话，防别的会话消息串进来
                if(!ChatMode.messageBelongsToSession(hasSess,msgSession,sess))continue;
                if(m.optLong("id")<=0)continue;
                incoming.add(m);}
            incoming.sort((x,y)->MessageSync.compare(clean(x,"created_at"),x.optLong("id"),
                clean(y,"created_at"),y.optLong("id")));
            // 现有快照投影 + 分区判定（只对真正新增的消息推进讨论状态）
            java.util.Map<Long,JSONObject> byId=new java.util.LinkedHashMap<>();
            java.util.List<MessageSync.Ref> existingRefs=new java.util.ArrayList<>();
            for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);
                if(m==null||m.optLong("id")<=0)continue;
                byId.put(m.optLong("id"),m);
                existingRefs.add(new MessageSync.Ref(m.optLong("id"),clean(m,"created_at")));}
            java.util.List<MessageSync.Ref> incomingRefs=new java.util.ArrayList<>();
            java.util.Set<Long> updatedIds=new java.util.HashSet<>();
            boolean discussState=localDiscussionActive;
            for(JSONObject m:incoming){
                long id=m.optLong("id");
                incomingRefs.add(new MessageSync.Ref(id,clean(m,"created_at")));
                JSONObject old=byId.get(id);
                if(old==null){
                    String explicit=explicitPartitionOf(m);
                    String body=clean(m,"body");
                    String partition;
                    if(explicit!=null)partition=explicit;
                    else if("total_division".equals(channel))partition=ChatMode.PARTITION_TOTAL_DIVISION;
                    else if("discussion".equals(channel))partition=ChatMode.PARTITION_DISCUSSION;
                    else{
                        String sentPart=ownerName.equals(clean(m,"name"))
                            ?sentPartitionTake(sess,body):null;
                        // 讨论进行中增量消息归讨论，不再 classify(...,false) 串普通
                        partition=sentPart!=null?sentPart
                            :ChatMode.classifyPartition(body,null,discussState);
                    }
                    try{m.put("_partition",partition);}catch(Exception ignored){}
                    discussState=ChatMode.discussionActiveAfter(body,explicit,discussState);
                }else{
                    // 重复 id：正文/时间/文件被服务器校正时才算更新，保留原分区
                    String oldPart=old.optString("_partition","");
                    boolean changed=!clean(old,"body").equals(clean(m,"body"))
                        ||!clean(old,"created_at").equals(clean(m,"created_at"))
                        ||!String.valueOf(old.optJSONObject("file"))
                            .equals(String.valueOf(m.optJSONObject("file")));
                    if(changed){
                        try{m.put("_partition",oldPart);}catch(Exception ignored){}
                        updatedIds.add(id);
                    }
                }
            }
            MessageSync.MergeResult merged=MessageSync.merge(existingRefs,incomingRefs);
            java.util.Set<Long> addedIds=new java.util.HashSet<>(merged.addedIds);
            if(addedIds.isEmpty()&&updatedIds.isEmpty()){
                // 纯重复批次：快照不变，界面不刷新、不闪
                firstMsgs=false;
                lastMsgId=Math.max(lastMsgId,merged.maxId);
                return;
            }
            for(JSONObject m:incoming){
                long id=m.optLong("id");
                if(addedIds.contains(id)||updatedIds.contains(id))byId.put(id,m);
            }
            JSONArray next=new JSONArray();
            for(MessageSync.Ref r:merged.ordered){
                JSONObject m=byId.get(r.id);if(m!=null)next.put(m);}
            // 一次性提交新快照（中间态不改界面）
            messages=next;
            lastMsgId=Math.max(lastMsgId,merged.maxId);
            seenChatLastId=Math.max(seenChatLastId,lastMsgId);
            localDiscussionActive=discussState;
            if(localDiscussionActive)discussionStarted=true;
            firstMsgs=false;
            saveChatCache();
            animateMsgIds.clear();
            if(!wasFirst)animateMsgIds.addAll(addedIds);
            renderChatFull(wasNearBottom);
            animateMsgIds.clear();
            if(!wasFirst){
                for(JSONObject m:incoming){
                    if(!addedIds.contains(m.optLong("id")))continue;
                    if(ownerName.equals(m.optString("name")))continue;
                    if(!"chat".equals(section)&&!"discuss".equals(section)){
                        newChatSessionIds.add(chatSessionId);sigChatScope="";
                        unreadChat=newChatSessionIds.size();refreshNavSel();}
                    if(!prefs().getBoolean("center_mute",false))
                        notifyUser(memberDisplayName(m.optInt("member_id"),m.optString("name")),
                            m.optString("body"));
                }
            }
            updateBossStatus();
            renderFiles();renderReports();refreshNavSel();}
        else err(d,e,ch);});}
    void fetchTasks(){if(token.isEmpty()||fetchingTasks)return;fetchingTasks=true;final int sess=taskSessionId;
        final int seq=++seqTasks;
        Net.api(server(),token,"GET","tasks&session_id="+sess,null,(d,e,ch)->{
        if(seq!=seqTasks||sess!=taskSessionId)return;fetchingTasks=false;
        if(d!=null&&d.optBoolean("ok")){JSONArray a=d.optJSONArray("tasks");if(a!=null)tasks=a;renderTasks();renderOverview();renderReports();refreshNavSel();}});}
    void fetchMemory(){if(token.isEmpty())return;final int seq=++seqMemory;
        Net.api(server(),token,"GET","memory_list",null,(d,e,ch)->{
        if(seq!=seqMemory)return;
        if(d!=null&&d.optBoolean("ok")){JSONArray a=d.optJSONArray("memory");if(a!=null)memory=a;renderMemory();}});}

    void fetchSplits(){if(token.isEmpty()||fetchingSplits)return;fetchingSplits=true;
        final int seq=++seqSplits;
        Net.api(server(),token,"GET","split_status",null,(d,e,ch)->{
        if(seq!=seqSplits)return;fetchingSplits=false;
        if(d!=null&&d.optBoolean("ok")){JSONArray a=d.optJSONArray("split_requests");if(a==null)return;splits=a;
            for(int i=0;i<a.length();i++){JSONObject sp=a.optJSONObject(i);if(sp==null)continue;
                String st=sp.optString("display_status");String prev=splitStateSeen.put(sp.optInt("id"),st);
                if(!firstSplits&&prev!=null&&!prev.equals(st)&&!prefs().getBoolean("center_mute",false))
                    notifyUser("拆分进度 · "+sp.optString("status_label"),
                        sp.optJSONObject("last_event")==null?sp.optString("body"):sp.optJSONObject("last_event").optString("body"));}
            firstSplits=false;renderSplits();renderProjectTasks();renderReports();refreshNavSel();}});}
    String splitEvidence(JSONObject sp){
        StringBuilder sb=new StringBuilder();
        JSONArray ev=sp.optJSONArray("events");
        if(ev!=null)for(int i=0;i<ev.length();i++){JSONObject e=ev.optJSONObject(i);
            if(e!=null)sb.append(clean(e,"actor_name")).append("：").append(e.optString("body")).append("\n");}
        JSONArray as=sp.optJSONArray("assignments");
        if(as!=null)for(int i=0;i<as.length();i++){JSONObject t=as.optJSONObject(i);
            if(t!=null)sb.append(clean(t,"assignee_name")).append(" ").append(clean(t,"title"))
                .append(" ").append(clean(t,"detail")).append(" ").append(clean(t,"result")).append("\n");}
        return sb.toString();}
    int splitStage(JSONObject sp){
        JSONObject counts=sp.optJSONObject("progress_counts");
        return SplitFlow.stageIndex(sp.optString("display_status"),
            counts==null?0:counts.optInt("total"),counts==null?0:counts.optInt("done"),
            counts==null?0:counts.optInt("doing"),counts==null?0:counts.optInt("failed"),
            splitEvidence(sp));}
    String splitSteps(JSONObject sp){return SplitFlow.stageText(splitStage(sp));}
    String splitDeadline(JSONObject sp){
        java.util.List<String> ds=new java.util.ArrayList<>();
        String own=clean(sp,"deadline");if(!own.isEmpty())ds.add(own);
        JSONArray as=sp.optJSONArray("assignments");
        if(as!=null)for(int i=0;i<as.length();i++){JSONObject t=as.optJSONObject(i);
            if(t!=null&&!clean(t,"deadline").isEmpty())ds.add(clean(t,"deadline"));}
        return SplitFlow.deadlineText(ds.toArray(new String[0]));}
    String splitBlocker(JSONObject sp){
        JSONObject counts=sp.optJSONObject("progress_counts");
        return SplitFlow.blockerText(splitEvidence(sp),counts==null?0:counts.optInt("failed"));}
    String taskStatusLabel(String st){
        return "done".equals(st)||"completed".equals(st)?"✅ 已完成":"doing".equals(st)?"🟡 执行中":
            "failed".equals(st)?"❌ 失败":"⏳ 待接";}
    void renderSplits(){
        if(splitBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"split")){dirtySplits=true;return;}
        // 增量复用：waiting_seconds 每轮都变，不能进签名，否则整表每2秒重建跳屏；
        // 签名只用显示出来的等待文案（分钟级），卡片没变就不动，保滚动与焦点
        java.util.List<View> desired=new java.util.ArrayList<>();
        java.util.Set<String> alive=new java.util.HashSet<>();
        if(splits.length()==0){
            String key="empty";alive.add(key);String sig=dark+"|empty";
            View cached=splitViews.get(key);
            if(cached==null||!sig.equals(splitViewSigs.get(key))){
                cached=tv("暂无拆分记录。点「新建拆分」交给凤雏后，进度显示在这里。",13,SUB,false);
                splitViews.put(key,cached);splitViewSigs.put(key,sig);
            }
            desired.add(cached);
        }
        int show=Math.min(5,splits.length());
        for(int i=0;i<show;i++){JSONObject sp=splits.optJSONObject(i);if(sp==null)continue;
            boolean latest=i==0;
            long wait0=sp.optLong("waiting_seconds");
            String waitTxt0=wait0<60?wait0+"秒":wait0<3600?(wait0/60)+"分钟":(wait0/3600)+"小时"+((wait0%3600)/60)+"分";
            String key="split:"+sp.optInt("id");alive.add(key);
            String sig=dark+"|"+latest+"|"+waitTxt0+"|"+jsonHash(sp,"waiting_seconds");
            View cached=splitViews.get(key);
            if(cached!=null&&sig.equals(splitViewSigs.get(key))){
                final JSONObject fresh=sp;
                cached.setOnClickListener(v->showSplitDetail(fresh));
                desired.add(cached);continue;
            }
            LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
            c.setPadding(dp(10),dp(7),dp(10),dp(7));c.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);c.setLayoutParams(lp);
            String disp=sp.optString("display_status");
            int color="done".equals(disp)?UiTokens.SUCCESS:"assigned".equals(disp)?UiTokens.TEAL:
                "processing".equals(disp)?UiTokens.WARNING:SUB;
            LinearLayout hr=hbox();
            hr.addView(tv("🧩 项目拆分 #"+sp.optInt("id"),15,TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
            hr.addView(tv(sp.optString("status_label"),14,color,true));
            c.addView(hr);
            c.addView(tv("当前阶段："+SplitFlow.stageLabel(splitStage(sp)),13,color,true));
            c.addView(tv(splitSteps(sp),12,color,false));
            String body=clean(sp,"body");
            c.addView(tv("需求："+(body.length()>90?body.substring(0,90)+"…":body),13.5f,TEXT,false));
            String target=SplitFlow.ownerLabel(clean(sp,"target_name"));
            boolean hasTarget=!sp.isNull("target_id");
            String online=!hasTarget?"未接入":sp.optBoolean("target_online")?"在线":"离线 ⚠";
            String waitTxt=waitTxt0;
            c.addView(tv("负责人："+target+" · "+online+" · 已等 "+waitTxt+" · "+sp.optString("created_at"),12.5f,
                hasTarget&&!sp.optBoolean("target_online")&&!"done".equals(disp)?UiTokens.DANGER:SUB,false));
            JSONObject counts=sp.optJSONObject("progress_counts");
            if(counts!=null&&counts.optInt("total")>0)
                c.addView(tv("子任务：共 "+counts.optInt("total")+" · 完成 "+counts.optInt("done")+
                    " · 执行中 "+counts.optInt("doing")+" · 待接 "+counts.optInt("pending")+
                    (counts.optInt("failed")>0?" · 失败 "+counts.optInt("failed"):""),13,VIOLET,true));
            c.addView(tv(splitDeadline(sp)+" · "+splitBlocker(sp),12.5f,SUB,false));
            if(latest){
                JSONArray ev=sp.optJSONArray("events");
                if(ev!=null&&ev.length()>0){
                    c.addView(tv("项目进展",13,TEXT,true));
                    int from=Math.max(0,ev.length()-4);
                    for(int j=from;j<ev.length();j++){JSONObject e=ev.optJSONObject(j);if(e==null)continue;
                        String who=clean(e,"actor_name");
                        String eb=e.optString("body");if(eb.length()>110)eb=eb.substring(0,110)+"…（点卡片看全文）";
                        c.addView(tv("· "+(who.isEmpty()?"":who+"：")+eb+"  "+e.optString("created_at"),13,SUB,false));}
                }
                JSONArray as=sp.optJSONArray("assignments");
                if(as!=null&&as.length()>0){
                    c.addView(tv("指派结果",13,TEXT,true));
                    for(int j=0;j<as.length();j++){JSONObject t=as.optJSONObject(j);if(t==null)continue;
                        c.addView(tv(taskStatusLabel(t.optString("status"))+" "+clean(t,"assignee_name")+"「"+t.optString("title")+"」",13.5f,TEXT,false));
                        String detail=clean(t,"detail");if(detail.length()>80)detail=detail.substring(0,80)+"…";if(!detail.isEmpty())c.addView(tv("    "+detail,12.5f,SUB,false));
                        String res=clean(t,"result");if(res.length()>80)res=res.substring(0,80)+"…";if(!res.isEmpty())c.addView(tv("    结果："+res,12.5f,SUB,false));}
                }
            }else{
                JSONObject le=sp.optJSONObject("last_event");
                if(le!=null)c.addView(tv("· "+le.optString("body"),13,SUB,false));
            }
            final JSONObject fsp=sp;
            c.setOnClickListener(v->showSplitDetail(fsp));
            pressFx(c);
            splitViews.put(key,c);splitViewSigs.put(key,sig);
            desired.add(c);
        }
        if(splits.length()>show){
            String key="footer";alive.add(key);
            String sig=dark+"|"+(splits.length()-show);
            View cached=splitViews.get(key);
            if(cached==null||!sig.equals(splitViewSigs.get(key))){
                cached=tv("更早的 "+(splits.length()-show)+" 条拆分记录，点任意卡片看详情",12.5f,SUB,false);
                splitViews.put(key,cached);splitViewSigs.put(key,sig);
            }
            desired.add(cached);
        }
        java.util.Iterator<String> it=splitViews.keySet().iterator();
        while(it.hasNext()){String k=it.next();
            if(!alive.contains(k)){it.remove();splitViewSigs.remove(k);}}
        reconcileList(splitBox,desired);
    }
    // ---------- 总分工模式：助理拆分 · 全员并行 · 助理汇总 ----------
    void buildChiefSplitPage(LinearLayout body){
        // 说明卡：讲清与日常凤雏拆分的区别，详情不堆长页
        LinearLayout intro=card();
        intro.addView(tv(ChiefSplitFlow.INTRO,13,TEXT,false));
        body.addView(intro);
        // 需求卡：输入框干净（无提示杂物），提交按钮与刷新等高
        LinearLayout demand=card();
        demand.addView(ct("需求"));
        chiefSplitInput=new EditText(this);
        chiefSplitInput.setHint("");
        chiefSplitInput.setText(chiefSplitDraft);
        chiefSplitInput.setTextColor(TEXT);chiefSplitInput.setHintTextColor(SUB);
        chiefSplitInput.setTextSize(UiTokens.textSize(14f));
        chiefSplitInput.setMinLines(4);chiefSplitInput.setMaxLines(8);
        chiefSplitInput.setGravity(Gravity.TOP);
        chiefSplitInput.setPadding(dp(14),dp(10),dp(14),dp(10));
        chiefSplitInput.setBackground(bg(INPUT,16,LINE));
        chiefSplitInput.setContentDescription("总分工需求输入框");
        chiefSplitInput.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence a,int b,int c,int d){}
            public void onTextChanged(CharSequence a,int b,int c,int d){
                chiefSplitDraft=a.toString();}
            public void afterTextChanged(Editable a){}});
        demand.addView(chiefSplitInput,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout btnRow=hbox();
        LinearLayout.LayoutParams btnRowLp=new LinearLayout.LayoutParams(-1,-2);
        btnRowLp.topMargin=dp(8);
        chiefSplitSubmitBtn=pill(ChiefSplitFlow.SUBMIT_BUTTON,VIOLET,UiTokens.ON_PRIMARY);
        chiefSplitSubmitBtn.setOnClickListener(v->submitChiefSplit());
        btnRow.addView(chiefSplitSubmitBtn,new LinearLayout.LayoutParams(0,dp(54),1.4f));
        Button clearBtn=pill("清空",INPUT,TEXT);
        clearBtn.setOnClickListener(v->{
            if(chiefSplitBusy)return;
            chiefSplitDraft="";chiefSplitInput.setText("");chiefSplitInput.requestFocus();});
        LinearLayout.LayoutParams clearLp=new LinearLayout.LayoutParams(0,dp(54),1);
        clearLp.leftMargin=dp(8);btnRow.addView(clearBtn,clearLp);
        demand.addView(btnRow,btnRowLp);
        body.addView(demand);
        // 状态行固定最小高度：加载/失败只改文字，不跳屏、不假成功
        chiefSplitStatusView=tv("",12.5f,SUB,true);
        chiefSplitStatusView.setMinHeight(dp(36));
        chiefSplitStatusView.setGravity(Gravity.CENTER_VERTICAL);
        body.addView(chiefSplitStatusView);
        TextView boardTitle=tv("进度看板",16,TEXT,true);
        boardTitle.setPadding(0,dp(2),0,dp(8));body.addView(boardTitle);
        chiefSplitBox=new LinearLayout(this);
        chiefSplitBox.setOrientation(LinearLayout.VERTICAL);
        chiefSplitBox.setLayoutParams(new LinearLayout.LayoutParams(-1,-2));
        body.addView(chiefSplitBox);
        updateChiefSplitSubmitUi();renderChiefSplitStatus();
    }
    void updateChiefSplitSubmitUi(){
        if(chiefSplitSubmitBtn==null)return;
        chiefSplitSubmitBtn.setEnabled(!chiefSplitBusy);
        chiefSplitSubmitBtn.setAlpha(chiefSplitBusy?0.55f:1f);
        String label=chiefSplitBusy?ChiefSplitFlow.SUBMITTING_BUTTON:ChiefSplitFlow.SUBMIT_BUTTON;
        if(!label.equals(chiefSplitSubmitBtn.getText().toString()))
            chiefSplitSubmitBtn.setText(label);
    }
    void renderChiefSplitStatus(){
        if(chiefSplitStatusView==null)return;
        String text;
        int color;
        if(!chiefSplitError.isEmpty()){text=chiefSplitError;color=UiTokens.DANGER;}
        else if(token.isEmpty()){text="先填群主令牌，再提交总分工需求";color=SUB;}
        else if(!chiefSplitLoaded){text="正在加载总分工进度…";color=SUB;}
        else{text="看板每 2 秒自动刷新，点卡片看全文";color=SUB;}
        if(!text.equals(chiefSplitStatusView.getText().toString()))
            chiefSplitStatusView.setText(text);
        if(chiefSplitStatusView.getCurrentTextColor()!=color)
            chiefSplitStatusView.setTextColor(color);
    }
    void submitChiefSplit(){
        if(chiefSplitBusy)return;
        if(token.isEmpty()){toast("先填群主令牌");return;}
        String demand=ChiefSplitFlow.normalizeBody(
            chiefSplitInput==null?"":chiefSplitInput.getText().toString());
        String invalid=ChiefSplitFlow.validate(demand);
        if(!invalid.isEmpty()){toast(invalid);
            if(chiefSplitInput!=null)chiefSplitInput.requestFocus();return;}
        chiefSplitBusy=true;updateChiefSplitSubmitUi();
        JSONObject body=new JSONObject();
        try{body.put("body",demand);
            // 只在当前是总分工会话时传 session_id；普通会话不传，服务器新建总分工专属会话
            int chiefSid=ChatMode.chiefSplitSessionId(chatSessionId,
                isTotalDivisionSession(chatSessionId));
            if(chiefSid>0)body.put("session_id",chiefSid);
        }catch(Exception ignored){}
        Net.api(server(),token,"POST","chief_split_request",body,(d,e,ch)->{
            chiefSplitBusy=false;updateChiefSplitSubmitUi();
            if(d!=null&&d.optBoolean("ok")){
                // 只清掉已提交的这段；提交期间新写的草稿不能被误清
                if(chiefSplitInput!=null
                        &&demand.equals(ChiefSplitFlow.normalizeBody(
                            chiefSplitInput.getText().toString()))){
                    chiefSplitDraft="";chiefSplitInput.setText("");}
                JSONObject sp=chiefSplitObjectOf(d);
                if(sp!=null&&ChiefSplitFlow.isChiefMode(clean(sp,"mode"))){
                    JSONArray next=new JSONArray();next.put(sp);
                    for(int i=0;i<chiefSplits.length();i++){
                        JSONObject old=chiefSplits.optJSONObject(i);
                        if(old!=null&&old.optInt("id")!=sp.optInt("id"))next.put(old);}
                    chiefSplits=next;chiefSplitLoaded=true;chiefSplitError="";
                    renderChiefSplits();renderChiefSplitStatus();}
                toast(ChiefSplitFlow.SUCCESS_TOAST);
                fetchChiefSplits(false);
                fetchSessions(); // 服务器新建的总分工会话进聊天列表/分类条
            }else{
                String reason="提交失败，未交助理："+friendlyErr(d,e)+"。需求已保留，可改好后重试。";
                chiefSplitError=reason;renderChiefSplitStatus();toast(reason);
            }});
    }
    JSONObject chiefSplitObjectOf(JSONObject d){
        if(d==null)return null;
        JSONObject sp=d.optJSONObject("split");
        if(sp==null)sp=d.optJSONObject("split_request");
        if(sp==null)sp=d.optJSONObject("chief_split");
        if(sp==null)sp=d.optJSONObject("request");
        return sp;
    }
    void fetchChiefSplits(boolean manual){
        if(token.isEmpty()){renderChiefSplitStatus();return;}
        if(fetchingChiefSplits)return;
        fetchingChiefSplits=true;
        final int seq=++seqChiefSplits;
        Net.api(server(),token,"GET","chief_split_status",null,(d,e,ch)->{
            if(seq!=seqChiefSplits)return;
            fetchingChiefSplits=false;
            if(d!=null&&d.optBoolean("ok")){
                JSONArray a=d.optJSONArray("split_requests");
                if(a==null)a=d.optJSONArray("chief_split_requests");
                if(a==null)a=d.optJSONArray("requests");
                if(a==null){
                    chiefSplitError="刷新失败：服务器返回缺少 split_requests，看板保持上次内容，未假装刷新成功。";
                    renderChiefSplitStatus();
                    if(manual)toast(chiefSplitError);
                    return;}
                JSONArray filtered=new JSONArray();
                for(int i=0;i<a.length();i++){
                    JSONObject sp=a.optJSONObject(i);
                    if(sp!=null&&ChiefSplitFlow.isChiefMode(clean(sp,"mode")))
                        filtered.put(sp);}
                chiefSplits=filtered;chiefSplitLoaded=true;chiefSplitError="";
                setConnection(true,"");
                renderChiefSplits();renderChiefSplitStatus();
                if(manual)toast("总分工看板已刷新");
            }else{
                chiefSplitError="刷新失败："+friendlyErr(d,e)+"。看板保持上次内容，未假装刷新成功。";
                renderChiefSplitStatus();
                if(manual)toast(chiefSplitError);
            }});
    }
    JSONArray chiefTasksOf(JSONObject sp){
        JSONArray tasks=sp==null?null:sp.optJSONArray("tasks");
        if(tasks==null&&sp!=null)tasks=sp.optJSONArray("assignments");
        return tasks==null?new JSONArray():tasks;
    }
    String chiefSummaryOf(JSONObject sp){
        String summary=clean(sp,"summary");
        if(summary.isEmpty())summary=clean(sp,"summary_text");
        if(summary.isEmpty())summary=clean(sp,"chief_summary");
        return summary;
    }
    String chiefStatusOf(JSONObject sp){
        String status=clean(sp,"status");
        if(status.isEmpty())status=clean(sp,"display_status");
        return status;
    }
    int[] chiefCountsOf(JSONObject sp){
        JSONArray tasks=chiefTasksOf(sp);
        String[] statuses=new String[tasks.length()];
        for(int i=0;i<tasks.length();i++){
            JSONObject t=tasks.optJSONObject(i);
            statuses[i]=t==null?"":clean(t,"status");}
        JSONObject counts=sp==null?null:sp.optJSONObject("counts");
        if(counts==null&&sp!=null)counts=sp.optJSONObject("progress_counts");
        int countsTotal=0,countsDone=0,countsDoing=0,countsFailed=0;
        if(counts!=null){
            countsTotal=counts.optInt("total",0);
            if(countsTotal<=0)countsTotal=counts.optInt("tasks_total",0);
            if(countsTotal<=0&&counts.opt("tasks") instanceof Number)
                countsTotal=counts.optInt("tasks",0);
            countsDone=counts.optInt("done",0);
            if(countsDone<=0)countsDone=counts.optInt("completed",0);
            if(countsDone<=0)countsDone=counts.optInt("tasks_done",0);
            countsDoing=counts.optInt("doing",0);
            if(countsDoing<=0)countsDoing=counts.optInt("running",0);
            countsFailed=counts.optInt("failed",0);}
        return ChiefSplitFlow.resolveCounts(statuses,
            countsTotal,countsDone,countsDoing,countsFailed);
    }
    int chiefStageColor(int stage,boolean failed){
        if(failed)return UiTokens.DANGER;
        if(stage==ChiefSplitFlow.STAGE_SUMMARIZED)return UiTokens.SUCCESS;
        if(stage==ChiefSplitFlow.STAGE_WAIT_SUMMARY)return VIOLET;
        if(stage==ChiefSplitFlow.STAGE_PARALLEL)return UiTokens.tealText(dark);
        return UiTokens.warningText(dark);
    }
    void renderChiefSplits(){
        if(chiefSplitBox==null)return;
        renderChiefSplitStatus();
        if(!PerfLogic.shouldRenderNow(section,"chiefSplit")){dirtyChief=true;return;}
        // 增量复用：按 id 缓存卡片与签名，签名不变不重建，保滚动与输入焦点
        java.util.List<View> desired=new java.util.ArrayList<>();
        java.util.Set<String> alive=new java.util.HashSet<>();
        if(chiefSplits.length()==0){
            String key="empty";alive.add(key);
            String sig=dark+"|empty|"+chiefSplitLoaded;
            View cached=chiefSplitViews.get(key);
            if(cached==null||!sig.equals(chiefSplitViewSigs.get(key))){
                cached=tv(chiefSplitLoaded
                    ?"暂无总分工记录。写好需求点「交给助理拆分」后，进度显示在这里。"
                    :"正在加载总分工进度…",13,SUB,false);
                chiefSplitViews.put(key,cached);chiefSplitViewSigs.put(key,sig);}
            desired.add(cached);
        }
        for(int i=0;i<chiefSplits.length();i++){
            JSONObject sp=chiefSplits.optJSONObject(i);if(sp==null)continue;
            String key=sp.optInt("id")>0?"chief:"+sp.optInt("id"):"chief:idx"+i;alive.add(key);
            String sig=dark+"|"+jsonHash(sp,"waiting_seconds");
            View cached=chiefSplitViews.get(key);
            if(cached!=null&&sig.equals(chiefSplitViewSigs.get(key))){
                final JSONObject fresh=sp;
                cached.setOnClickListener(v->showChiefSplitDetail(fresh));
                desired.add(cached);continue;}
            View cardView=chiefSplitCard(sp);
            chiefSplitViews.put(key,cardView);chiefSplitViewSigs.put(key,sig);
            desired.add(cardView);
        }
        java.util.Iterator<String> it=chiefSplitViews.keySet().iterator();
        while(it.hasNext()){String k=it.next();
            if(!alive.contains(k)){it.remove();chiefSplitViewSigs.remove(k);}}
        reconcileList(chiefSplitBox,desired);
    }
    View chiefSplitCard(JSONObject sp){
        int[] counts=chiefCountsOf(sp);
        int done=counts[0],total=counts[1],doing=counts[2],failed=counts[3];
        String summary=chiefSummaryOf(sp);
        String status=chiefStatusOf(sp);
        int stage=ChiefSplitFlow.stageIndex(status,total,done,!summary.isEmpty());
        boolean failedState=ChiefSplitFlow.isFailedStatus(status)
            ||ChiefSplitFlow.isCancelledStatus(status);
        int color=chiefStageColor(stage,failedState);
        LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(10),dp(7),dp(10),dp(7));c.setBackground(bg(CARD,18,LINE));
        c.setElevation(dp(2));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.bottomMargin=dp(8);c.setLayoutParams(lp);
        LinearLayout hr=hbox();
        hr.addView(tv("⚑ 总分工 #"+sp.optInt("id"),15,TEXT,true),
            new LinearLayout.LayoutParams(0,-2,1));
        hr.addView(tv(ChiefSplitFlow.statusLabel(status,total,done,!summary.isEmpty()),
            14,color,true));
        c.addView(hr);
        if(!failedState)c.addView(tv(ChiefSplitFlow.stageText(stage),12,color,false));
        String body=clean(sp,"body");
        TextView demandView=tv("需求："+ChiefSplitFlow.shorten(body,160),13.5f,TEXT,false);
        demandView.setPadding(0,dp(4),0,0);c.addView(demandView);
        TextView progress=tv(ChiefSplitFlow.progressText(done,total,doing,failed),
            13,VIOLET,true);
        progress.setPadding(0,dp(4),0,0);c.addView(progress);
        JSONArray tasks=chiefTasksOf(sp);
        if(tasks.length()==0){
            c.addView(tv("子任务：待助理拆分，尚未分派",12.5f,SUB,false));
        }else{
            for(int j=0;j<tasks.length();j++){
                JSONObject t=tasks.optJSONObject(j);if(t==null)continue;
                String title=clean(t,"title");
                TextView line=tv(ChiefSplitFlow.taskStatusLabel(clean(t,"status"))
                    +" "+ChiefSplitFlow.assigneeText(clean(t,"assignee_name"))
                    +(title.isEmpty()?"":"「"+title+"」"),13.5f,TEXT,false);
                line.setPadding(0,dp(5),0,0);c.addView(line);
                String detail=clean(t,"detail");
                if(!detail.isEmpty())
                    c.addView(tv("    "+ChiefSplitFlow.shorten(detail,120),12.5f,SUB,false));
                c.addView(tv("    "+ChiefSplitFlow.deadlineText(clean(t,"deadline")),
                    12.5f,SUB,false));
                String result=clean(t,"result");
                if(!result.isEmpty())
                    c.addView(tv("    结果："+ChiefSplitFlow.shorten(result,160),
                        12.5f,SUB,false));
            }
        }
        TextView summaryView=tv(ChiefSplitFlow.shorten(
            ChiefSplitFlow.summaryText(summary,stage),360),
            13,summary.isEmpty()?SUB:TEXT,!summary.isEmpty());
        summaryView.setPadding(0,dp(6),0,0);c.addView(summaryView);
        JSONArray events=sp.optJSONArray("events");
        if(events!=null&&events.length()>0){
            JSONObject last=events.optJSONObject(events.length()-1);
            if(last!=null){
                String who=clean(last,"actor_name");
                if(who.isEmpty())who=clean(last,"name");
                String eb=clean(last,"body");
                if(eb.isEmpty())eb=clean(last,"text");
                if(!eb.isEmpty())
                    c.addView(tv("· "+(who.isEmpty()?"":who+"：")
                        +ChiefSplitFlow.shorten(eb,110),12.5f,SUB,false));}
        }
        final JSONObject fsp=sp;
        c.setOnClickListener(v->showChiefSplitDetail(fsp));
        pressFx(c);
        return c;
    }
    String chiefSplitDetailText(JSONObject sp){
        int[] counts=chiefCountsOf(sp);
        int done=counts[0],total=counts[1],doing=counts[2],failed=counts[3];
        String summary=chiefSummaryOf(sp);
        String status=chiefStatusOf(sp);
        int stage=ChiefSplitFlow.stageIndex(status,total,done,!summary.isEmpty());
        StringBuilder sb=new StringBuilder();
        sb.append("状态：").append(ChiefSplitFlow.statusLabel(status,total,done,!summary.isEmpty()));
        if(!ChiefSplitFlow.isFailedStatus(status)
                &&!ChiefSplitFlow.isCancelledStatus(status))
            sb.append("\n").append(ChiefSplitFlow.stageText(stage));
        sb.append("\n\n需求：\n").append(clean(sp,"body"));
        sb.append("\n\n").append(ChiefSplitFlow.progressText(done,total,doing,failed));
        JSONArray tasks=chiefTasksOf(sp);
        if(tasks.length()==0){
            sb.append("\n子任务：待助理拆分，尚未分派");
        }else{
            for(int j=0;j<tasks.length();j++){
                JSONObject t=tasks.optJSONObject(j);if(t==null)continue;
                sb.append("\n\n").append(ChiefSplitFlow.taskStatusLabel(clean(t,"status")))
                  .append(" ").append(ChiefSplitFlow.assigneeText(clean(t,"assignee_name")));
                String title=clean(t,"title");
                if(!title.isEmpty())sb.append("「").append(title).append("」");
                String detail=clean(t,"detail");
                if(!detail.isEmpty())sb.append("\n").append(detail);
                sb.append("\n").append(ChiefSplitFlow.deadlineText(clean(t,"deadline")));
                String result=clean(t,"result");
                if(!result.isEmpty())sb.append("\n结果：").append(result);
            }
        }
        sb.append("\n\n").append(ChiefSplitFlow.summaryText(summary,stage));
        JSONArray events=sp.optJSONArray("events");
        if(events!=null&&events.length()>0){
            sb.append("\n\n进展：");
            for(int j=0;j<events.length();j++){
                JSONObject e=events.optJSONObject(j);if(e==null)continue;
                String who=clean(e,"actor_name");
                if(who.isEmpty())who=clean(e,"name");
                String eb=clean(e,"body");
                if(eb.isEmpty())eb=clean(e,"text");
                if(eb.isEmpty())continue;
                sb.append("\n· ").append(who.isEmpty()?"":who+"：").append(eb);
                String at=clean(e,"created_at");
                if(!at.isEmpty())sb.append("  ").append(at);
            }
        }
        return sb.toString();
    }
    void showChiefSplitDetail(JSONObject sp){
        String summary=chiefSummaryOf(sp);
        TextView text=tv(chiefSplitDetailText(sp),13.5f,TEXT,false);
        text.setPadding(dp(20),dp(10),dp(20),dp(6));
        text.setTextIsSelectable(true);
        ScrollView sv=new ScrollView(this);sv.addView(text);
        new AlertDialog.Builder(this,dlgTheme())
            .setTitle("总分工 #"+sp.optInt("id"))
            .setView(sv)
            .setNeutralButton(summary.isEmpty()?"复制需求":"复制汇总",(d,w)->{
                copyText(summary.isEmpty()?clean(sp,"body"):summary);
                toast(summary.isEmpty()?"需求已复制":"助理汇总已复制");})
            .setPositiveButton("关闭",null).show();
    }

    // ---------- 绩效制（v2.9.1）：评分链 + 五维度 + 懈怠整改，记录存本机 ----------
    JSONArray performanceRecords(){
        try{return new JSONArray(prefs().getString(serverKey("performance_records_v1"),"[]"));}
        catch(Exception e){return new JSONArray();}}
    void savePerformanceRecords(JSONArray a){
        prefs().edit().putString(serverKey("performance_records_v1"),a.toString()).apply();}
    int[] performanceScoresOf(JSONObject r){
        int[] s=new int[Performance.DIMENSIONS.length];
        JSONArray a=r==null?null:r.optJSONArray("scores");
        for(int i=0;i<s.length;i++)s[i]=a==null?-1:a.optInt(i,-1);
        return s;}
    void renderPerformance(){
        if(performanceBody==null)return;
        int scrollY=0;ViewParent parent=performanceBody.getParent();
        if(parent instanceof ScrollView)scrollY=((ScrollView)parent).getScrollY();
        performanceBody.removeAllViews();
        JSONArray records=performanceRecords();
        LinearLayout head=card();head.addView(ct("绩效制"));
        head.addView(tv(Performance.RULE,12.5f,TEXT,true));
        TextView chain=tv(Performance.CHAIN,12.5f,UiTokens.WARNING_DARK,true);
        chain.setPadding(0,dp(5),0,0);head.addView(chain);
        for(String[] p:Performance.PAIRS){
            TextView line=tv("★ "+p[0]+" 评 "+p[1]+"（上级评下级）",13,TEXT,false);
            line.setPadding(0,dp(3),0,0);head.addView(line);}
        TextView dimTitle=tv("评分维度（每项 0–100 分）",13.5f,TEXT,true);
        dimTitle.setPadding(0,dp(8),0,0);head.addView(dimTitle);
        for(String d:Performance.DIMENSION_DESC)head.addView(tv("· "+d,12.5f,SUB,false));
        TextView flow=tv(Performance.SLACK_FLOW,12.5f,UiTokens.WARNING_DARK,true);
        flow.setPadding(0,dp(8),0,0);head.addView(flow);
        for(String[] p:Performance.PAIRS)
            head.addView(tv("· "+Performance.escalatePath(p[1]),12,SUB,false));
        TextView recRule=tv(Performance.RECORD_RULE+"当前线路："+serverName()
            +"，共 "+records.length()+" 条记录。",12,SUB,false);
        recRule.setPadding(0,dp(6),0,0);head.addView(recRule);
        LinearLayout hr=hbox();LinearLayout.LayoutParams hrLp=new LinearLayout.LayoutParams(-1,-2);
        hrLp.topMargin=dp(8);
        Button add=pill("＋ 录入评分",VIOLET,UiTokens.ON_PRIMARY);
        add.setOnClickListener(v->showPerformanceForm(-1));
        Button clear=pill("清空记录",INPUT,UiTokens.DANGER);
        clear.setOnClickListener(v->confirmClearPerformance());
        hr.addView(add,new LinearLayout.LayoutParams(0,dp(50),1.4f));
        LinearLayout.LayoutParams cl=new LinearLayout.LayoutParams(0,dp(50),1);cl.leftMargin=dp(8);
        hr.addView(clear,cl);head.addView(hr,hrLp);
        performanceBody.addView(head);
        // 汇总：每位被评人记录数、最近平均分、全部平均分、最近状态
        LinearLayout sum=card();sum.addView(ct("评分汇总"));
        for(String[] p:Performance.PAIRS){
            int count=0;double total=0,latest=-1;String latestStatus="",latestTime="";
            for(int i=records.length()-1;i>=0;i--){JSONObject r=records.optJSONObject(i);
                if(r==null||!p[1].equals(r.optString("ratee")))continue;
                double avg=Performance.average(performanceScoresOf(r));
                if(avg<0)continue;
                count++;total+=avg;
                if(latest<0){latest=avg;latestStatus=r.optString("status");latestTime=r.optString("time");}}
            String text=p[1]+"（"+p[0]+"评）："+(count==0?"暂无评分记录"
                :count+" 条 · 最近 "+Performance.avgText(latest)+" 分（"+Performance.grade(latest)
                +"）· 平均 "+Performance.avgText(total/count)+" 分"
                +(latestStatus.isEmpty()?"":" · 状态："+latestStatus)
                +(latestTime.isEmpty()?"":" · "+latestTime));
            TextView line=tv(text,13,count==0?SUB:TEXT,count>0);
            line.setPadding(0,dp(3),0,0);sum.addView(line);}
        performanceBody.addView(sum);
        TextView listTitle=tv("评分记录（最新在前）",16,TEXT,true);
        listTitle.setPadding(0,dp(4),0,dp(8));performanceBody.addView(listTitle);
        if(records.length()==0){
            LinearLayout empty=card();
            empty.addView(tv("暂无评分记录。点「＋ 录入评分」按评分链录入：卧龙评颜良文丑、凤雏评卧龙和潘凤、助理评凤雏、老板评助理；五维度打分，低分必须定整改措施与期限。",13.5f,SUB,false));
            performanceBody.addView(empty);}
        for(int i=records.length()-1;i>=0;i--){
            JSONObject r=records.optJSONObject(i);if(r==null)continue;
            performanceBody.addView(performanceRecordCard(r,i));}
        if(parent instanceof ScrollView&&scrollY>0){
            final int y=scrollY;((ScrollView)parent).post(()->((ScrollView)parent).scrollTo(0,y));}
    }
    LinearLayout performanceRecordCard(JSONObject r,int index){
        LinearLayout c=card();
        int[] scores=performanceScoresOf(r);
        double avg=Performance.average(scores);
        int gradeColor=avg>=80?UiTokens.SUCCESS:avg>=Performance.RECTIFY_AVG?UiTokens.TEAL:UiTokens.DANGER;
        LinearLayout hr=hbox();
        hr.addView(tv(r.optString("ratee")+" ← "+r.optString("rater")+" 评",15.5f,TEXT,true),
            new LinearLayout.LayoutParams(0,-2,1));
        hr.addView(tv(Performance.avgText(avg)+" 分 · "+Performance.grade(avg),14,gradeColor,true));
        c.addView(hr);
        c.addView(tv("时间："+r.optString("time")+" · 状态："+r.optString("status"),12.5f,SUB,false));
        TextView dims=tv(Performance.scoresLine(scores),13,TEXT,true);
        dims.setPadding(0,dp(4),0,0);c.addView(dims);
        String comment=r.optString("comment").trim();
        if(!comment.isEmpty())c.addView(tv("评语："+comment,13,SUB,false));
        String measure=r.optString("measure").trim(),deadline=r.optString("deadline").trim();
        if(!measure.isEmpty()||!deadline.isEmpty()){
            boolean overdue=Performance.rectifyOverdue(deadline,
                r.optString("status"),System.currentTimeMillis());
            c.addView(tv("整改措施："+(measure.isEmpty()?"（未填）":measure)
                +" · "+Performance.rectifyDeadlineText(deadline,
                    r.optString("status"),System.currentTimeMillis())
                +"（到期由"+r.optString("rater")+"复评）",
                13,overdue?UiTokens.DANGER:UiTokens.WARNING_DARK,true));
        }
        String path=Performance.escalatePath(r.optString("ratee"));
        if(!path.isEmpty())c.addView(tv(path,12,SUB,false));
        LinearLayout br=hbox();LinearLayout.LayoutParams brLp=new LinearLayout.LayoutParams(-1,-2);
        brLp.topMargin=dp(8);
        int pairIndex=-1;
        for(int i=0;i<Performance.PAIRS.length;i++)
            if(Performance.PAIRS[i][0].equals(r.optString("rater"))
                &&Performance.PAIRS[i][1].equals(r.optString("ratee")))pairIndex=i;
        final int pi=pairIndex;
        Button re=pill("复评录入",INPUT,VIOLET);
        re.setOnClickListener(v->showPerformanceForm(pi));
        Button del=pill("删除此条",INPUT,UiTokens.DANGER);
        del.setOnClickListener(v->confirmDeletePerformance(index,r));
        br.addView(re,new LinearLayout.LayoutParams(0,dp(48),1));
        LinearLayout.LayoutParams dl=new LinearLayout.LayoutParams(0,dp(48),1);dl.leftMargin=dp(8);
        br.addView(del,dl);c.addView(br,brLp);
        return c;
    }
    void confirmDeletePerformance(int index,JSONObject r){
        new AlertDialog.Builder(this,dlgTheme()).setTitle("删除评分记录")
            .setMessage("删除 "+r.optString("time")+" "+r.optString("rater")+" 评 "
                +r.optString("ratee")+" 这条记录？")
            .setNegativeButton("取消",null)
            .setPositiveButton("删除",(d,w)->{
                JSONArray a=performanceRecords();
                if(index>=0&&index<a.length())a.remove(index);
                savePerformanceRecords(a);renderPerformance();toast("已删除这条评分记录");})
            .show();}
    void confirmClearPerformance(){
        JSONArray a=performanceRecords();
        if(a.length()==0){toast("暂无评分记录");return;}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("清空评分记录")
            .setMessage("清空全部 "+a.length()
                +" 条绩效评分记录？此操作不可恢复。")
            .setNegativeButton("取消",null)
            .setPositiveButton("清空",(d,w)->{
                savePerformanceRecords(new JSONArray());renderPerformance();
                toast("已清空评分记录");})
            .show();}
    EditText performanceField(String hint,boolean multiline,boolean numeric){
        EditText e=new EditText(this);e.setHint(hint);
        if(multiline){e.setMinLines(2);e.setMaxLines(4);}
        else e.setSingleLine(true);
        if(numeric)e.setInputType(InputType.TYPE_CLASS_NUMBER);
        return dlg(e);}
    void showPerformanceForm(int presetPair){
        final int[] pair={presetPair>=0&&presetPair<Performance.PAIRS.length?presetPair:0};
        final int[] status={0};
        LinearLayout outer=new LinearLayout(this);outer.setOrientation(LinearLayout.VERTICAL);
        outer.setPadding(dp(20),dp(10),dp(20),dp(6));
        outer.addView(tv(Performance.CHAIN,12.5f,SUB,false));
        TextView pairLabel=tv("评分关系（上级评下级）",13.5f,TEXT,true);
        pairLabel.setPadding(0,dp(10),0,dp(4));outer.addView(pairLabel);
        Button pairBtn=pill(Performance.pairLabel(pair[0]),INPUT,TEXT);
        pairBtn.setOnClickListener(v->new AlertDialog.Builder(this,dlgTheme())
            .setTitle("选择评分关系（按评分链）")
            .setItems(Performance.pairLabels(),(d,w)->{
                pair[0]=w;pairBtn.setText(Performance.pairLabel(w));}).show());
        outer.addView(pairBtn,new LinearLayout.LayoutParams(-1,dp(52)));
        EditText[] scoreFields=new EditText[Performance.DIMENSIONS.length];
        for(int i=0;i<Performance.DIMENSIONS.length;i++){
            TextView lb=tv(Performance.DIMENSION_DESC[i]+"（0–100）",12.5f,TEXT,true);
            lb.setPadding(0,dp(10),0,dp(4));outer.addView(lb);
            scoreFields[i]=performanceField(Performance.DIMENSIONS[i]+"分，如 80",false,true);
            outer.addView(scoreFields[i],new LinearLayout.LayoutParams(-1,dp(52)));}
        TextView commentLabel=tv("评语（写清依据，实事求是）",13.5f,TEXT,true);
        commentLabel.setPadding(0,dp(10),0,dp(4));outer.addView(commentLabel);
        EditText comment=performanceField("如：本周节点按时，质量返工 1 次…",true,false);
        outer.addView(comment);
        TextView statusLabel=tv("整改/复评状态（懈怠先提醒协助）",13.5f,TEXT,true);
        statusLabel.setPadding(0,dp(10),0,dp(4));outer.addView(statusLabel);
        Button statusBtn=pill(Performance.STATUSES[0],INPUT,TEXT);
        statusBtn.setOnClickListener(v->new AlertDialog.Builder(this,dlgTheme())
            .setTitle("选择整改/复评状态")
            .setItems(Performance.STATUSES,(d,w)->{
                status[0]=w;statusBtn.setText(Performance.STATUSES[w]);}).show());
        outer.addView(statusBtn,new LinearLayout.LayoutParams(-1,dp(52)));
        TextView measureLabel=tv("整改措施（低分/整改中必填，上级协助提出）",13.5f,TEXT,true);
        measureLabel.setPadding(0,dp(10),0,dp(4));outer.addView(measureLabel);
        EditText measure=performanceField("改什么、怎么改、上级怎么协助督促…",true,false);
        outer.addView(measure);
        TextView deadlineLabel=tv("整改期限（低分/整改中必填，到期复评）",13.5f,TEXT,true);
        deadlineLabel.setPadding(0,dp(10),0,dp(4));outer.addView(deadlineLabel);
        EditText deadline=performanceField("如 2026-12-27 或 3天内",false,false);
        outer.addView(deadline,new LinearLayout.LayoutParams(-1,dp(52)));
        TextView hint=tv("平均<70或任一项<60视为待整改：必须定整改措施与期限，状态不能选未需整改/复评通过；到期复评，未改逐级上报。记录只存本机。",12,SUB,false);
        hint.setPadding(0,dp(8),0,0);outer.addView(hint);
        ScrollView sv=new ScrollView(this);sv.addView(outer);
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme())
            .setTitle("录入绩效评分").setView(sv)
            .setNegativeButton("取消",null)
            .setPositiveButton("保存评分",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            .setOnClickListener(v->{
                int[] scores=new int[Performance.DIMENSIONS.length];
                for(int i=0;i<scores.length;i++)
                    scores[i]=Performance.parseScore(scoreFields[i].getText().toString());
                String err=Performance.validate(pair[0],scores,comment.getText().toString(),
                    measure.getText().toString(),deadline.getText().toString(),
                    Performance.STATUSES[status[0]]);
                if(!err.isEmpty()){toast(err);return;}
                try{
                    JSONObject r=new JSONObject();
                    r.put("rater",Performance.PAIRS[pair[0]][0]);
                    r.put("ratee",Performance.PAIRS[pair[0]][1]);
                    JSONArray sa=new JSONArray();
                    for(int s:scores)sa.put(s);
                    r.put("scores",sa);
                    r.put("comment",comment.getText().toString().trim());
                    r.put("measure",measure.getText().toString().trim());
                    r.put("deadline",deadline.getText().toString().trim());
                    r.put("status",Performance.STATUSES[status[0]]);
                    r.put("time",new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.CHINA)
                        .format(new java.util.Date()));
                    JSONArray a=performanceRecords();a.put(r);
                    while(a.length()>500)a.remove(0);
                    savePerformanceRecords(a);
                }catch(Exception e){toast("保存失败："+e.getMessage());return;}
                dialog.dismiss();renderPerformance();
                toast("已保存："+Performance.pairLabel(pair[0])+" "
                    +Performance.avgText(Performance.average(scores))+"分（"
                    +Performance.grade(Performance.average(scores))+"）");
                addOpLog("绩效评分 "+Performance.pairLabel(pair[0])+" "
                    +Performance.avgText(Performance.average(scores))+"分");
            }));
        dialog.show();
    }

    // ---------- 项目任务模式（v2.9.0）：逐级流转 + 潘凤门槛 + 拍板链 + 成果共享 ----------
    JSONObject projectTaskStore(){
        try{return new JSONObject(prefs().getString(serverKey("project_task_flow_v1"),"{}"));}
        catch(Exception e){return new JSONObject();}}
    void saveProjectTaskStore(JSONObject store){
        prefs().edit().putString(serverKey("project_task_flow_v1"),store.toString()).apply();}
    String projectTaskKey(JSONObject sp,JSONObject assignment){
        int sid=sp==null?0:sp.optInt("id");
        if(assignment==null)return "split:"+sid+":project";
        int aid=assignment.optInt("id");
        if(aid>0)return "split:"+sid+":task:"+aid;
        String seed=clean(assignment,"assignee_name")+"|"+clean(assignment,"title");
        return "split:"+sid+":task:h"+Integer.toHexString(seed.hashCode());}
    String projectTitleOf(JSONObject sp){
        String body=clean(sp,"body").replace("\n"," ").trim();
        if(body.length()>26)body=body.substring(0,26)+"…";
        return "项目 #"+sp.optInt("id")+(body.isEmpty()?"":" "+body);}
    String taskTitleOf(JSONObject sp,JSONObject assignment){
        if(assignment!=null&&!clean(assignment,"title").isEmpty())return clean(assignment,"title");
        String body=clean(sp,"body").replace("\n"," ").trim();
        if(body.length()>40)body=body.substring(0,40)+"…";
        return body.isEmpty()?"项目需求（待凤雏拆分）":body;}
    int projectTaskStage(JSONObject sp,JSONObject assignment,JSONObject record,JSONObject store){
        if(record!=null&&record.has("stage"))return ProjectTaskFlow.clamp(record.optInt("stage"));
        JSONArray as=sp.optJSONArray("assignments");
        int inferred=ProjectTaskFlow.inferredStage(sp.optString("display_status"),
            assignment==null?"":assignment.optString("status"),as!=null&&as.length()>0);
        // 子任务还没单独流转记录时，继承项目级已批准/驳回到的阶段（到整改为止）；
        // 复测/验收必须逐个任务走潘凤复测，不靠继承跳过。
        if(assignment!=null&&store!=null){
            JSONObject projectRecord=store.optJSONObject(projectTaskKey(sp,null));
            if(projectRecord!=null&&projectRecord.has("stage")){
                int projectStage=ProjectTaskFlow.clamp(projectRecord.optInt("stage"));
                if(projectStage<=ProjectTaskFlow.FIX)
                    inferred=Math.max(inferred,projectStage);
            }
        }
        return inferred;}
    /** 被点名者里有官方连接成员时，请助理转发，避免 @ 了却唤不醒。 */
    String officialForwardNote(String msg){
        java.util.List<String> names=new java.util.ArrayList<>();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            if(!isVisibleMember(m)||"admin".equals(m.optString("role")))continue;
            String name=clean(m,"name");
            if(!name.isEmpty()&&msg.contains("@"+name)&&isOfficial(m)
                &&!name.equals(assistantName())&&!names.contains(name))names.add(name);}
        if(names.isEmpty())return "";
        return "\n@"+assistantName()+" 请通过官方连接转发给"+String.join("、",names)+"，结果同步回群里。";}
    String projectTasksSig(JSONObject store){
        int h=dark?1:0;h=PerfLogic.mix(h,serverMode);h=PerfLogic.mix(h,projectTaskBusy);
        h=PerfLogic.mix(h,assistantName());h=PerfLogic.mix(h,jsonHash(store));
        h=PerfLogic.mix(h,reportSnapshotVersion);
        for(int i=0;i<splits.length();i++){JSONObject sp=splits.optJSONObject(i);if(sp==null)continue;
            h=PerfLogic.mix(h,jsonHash(sp,"waiting_seconds"));}
        return String.valueOf(h);}
    void renderProjectTasks(){
        if(projectTaskBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"projectTasks")){dirtyProjectTasks=true;return;}
        JSONObject store=projectTaskStore();
        String sig=projectTasksSig(store);
        if(sig.equals(sigProjectTasks))return;
        sigProjectTasks=sig;
        int scrollY=0;ViewParent parent=projectTaskBox.getParent();
        if(parent instanceof ScrollView)scrollY=((ScrollView)parent).getScrollY();
        projectTaskBox.removeAllViews();
        LinearLayout head=card();head.addView(ct("项目任务模式"));
        head.addView(tv(ProjectTaskFlow.CHAIN,12.5f,TEXT,true));
        head.addView(tv(ProjectTaskFlow.REPORT_CHAIN,12.5f,SUB,false));
        TextView gate=tv(ProjectTaskFlow.PANFENG_GATE,12.5f,UiTokens.WARNING_DARK,true);
        gate.setPadding(0,dp(4),0,0);head.addView(gate);
        TextView duty=tv(ProjectTaskFlow.PANFENG_DUTY,12.5f,SUB,false);
        duty.setPadding(0,dp(4),0,0);head.addView(duty);
        TextView share=tv(ProjectTaskFlow.SHARE_RULE,12.5f,SUB,false);
        share.setPadding(0,dp(4),0,0);head.addView(share);
        TextView decision=tv(DecisionChain.CHAIN+"\n"+DecisionChain.PANFENG_ROUTE+"\n"+DecisionChain.RULE,12.5f,UiTokens.WARNING_DARK,true);
        decision.setPadding(0,dp(4),0,0);head.addView(decision);
        LinearLayout hr=hbox();LinearLayout.LayoutParams hrLp=new LinearLayout.LayoutParams(-1,-2);
        hrLp.topMargin=dp(8);
        Button filesBtn=pill("查看共享文件",INPUT,TEXT);
        filesBtn.setOnClickListener(v->showPage("files"));
        Button reportBtn=pill("汇报结果",INPUT,TEXT);
        reportBtn.setOnClickListener(v->showPage("report"));
        Button splitBtn=pill("项目拆分",INPUT,TEXT);
        splitBtn.setOnClickListener(v->showPage("split"));
        Button perfBtn=pill("绩效",INPUT,TEXT);
        perfBtn.setOnClickListener(v->showPage("performance"));
        hr.addView(filesBtn,new LinearLayout.LayoutParams(0,dp(48),1));
        LinearLayout.LayoutParams h2=new LinearLayout.LayoutParams(0,dp(48),1);h2.leftMargin=dp(8);
        hr.addView(reportBtn,h2);
        LinearLayout.LayoutParams h3=new LinearLayout.LayoutParams(0,dp(48),1);h3.leftMargin=dp(8);
        hr.addView(splitBtn,h3);
        LinearLayout.LayoutParams h4=new LinearLayout.LayoutParams(0,dp(48),1);h4.leftMargin=dp(8);
        hr.addView(perfBtn,h4);
        head.addView(hr,hrLp);
        TextView note=tv("批准只能进下一阶段，驳回退回整改并写原因；决定先发到当前聊天会话点名下一负责人，发送成功才流转并记记录（按当前线路存本机）。",11.5f,SUB,false);
        note.setPadding(0,dp(6),0,0);head.addView(note);
        projectTaskBox.addView(head);
        if(splits.length()==0){
            LinearLayout empty=card();
            empty.addView(tv("暂无项目任务。点右上角「＋ 新建项目」把需求交给凤雏拆分，拆出的子任务会自动出现在这里，逐级流转：阶段拆分→执行→潘凤测试→整改→复测→助理验收→批准完成。",13.5f,SUB,false));
            Button create=pill("＋ 新建项目任务",VIOLET,UiTokens.ON_PRIMARY);
            create.setOnClickListener(v->showSplit(true));
            LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(-1,dp(50));clp.topMargin=dp(8);
            empty.addView(create,clp);
            projectTaskBox.addView(empty);
        }
        int show=Math.min(10,splits.length());
        for(int i=0;i<show;i++){JSONObject sp=splits.optJSONObject(i);if(sp==null)continue;
            projectTaskBox.addView(projectTaskProjectCard(sp,store));}
        if(splits.length()>show)
            projectTaskBox.addView(tv("更早的 "+(splits.length()-show)+" 个项目在「项目拆分」页查看。",12.5f,SUB,false));
        if(parent instanceof ScrollView&&scrollY>0){
            final int y=scrollY;((ScrollView)parent).post(()->((ScrollView)parent).scrollTo(0,y));}
    }
    LinearLayout projectTaskProjectCard(JSONObject sp,JSONObject store){
        LinearLayout c=card();
        LinearLayout hr=hbox();
        hr.addView(tv("◈ "+projectTitleOf(sp),15.5f,TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
        String disp=sp.optString("display_status");
        int color="done".equals(disp)?UiTokens.SUCCESS:"assigned".equals(disp)?UiTokens.TEAL:
            "processing".equals(disp)?UiTokens.WARNING:SUB;
        hr.addView(tv(sp.optString("status_label"),13,color,true));
        c.addView(hr);
        String body=clean(sp,"body");
        if(body.length()>90)body=body.substring(0,90)+"…";
        if(!body.isEmpty())c.addView(tv("需求："+body,13,SUB,false));
        JSONArray as=sp.optJSONArray("assignments");
        JSONObject counts=sp.optJSONObject("progress_counts");
        {
            int subDone=counts==null?0:counts.optInt("done");
            int subTotal=counts==null?0:counts.optInt("total");
            int projectStage=projectTaskStage(sp,null,store.optJSONObject(projectTaskKey(sp,null)),store);
            TextView prog=tv(ProjectTaskFlow.progressText(projectStage,subDone,subTotal)
                +" · 负责人："+ProjectTaskFlow.owner(projectStage),12.5f,VIOLET,true);
            prog.setPadding(0,dp(4),0,0);c.addView(prog);
            ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);bar.setProgress(ProjectTaskFlow.progressPercent(projectStage,subDone,subTotal));
            bar.setProgressTintList(ColorStateList.valueOf(
                projectStage>=ProjectTaskFlow.DONE?UiTokens.SUCCESS:VIOLET));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
            LinearLayout.LayoutParams barLp=new LinearLayout.LayoutParams(-1,dp(8));
            barLp.topMargin=dp(4);barLp.bottomMargin=dp(4);c.addView(bar,barLp);
            c.addView(tv(relatedApprovalText(sp),12.5f,
                relatedApprovalPending(sp)>0?UiTokens.DANGER:UiTokens.SUCCESS,true));
        }
        if(counts!=null&&counts.optInt("total")>0)
            c.addView(tv("子任务：共 "+counts.optInt("total")+" · 完成 "+counts.optInt("done")+
                " · 执行中 "+counts.optInt("doing")+" · 待接 "+counts.optInt("pending")+
                (counts.optInt("failed")>0?" · 失败 "+counts.optInt("failed"):""),12.5f,VIOLET,true));
        if(as==null||as.length()==0){
            c.addView(projectTaskCard(sp,null,store));
        }else{
            for(int j=0;j<as.length();j++){JSONObject t=as.optJSONObject(j);if(t==null)continue;
                c.addView(projectTaskCard(sp,t,store));}
        }
        return c;
    }
    LinearLayout projectTaskCard(JSONObject sp,JSONObject assignment,JSONObject store){
        final String key=projectTaskKey(sp,assignment);
        final JSONObject record=store.optJSONObject(key);
        final int stage=projectTaskStage(sp,assignment,record,store);
        final String projectTitle=projectTitleOf(sp);
        final String taskTitle=taskTitleOf(sp,assignment);
        String lastDecision=record==null?"":record.optString("last_decision");
        String lastReason=record==null?"":record.optString("last_reason");
        LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(10),dp(7),dp(10),dp(7));c.setBackground(bg(INPUT,16,LINE));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);
        c.setLayoutParams(lp);
        LinearLayout hr=hbox();
        hr.addView(tv(taskTitle,14.5f,TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
        int stageColor=stage==ProjectTaskFlow.DONE?UiTokens.SUCCESS:
            "reject".equals(lastDecision)?UiTokens.DANGER:VIOLET;
        hr.addView(tv(ProjectTaskFlow.stageLabel(stage),13,stageColor,true));
        c.addView(hr);
        c.addView(tv(ProjectTaskFlow.stageText(stage,"reject".equals(lastDecision)),11.5f,stageColor,false));
        String serverStatus=assignment==null?sp.optString("status_label"):
            taskStatusLabel(assignment.optString("status"));
        c.addView(tv(ProjectTaskFlow.statusText(stage,lastDecision,lastReason)+
            (serverStatus.isEmpty()?"":" · 服务器："+serverStatus),12.5f,TEXT,true));
        c.addView(tv("负责人："+ProjectTaskFlow.owner(stage)+
            (assignment!=null&&!clean(assignment,"assignee_name").isEmpty()?
                " · 服务器指派："+clean(assignment,"assignee_name"):""),12.5f,SUB,false));
        c.addView(tv("汇报对象："+ProjectTaskFlow.reportTo(stage)+"（不能越级，老板点名优先）",12.5f,SUB,false));
        c.addView(tv("本阶段："+ProjectTaskFlow.action(stage),12.5f,SUB,false));
        DecisionChain.Route route=DecisionChain.forStage(stage);
        TextView routeView=tv("⚖ "+route.line()+"\n审核要求："+DecisionChain.AUDIT,12,UiTokens.WARNING_DARK,true);
        routeView.setPadding(0,dp(3),0,0);c.addView(routeView);
        {
            JSONObject cnt=sp.optJSONObject("progress_counts");
            int sd=assignment!=null&&("done".equals(assignment.optString("status"))
                ||"completed".equals(assignment.optString("status")))?1
                :cnt==null?0:cnt.optInt("done");
            int stot=assignment!=null?1:cnt==null?0:cnt.optInt("total");
            TextView prog=tv(ProjectTaskFlow.progressText(stage,sd,stot),12.5f,VIOLET,true);
            prog.setPadding(0,dp(4),0,0);c.addView(prog);
            ProgressBar bar=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
            bar.setMax(100);bar.setProgress(ProjectTaskFlow.progressPercent(stage,sd,stot));
            bar.setProgressTintList(ColorStateList.valueOf(
                stage>=ProjectTaskFlow.DONE?UiTokens.SUCCESS:VIOLET));
            bar.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
            LinearLayout.LayoutParams barLp=new LinearLayout.LayoutParams(-1,dp(8));
            barLp.topMargin=dp(4);barLp.bottomMargin=dp(4);c.addView(bar,barLp);
        }
        String deadline=assignment==null?clean(sp,"deadline"):clean(assignment,"deadline");
        if(deadline.isEmpty()&&assignment!=null)deadline=clean(sp,"deadline");
        long nowMs=System.currentTimeMillis();
        boolean overdue=ProjectTaskFlow.isOverdue(stage,deadline,nowMs);
        boolean dueSoon=ProjectTaskFlow.isDueSoon(stage,deadline,nowMs);
        c.addView(tv(ProjectTaskFlow.deadlineText(stage,deadline,nowMs),12.5f,
            overdue?UiTokens.DANGER:dueSoon?UiTokens.WARNING_DARK:SUB,overdue||dueSoon));
        c.addView(tv(performanceClosureText(stage),12.5f,
            performanceClosureUrgent(stage)?UiTokens.DANGER:SUB,
            performanceClosureUrgent(stage)));
        if(record!=null){
            JSONArray hist=record.optJSONArray("history");
            if(hist!=null&&hist.length()>0){
                JSONObject last=hist.optJSONObject(hist.length()-1);
                if(last!=null)c.addView(tv("最近记录："+last.optString("time")+" "+
                    ("reject".equals(last.optString("decision"))?"驳回":"批准")+" "+
                    ProjectTaskFlow.stageLabel(last.optInt("from"))+"→"+
                    ProjectTaskFlow.stageLabel(last.optInt("to"))+
                    (clean(last,"approver").isEmpty()?"":" · 拍板人："+clean(last,"approver"))+
                    (clean(last,"reason").isEmpty()?"":" · "+clean(last,"reason")),12,SUB,false));
            }
        }
        LinearLayout row=hbox();LinearLayout.LayoutParams rowLp=new LinearLayout.LayoutParams(-1,-2);
        rowLp.topMargin=dp(8);
        Button approve=pill(stage>=ProjectTaskFlow.DONE?"已批准完成":
            "批准→"+ProjectTaskFlow.stageLabel(ProjectTaskFlow.nextStage(stage)),UiTokens.SUCCESS,UiTokens.ON_PRIMARY);
        approve.setEnabled(!projectTaskBusy&&ProjectTaskFlow.canApprove(stage));
        approve.setContentDescription("批准进入下一阶段 "+ProjectTaskFlow.stageLabel(ProjectTaskFlow.nextStage(stage)));
        approve.setOnClickListener(v->confirmProjectTaskDecision(sp,assignment,key,projectTitle,taskTitle,stage,false));
        Button reject=pill("驳回→整改",UiTokens.DANGER,UiTokens.ON_PRIMARY);
        reject.setEnabled(!projectTaskBusy&&ProjectTaskFlow.canReject(stage));
        reject.setContentDescription("驳回并退回整改，写明原因");
        reject.setOnClickListener(v->confirmProjectTaskDecision(sp,assignment,key,projectTitle,taskTitle,stage,true));
        Button history=pill("记录",INPUT,TEXT);
        history.setOnClickListener(v->showProjectTaskHistory(projectTitle,taskTitle,stage,record));
        row.addView(approve,new LinearLayout.LayoutParams(0,dp(48),1.25f));
        LinearLayout.LayoutParams r2=new LinearLayout.LayoutParams(0,dp(48),1);r2.leftMargin=dp(8);
        row.addView(reject,r2);
        LinearLayout.LayoutParams r3=new LinearLayout.LayoutParams(0,dp(48),0.7f);r3.leftMargin=dp(8);
        row.addView(history,r3);
        c.addView(row,rowLp);
        LinearLayout row2=hbox();
        Button shareBtn=pill("共享成果 · 引用论证",INPUT,VIOLET);
        shareBtn.setEnabled(!projectTaskBusy);
        shareBtn.setContentDescription("通知项目成员共享代码文件输出结果，可引用论证改进，重要成果进汇报结果");
        shareBtn.setOnClickListener(v->showProjectTaskShare(projectTitle,taskTitle,stage));
        Button perfEntry=pill("绩效入口",INPUT,TEXT);
        perfEntry.setContentDescription("打开绩效页录入评分、低分整改期限与复评");
        perfEntry.setOnClickListener(v->showPage("performance"));
        Button reportEntry=pill("汇报批准",INPUT,TEXT);
        reportEntry.setContentDescription("打开汇报页看批准记录，状态与项目任务同步");
        reportEntry.setOnClickListener(v->showPage("report"));
        row2.addView(shareBtn,new LinearLayout.LayoutParams(0,dp(48),1.4f));
        LinearLayout.LayoutParams pLp=new LinearLayout.LayoutParams(0,dp(48),1);
        pLp.leftMargin=dp(8);row2.addView(perfEntry,pLp);
        LinearLayout.LayoutParams rLp=new LinearLayout.LayoutParams(0,dp(48),1);
        rLp.leftMargin=dp(8);row2.addView(reportEntry,rLp);
        LinearLayout.LayoutParams row2Lp=new LinearLayout.LayoutParams(-1,-2);
        row2Lp.topMargin=dp(8);c.addView(row2,row2Lp);
        return c;
    }
    int relatedApprovalSessionId(JSONObject sp){
        int sid=sp.optInt("session_id",0);
        if(sid==0)sid=sp.optInt("project_id",0);
        if(sid==0)sid=sp.optInt("chat_session_id",0);
        if(sid!=0)return sid;
        int byTitle=projectSessionForTitle(projectTitleOf(sp));
        return byTitle==chatSessionId&&sessions.length()==0?Integer.MIN_VALUE:byTitle;
    }
    ReportCenter.ProjectApprovalCounts relatedApprovalCounts(JSONObject sp){
        int sid=relatedApprovalSessionId(sp);
        if(sid==Integer.MIN_VALUE)return null;
        return ReportCenter.countProjectApprovals(
            reportApprovalRows(reportSnapshot()),sid,generalChatSessionId());
    }
    int relatedApprovalPending(JSONObject sp){
        ReportCenter.ProjectApprovalCounts c=relatedApprovalCounts(sp);
        return c==null?0:c.bossPending;
    }
    String relatedApprovalText(JSONObject sp){
        ReportCenter.ProjectApprovalCounts c=relatedApprovalCounts(sp);
        if(c==null)return "汇报批准：点「汇报批准」看批准记录（与汇报页同步）";
        return "汇报批准同步："+ReportCenter.projectBossPendingLabel(c)
            +" · 下层待确认 "+c.lowerPending+" · 待补理由 "+c.awaitingReason
            +" · ✓ 已批准 "+c.approved
            +(c.rejected>0?" · ✕ 已驳回 "+c.rejected:"")
            +"（与汇报页项目框同一口径）";
    }
    JSONObject latestPerformanceFor(String ratee){
        JSONArray records=performanceRecords();
        for(int i=records.length()-1;i>=0;i--){
            JSONObject r=records.optJSONObject(i);
            if(r!=null&&ratee.equals(r.optString("ratee")))return r;
        }
        return null;
    }
    boolean performanceClosureUrgent(int stage){
        long now=System.currentTimeMillis();
        for(String ratee:ProjectTaskFlow.performanceRatees(stage)){
            JSONObject r=latestPerformanceFor(ratee);
            if(r==null)continue;
            int[] scores=performanceScoresOf(r);
            if(Performance.needsRectification(scores)
                    &&Performance.rectifyOverdue(r.optString("deadline"),
                        r.optString("status"),now))return true;
        }
        return false;
    }
    String performanceClosureText(int stage){
        long now=System.currentTimeMillis();
        StringBuilder sb=new StringBuilder("绩效闭环：");
        boolean any=false;
        for(String ratee:ProjectTaskFlow.performanceRatees(stage)){
            JSONObject r=latestPerformanceFor(ratee);
            if(any)sb.append("；");
            any=true;
            if(r==null){sb.append(ratee).append("暂无评分");continue;}
            int[] scores=performanceScoresOf(r);
            double avg=Performance.average(scores);
            sb.append(ratee).append(" ").append(Performance.avgText(avg)).append("分");
            if(Performance.needsRectification(scores)){
                sb.append(" · 低分整改（").append(r.optString("status")).append("）· ")
                  .append(Performance.rectifyDeadlineText(
                      r.optString("deadline"),r.optString("status"),now));
            }else sb.append(" · ").append(r.optString("status"));
        }
        sb.append("。点「绩效入口」录入/复评。");
        return sb.toString();
    }
    void confirmProjectTaskDecision(JSONObject sp,JSONObject assignment,String key,
            String projectTitle,String taskTitle,int stage,boolean reject){
        if(projectTaskBusy){toast("上一条决定正在发送，请稍等");return;}
        final int to=reject?ProjectTaskFlow.rejectStage(stage):ProjectTaskFlow.nextStage(stage);
        if(!ProjectTaskFlow.legalTransition(stage,to,reject)){
            toast("阶段不合法：只能逐级流转，软件不能跳过潘凤测试复测");return;}
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20),dp(8),dp(20),0);
        f.addView(tv(projectTitle+" · "+taskTitle,13.5f,TEXT,true));
        f.addView(tv(ProjectTaskFlow.stageLabel(stage)+" → "+ProjectTaskFlow.stageLabel(to)+
            "\n负责人："+ProjectTaskFlow.owner(to)+
            "\n汇报对象："+ProjectTaskFlow.reportTo(to)+"（不能越级，老板点名优先）"+
            "\n"+ProjectTaskFlow.action(to)+"\n"+ProjectTaskFlow.PANFENG_GATE+
            "\n"+DecisionChain.forStage(stage).full()+
            "\n"+DecisionChain.CHAIN,13,SUB,false));
        EditText in=dlg(new EditText(this));
        in.setHint(reject?"驳回原因/问题清单（可选，填了记录通知）":"批准备注（可选）");
        in.setTextColor(TEXT);in.setMinLines(3);in.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams il=new LinearLayout.LayoutParams(-1,-2);il.topMargin=dp(10);
        f.addView(in,il);
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme())
            .setTitle(reject?"驳回退回整改":"批准进入"+ProjectTaskFlow.stageLabel(to))
            .setView(f)
            .setPositiveButton(reject?"确认驳回":"确认批准",null)
            .setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String reason=in.getText().toString().trim();
            dialog.dismiss();
            applyProjectTaskDecision(key,projectTitle,taskTitle,stage,to,reject,reason);
        }));
        dialog.show();in.requestFocus();
    }
    void applyProjectTaskDecision(String key,String projectTitle,String taskTitle,
            int from,int to,boolean reject,String reason){
        if(projectTaskBusy)return;
        projectTaskBusy=true;sigProjectTasks="";renderProjectTasks();
        String msg=ProjectTaskFlow.decisionMessage(projectTitle,taskTitle,from,to,reject,reason,assistantName());
        msg+=officialForwardNote(msg);
        sendChatRawTo(msg,projectSessionForTitle(projectTitle),ChatMode.NORMAL,null,
            ()->{projectTaskBusy=false;sigProjectTasks="";renderProjectTasks();
                toast("通知发送失败，阶段未流转、未记记录，请重试");},
            ()->{
                JSONObject store=projectTaskStore();
                JSONObject record=store.optJSONObject(key);
                if(record==null)record=new JSONObject();
                JSONArray hist=record.optJSONArray("history");
                if(hist==null)hist=new JSONArray();
                String now=new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm",Locale.CHINA)
                    .format(new java.util.Date());
                try{
                    JSONObject entry=new JSONObject();
                    entry.put("time",now);entry.put("decision",reject?"reject":"approve");
                    entry.put("from",from);entry.put("to",to);entry.put("reason",reason);
                    DecisionChain.Route route=DecisionChain.forStage(from);
                    entry.put("decision_level",route.level);
                    entry.put("submitter",route.submitter);
                    entry.put("approver",route.approver);
                    entry.put("project",projectTitle);entry.put("task",taskTitle);
                    hist.put(entry);
                    while(hist.length()>50)hist.remove(0);
                    record.put("stage",to);
                    record.put("last_decision",reject?"reject":"approve");
                    record.put("last_reason",reason);
                    record.put("updated_at",now);
                    record.put("history",hist);
                    store.put(key,record);
                }catch(Exception ignored){}
                saveProjectTaskStore(store);
                projectTaskBusy=false;sigProjectTasks="";renderProjectTasks();
                fetchReports(); // 与汇报批准状态同步刷新计数与项目框
                addOpLog((reject?"项目任务驳回→整改：":"项目任务批准→"+ProjectTaskFlow.stageLabel(to)+"：")+taskTitle);
                toast(reject?"已驳回退回整改，原因已记录并通知技术部":
                    "已批准进入"+ProjectTaskFlow.stageLabel(to)+"，已通知负责人");
            });
    }
    void showProjectTaskHistory(String projectTitle,String taskTitle,int stage,JSONObject record){
        StringBuilder sb=new StringBuilder();
        sb.append(projectTitle).append(" · ").append(taskTitle).append("\n")
          .append("当前阶段：").append(ProjectTaskFlow.stageLabel(stage)).append("\n")
          .append("负责人：").append(ProjectTaskFlow.owner(stage)).append("\n")
          .append("汇报对象：").append(ProjectTaskFlow.reportTo(stage)).append("\n")
          .append(DecisionChain.forStage(stage).full()).append("\n")
          .append(DecisionChain.CHAIN).append("\n")
          .append(DecisionChain.PANFENG_ROUTE).append("\n\n");
        JSONArray hist=record==null?null:record.optJSONArray("history");
        if(hist==null||hist.length()==0){
            sb.append("暂无批准/驳回记录。当前阶段按服务器拆分/子任务状态推断，推断不跳过潘凤：子任务做完只到潘凤测试验证。");
        }else{
            for(int i=hist.length()-1;i>=0;i--){JSONObject e=hist.optJSONObject(i);if(e==null)continue;
                sb.append("· ").append(e.optString("time")).append(" ")
                  .append("reject".equals(e.optString("decision"))?"驳回":"批准").append(" ")
                  .append(ProjectTaskFlow.stageLabel(e.optInt("from"))).append("→")
                  .append(ProjectTaskFlow.stageLabel(e.optInt("to")));
                if(!clean(e,"approver").isEmpty())
                    sb.append("\n  拍板层级：").append(clean(e,"decision_level"))
                      .append(" · 拍板人：").append(clean(e,"approver"));
                if(!clean(e,"reason").isEmpty())sb.append("\n  原因/备注：").append(clean(e,"reason"));
                sb.append("\n");}
        }
        ScrollView sv=new ScrollView(this);TextView t=tv(sb.toString(),14,TEXT,false);
        t.setPadding(dp(20),dp(8),dp(20),dp(8));t.setTextIsSelectable(true);sv.addView(t);
        new AlertDialog.Builder(this,dlgTheme()).setTitle("流转记录")
            .setView(sv).setPositiveButton("知道了",null)
            .setNeutralButton("复制全部",(d,w)->{copyText(sb.toString());toast("已复制");}).show();
    }
    void showProjectTaskShare(String projectTitle,String taskTitle,int stage){
        if(projectTaskBusy){toast("上一条正在发送，请稍等");return;}
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);
        f.setPadding(dp(20),dp(8),dp(20),0);
        f.addView(tv(projectTitle+" · "+taskTitle+" · 当前阶段："+ProjectTaskFlow.stageLabel(stage),13.5f,TEXT,true));
        f.addView(tv(ProjectTaskFlow.SHARE_RULE+"\n负责人："+ProjectTaskFlow.owner(stage)+
            "\n汇报对象："+ProjectTaskFlow.reportTo(stage)+"（不能越级，老板点名优先）",13,SUB,false));
        EditText in=dlg(new EditText(this));
        in.setHint("想让成员重点查看/引用/论证什么（可空）");
        in.setTextColor(TEXT);in.setMinLines(2);in.setGravity(Gravity.TOP);
        LinearLayout.LayoutParams il=new LinearLayout.LayoutParams(-1,-2);il.topMargin=dp(10);
        f.addView(in,il);
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme())
            .setTitle("共享成果 · 引用论证改进").setView(f)
            .setPositiveButton("通知成员共享",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String noteText=in.getText().toString().trim();
            dialog.dismiss();
            projectTaskBusy=true;sigProjectTasks="";renderProjectTasks();
            String msg=ProjectTaskFlow.mentionsFor(stage,assistantName())+
                " 【项目成果共享】"+projectTitle+"任务「"+taskTitle+"」当前阶段："+
                ProjectTaskFlow.stageLabel(stage)+"。请把代码、文件、输出结果发到项目内共享可见，"+
                "项目成员可查看、引用、论证、改进；只限项目成员，不外泄令牌、密码和隐私；"+
                "重要成果整理进汇报结果。汇报对象："+ProjectTaskFlow.reportTo(stage)+
                "，逐级汇报不能越级；老板直接点名优先。"+
                (noteText.isEmpty()?"":"重点："+noteText);
            msg+=officialForwardNote(msg);
            sendChatRawTo(msg,projectSessionForTitle(projectTitle),ChatMode.NORMAL,null,
                ()->{projectTaskBusy=false;sigProjectTasks="";renderProjectTasks();
                    toast("共享通知发送失败，未发出，请重试");},
                ()->{projectTaskBusy=false;sigProjectTasks="";renderProjectTasks();
                    toast("已通知成员共享成果，重要成果进汇报结果");});
        }));
        dialog.show();
    }
    void showSplitDetail(JSONObject sp){
        StringBuilder sb=new StringBuilder();
        sb.append("负责人：").append(SplitFlow.ownerLabel(clean(sp,"target_name"))).append("\n")
          .append("当前阶段：").append(SplitFlow.stageLabel(splitStage(sp))).append("\n")
          .append(splitSteps(sp)).append("\n")
          .append(splitDeadline(sp)).append(" · ").append(splitBlocker(sp))
          .append("\n\n需求：\n")
          .append(sp.optString("body")).append("\n");
        JSONArray ev=sp.optJSONArray("events");
        if(ev!=null&&ev.length()>0){sb.append("\n项目进展：\n");
            for(int j=0;j<ev.length();j++){JSONObject e=ev.optJSONObject(j);if(e==null)continue;
                sb.append("· ").append(e.optString("created_at")).append(" ")
                  .append(clean(e,"actor_name")).append("：").append(e.optString("body")).append("\n");}}
        JSONArray as=sp.optJSONArray("assignments");
        if(as!=null&&as.length()>0){sb.append("\n指派结果：\n");
            for(int j=0;j<as.length();j++){JSONObject t=as.optJSONObject(j);if(t==null)continue;
                sb.append(taskStatusLabel(t.optString("status"))).append(" ")
                  .append(clean(t,"assignee_name")).append("「").append(t.optString("title")).append("」");
                if(!clean(t,"detail").isEmpty())sb.append("\n    ").append(clean(t,"detail"));
                if(!clean(t,"result").isEmpty())sb.append("\n    结果：").append(clean(t,"result"));
                sb.append("\n");}}
        String ab=clean(sp,"assignment_body");
        if(!ab.isEmpty())sb.append("\n群里指派原文：\n").append(ab).append("\n");
        ScrollView sv=new ScrollView(this);TextView t=tv(sb.toString(),14,TEXT,false);
        t.setPadding(dp(20),dp(8),dp(20),dp(8));t.setTextIsSelectable(true);sv.addView(t);
        new AlertDialog.Builder(this,dlgTheme()).setTitle("项目拆分 #"+sp.optInt("id")+" · "+SplitFlow.stageLabel(splitStage(sp)))
            .setView(sv).setPositiveButton("知道了",null)
            .setNeutralButton("复制全部",(d,w)->{copyText(sb.toString());toast("已复制");}).show();
    }
    String targetPrefix(){
        if(selectAll||selected.isEmpty())return "";
        StringBuilder sb=new StringBuilder();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            if(isVisibleMember(m)&&selected.contains(m.optInt("id")))sb.append("@").append(m.optString("name")).append(" ");}
        return sb.toString();
    }
    /** /discuss 服务器自动建 discussion 会话：响应带新会话 id 时切过去，回复都在讨论会话。 */
    boolean handleDiscussSessionResponse(JSONObject d,String body,int sentSessionId){
        if(d==null||!ChatMode.isDiscussCommand(body))return false;
        int id=d.optInt("discussion_session_id",0);
        if(id<=0)id=d.optInt("session_id",0);
        JSONObject sess=d.optJSONObject("session");
        if(id<=0&&sess!=null)id=sess.optInt("id",0);
        JSONObject disc=d.optJSONObject("discussion");
        if(id<=0&&disc!=null)id=disc.optInt("session_id",disc.optInt("id",0));
        if(id>0&&id!=sentSessionId&&id!=chatSessionId){
            switchChatSession(id,true);
            showPage("discuss");
            toast("已进入讨论会话，成员回复都在这里");
            return true;
        }
        return false;
    }
    /**
     * 发送成功服务器自动路由总分工：返回 session_id 与发送不同时，
     * 记住为总分工会话、切过去并强制总分工模式再拉消息（switch 内 fetchMessages）。
     */
    boolean handleRoutedTotalDivisionResponse(JSONObject d,int sentSessionId,String sentMode){
        if(d==null)return false;
        int returned=d.optInt("session_id",0);
        JSONObject sess=d.optJSONObject("session");
        if(returned<=0&&sess!=null)returned=sess.optInt("id",0);
        int routed=ChatMode.routedSessionId(sentSessionId,returned);
        if(routed<=0)return false;
        // 发总聊天(0)服务器回总聊天真实 id 不是自动路由总分工，不切不改模式
        if(sentSessionId<=0&&routed==generalChatSessionId())return false;
        // 服务器字段为准：回包/会话明确总分工，或本来就以总分工模式发送，才算路由总分工；
        // 普通发送被路由到别的普通项目绝不误记成总分工。已列出的普通会话直接否决。
        boolean serverTotal=isTotalDivisionSessionObj(sess)
            ||ChatMode.isTotalDivisionFields(clean(d,"kind"),clean(d,"mode"),
                clean(d,"chat_mode"),clean(d,"partition"),clean(d,"channel"));
        JSONObject listed=findSessionById(routed);
        if(listed!=null&&!isTotalDivisionSessionObj(listed)){
            forgetTotalDivisionSession(routed);return false;}
        if(!serverTotal&&!ChatMode.TOTAL_DIVISION.equals(ChatMode.normalize(sentMode)))
            return false;
        rememberTotalDivisionSession(routed);
        if(routed!=chatSessionId)switchChatSession(routed,true);
        chatMode=ChatMode.TOTAL_DIVISION;discussionStarted=false;saveChatMode();
        updateChatModeTitle();renderChatModes();updateChatPartitionUi();
        showPage("chat");fetchMessages();fetchSessions();
        toast("已切到总分工会话，回复都在这里");
        return true;
    }
    int miscChatSessionId(){
        return ChatScope.miscTargetSession(generalChatSessionId(),chatSessionId);
    }
    /** 杂事（唤醒/公告/规则同步）统一发总聊天，不污染项目聊天。 */
    void sendMiscChat(String body,String okToast,Runnable onFail){
        sendChatRawTo(body,miscChatSessionId(),ChatMode.NORMAL,okToast,onFail);
    }
    int projectSessionForTitle(String title){
        if(title!=null&&!title.trim().isEmpty()){
            int generalId=generalChatSessionId();
            for(int i=0;i<sessions.length();i++){JSONObject x=sessions.optJSONObject(i);
                if(sessionKindMatchesObj("chat",x)&&!isTotalDivisionSessionObj(x)
                        &&x.optInt("id")!=generalId
                        &&title.trim().equals(x.optString("title").trim()))
                    return x.optInt("id");}
        }
        return chatSessionId;
    }
    /** 发送参数统一组装：session_id+分类scope+当前模式+分区+@成员id/全体，服务器据此唤醒并回同一会话。 */
    JSONObject buildSendRequest(String body,int sessionId,String mode){
        JSONObject req=new JSONObject();
        try{
            req.put("body",body);
            req.put("session_id",sessionId);req.put("project_id",sessionId);
            // 聊天分类上下文：总聊天/项目明确区分，成员只在该会话讨论回复
            int generalId=generalChatSessionId();
            String scope=ChatScope.scopeOf(sessionId,generalId);
            req.put("scope",scope);req.put("chat_scope",scope);
            req.put("is_general",ChatScope.GENERAL.equals(scope));
            req.put("general_session_id",generalId);
            req.put("session_title",sessionTitle("chat",sessionId));
            req.put("project_title",ChatScope.GENERAL.equals(scope)?""
                :sessionTitle("chat",sessionId));
            req.put("context",isTotalDivisionSession(sessionId)
                ?"【总分工】"+chatScopeLabel(sessionId)+" · 只在总分工会话拆分执行汇总"
                :ChatScope.contextLabel(sessionId,generalId,
                sessionTitle("chat",sessionId)));
            req.put("audience",ChatScope.GENERAL.equals(scope)?"all_members":"project");
            String m=ChatMode.resolveSendMode(mode,isTotalDivisionSession(sessionId),
                sessionId<=0||findSessionById(sessionId)!=null);
            req.put("mode",m);req.put("chat_mode",m);
            String partition=ChatMode.partitionForMode(m);
            req.put("partition",partition);
            // 服务器 v1.5.0：channel/kind=chat|discussion|report，聊天页只发 chat/discussion
            req.put("channel",ChatMode.channelForMode(m));
            req.put("kind",ChatMode.channelForMode(m));
            boolean totalMode=ChatMode.TOTAL_DIVISION.equals(m);
            // 明确任务上下文才带 task_id（回复带 task_id 的消息/任务卡回复），无上下文不乱带
            long ctxTaskId=ReplyHeader.sendTaskId(pendingReplyTaskId,
                pendingReplySessionId,sessionId);
            if(ctxTaskId>0)req.put("task_id",ctxTaskId);
            req.put("has_task",totalMode||ctxTaskId>0);
            req.put("tracking",totalMode);
            req.put("task_name",ctxTaskId>0&&!pendingReplyTaskName.isEmpty()
                ?pendingReplyTaskName
                :totalMode?sessionTitle("chat",sessionId):"");
            boolean mentionAll=ChatMode.hasAllMention(body);
            req.put("mention_all",mentionAll);
            JSONArray mentionIds=new JSONArray(),mentionNames=new JSONArray();
            java.util.List<String> known=new java.util.ArrayList<>();
            for(int i=0;i<members.length();i++){JSONObject mm=members.optJSONObject(i);
                if(mm!=null&&!"admin".equals(mm.optString("role")))known.add(clean(mm,"name"));}
            java.util.List<String> names=ChatMode.mentionedNames(body,known);
            for(String name:names)mentionNames.put(name);
            for(int i=0;i<members.length();i++){JSONObject mem=members.optJSONObject(i);
                if(mem==null||"admin".equals(mem.optString("role")))continue;
                if(mentionAll||names.contains(clean(mem,"name")))mentionIds.put(mem.optInt("id"));}
            req.put("mentions",mentionIds);req.put("mention_ids",mentionIds);
            req.put("mention_names",mentionNames);
            if(pendingReplyToId>0&&pendingReplySessionId==sessionId){
                req.put("reply_to_id",pendingReplyToId);
                req.put("reply_to_name",pendingReplyName);
            }
        }catch(Exception ignored){}
        return req;
    }
    boolean ensureSendSession(int sessionId,Runnable onFail){
        if(sessionId>=0)return true; // 0=总聊天/主群合法会话，服务器 validChatSession(0) 明确接受
        toast("还没选定会话，消息未发送，避免串到主群。先新建或打开一个对话。");
        fetchSessions();
        if(onFail!=null)onFail.run();
        return false;
    }
    void sendChat(String body,boolean all){sendChat(body,all,null);}
    void sendChat(String body,boolean all,Runnable onFail){
        if(token.isEmpty()){toast("先填群主令牌");if(onFail!=null)onFail.run();return;}
        final int sessionId=chatSessionId;final String mode=chatMode;
        if(!ensureSendSession(sessionId,onFail))return;
        String full;
        if(!all&&!selectAll&&!selected.isEmpty()){
            StringBuilder normal=new StringBuilder(),officialNames=new StringBuilder();
            for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
                if(!isVisibleMember(m)||!selected.contains(m.optInt("id")))continue;
                if(isOfficial(m)){if(officialNames.length()>0)officialNames.append("、");officialNames.append(clean(m,"name"));}
                else normal.append("@").append(clean(m,"name")).append(" ");}
            full=normal.toString()+body;
            if(officialNames.length()>0)full+="\n@"+assistantName()+" 请通过官方连接派给"+officialNames+"："+body+"，结果同步回群里。";
        }else full=(all?"":targetPrefix())+body;
        final String fullText=full;
        JSONObject req=buildSendRequest(fullText,sessionId,mode);
        sentPartitionPut(sessionId,fullText,ChatMode.partitionForMode(mode));
        Net.api(server(),token,"POST","messages",req,(d,e,ch)->{
            if(d!=null&&d.optBoolean("ok")){toast("已发送到当前会话");
                clearPendingReply();
                if(!handleDiscussSessionResponse(d,fullText,sessionId)
                        &&!handleRoutedTotalDivisionResponse(d,sessionId,mode)
                        &&sessionId==chatSessionId)
                    fetchMessages();
                fetchMembers();fetchSessions();fetchOverview();}
            else{sentPartitionTake(sessionId,fullText);err(d,e,ch);
                toast("发送失败，未发出："+friendlyErr(d,e));
                if(onFail!=null)onFail.run();}});
    }
    void sendChatRaw(String body){sendChatRaw(body,null);}
    void sendChatRaw(String body,String okToast){sendChatRaw(body,okToast,null);}
    void sendChatRaw(String body,String okToast,Runnable onFail){
        sendChatRawTo(body,chatSessionId,chatMode,okToast,onFail);
    }
    void sendChatRawTo(String body,int sessionId,String mode,String okToast,Runnable onFail){
        sendChatRawTo(body,sessionId,mode,okToast,onFail,null);}
    void sendChatRawTo(String body,int sessionId,String mode,String okToast,Runnable onFail,Runnable onOk){
        sendChatRawTo(body,sessionId,mode,okToast,
            errMsg->{if(onFail!=null)onFail.run();},onOk);}
    void sendChatRawTo(String body,int sessionId,String mode,String okToast,
                       java.util.function.Consumer<String> onFail,Runnable onOk){
        if(token.isEmpty()){toast("先填群主令牌");if(onFail!=null)onFail.accept("群主令牌未填写");return;}
        if(body==null||body.trim().isEmpty()){if(onFail!=null)onFail.accept("消息为空");return;}
        if(sessionId<0){if(onFail!=null)onFail.accept("会话编号无效："+sessionId);return;}
        JSONObject req=buildSendRequest(body,sessionId,mode);
        sentPartitionPut(sessionId,body,ChatMode.partitionForMode(mode));
        Net.api(server(),token,"POST","messages",req,(d,e,ch)->{
            if(d!=null&&d.optBoolean("ok")){if(okToast!=null)toast(okToast);
                if(onOk!=null)onOk.run();
                clearPendingReply();
                if(!handleDiscussSessionResponse(d,body,sessionId)
                        &&!handleRoutedTotalDivisionResponse(d,sessionId,mode)
                        &&sessionId==chatSessionId)
                    fetchMessages();
                fetchMembers();fetchSessions();fetchOverview();}
            else{sentPartitionTake(sessionId,body);err(d,e,ch);
                String errMsg=friendlyErr(d,e);
                if(onFail!=null)onFail.accept(errMsg);}});
    }
    static final String KEEPALIVE="保持 SSE 持久连接一直在线，不轮询、不周期心跳；断线自动重连，本地三层监督自动拉起。";
    void wakeAll(boolean restart){wakeAll(restart,"");}
    void wakeAll(boolean restart,String reason){
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            if(isVisibleMember(m)&&!"admin".equals(m.optString("role"))&&!isOfficial(m))pendingWake.put(m.optInt("id"),restart?"重启":"唤醒");}
        sendMiscChat(restart?"全体一键重启（原因："+reason+"）：立刻检查 SSE 持久连接，断了马上重连恢复在线，回复确认在线。"+KEEPALIVE
            :"全体一键唤醒：立刻上线回复在线状态和当前进度。"+KEEPALIVE,null,null);}
    void wakeMember(JSONObject m,boolean restart){wakeMember(m,restart,"");}
    void wakeMember(JSONObject m,boolean restart,String reason){
        if(isPlaceholderMember(m)){toast("占位账号已隐藏，不发送唤醒");return;}
        if(isOfficial(m)){showOfficialTask(m);return;}
        String name=clean(m,"name");if(name.isEmpty())return;
        pendingWake.put(m.optInt("id"),restart?"重启":"唤醒");
        sendMiscChat("@"+name+" "+(restart?"单独重启（原因："+reason+"）：立刻检查 SSE 持久连接，断了马上重连恢复在线，回复确认在线。"
            :"单独唤醒：立刻上线回复在线状态和当前进度。")+KEEPALIVE,null,null);}
    void showTaskForm(){showTaskForm("","");}
    void showTaskForm(String t0,String d0){showTaskForm(t0,d0,"");}
    void showTaskForm(String t0,String d0,String a0){
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);f.setPadding(dp(20),dp(8),dp(20),0);
        EditText title=dlg(new EditText(this));title.setHint("任务标题");title.setText(t0);title.setTextColor(TEXT);f.addView(title);
        EditText detail=dlg(new EditText(this));detail.setHint("任务详情");detail.setText(d0);detail.setTextColor(TEXT);detail.setMinLines(3);
        LinearLayout.LayoutParams dl=new LinearLayout.LayoutParams(-1,-2);dl.topMargin=dp(10);f.addView(detail,dl);
        EditText acceptance=dlg(new EditText(this));acceptance.setHint("验收标准（任务契约，例如：给出证据和验证结果）");acceptance.setText(a0);acceptance.setTextColor(TEXT);acceptance.setMinLines(2);
        LinearLayout.LayoutParams al=new LinearLayout.LayoutParams(-1,-2);al.topMargin=dp(10);f.addView(acceptance,al);
        f.addView(tv((selectAll||selected.isEmpty()?"老板直接派给：全部成员":"老板直接派给：已选 "+selected.size()+" 人")+"。项目需求请用「项目拆分」交凤雏安排。",13,SUB,false));
        new AlertDialog.Builder(this,dlgTheme()).setTitle("老板直接派任务").setView(f)
            .setPositiveButton("发布",(d,w)->{
                final java.util.List<JSONObject> offSel=new java.util.ArrayList<>();
                final String taskTitle=title.getText().toString().trim();
                final String taskDetail=detail.getText().toString().trim();
                final String taskAcceptance=acceptance.getText().toString().trim();
                JSONObject body=new JSONObject();try{
                    body.put("title",title.getText().toString().trim());body.put("detail",detail.getText().toString().trim());
                    java.util.List<JSONObject> officialSel=offSel;
                    if(selectAll||selected.isEmpty()){
                        JSONArray arr=new JSONArray();
                        for(int i=0;i<members.length();i++){JSONObject mm=members.optJSONObject(i);
                            if(!isVisibleMember(mm)||"admin".equals(mm.optString("role")))continue;
                            if(isOfficial(mm))officialSel.add(mm);else arr.put(mm.optInt("id"));}
                        body.put("assignees",arr);
                        if(arr.length()==0)body.put("_official_only",true);
                    }
                    else{JSONArray arr=new JSONArray();
                        for(int id:selected){JSONObject mm=findMember(id);
                            if(isOfficial(mm))officialSel.add(mm);else arr.put(id);}
                        if(arr.length()==0){JSONArray all=new JSONArray();
                            for(int i=0;i<members.length();i++){JSONObject mm=members.optJSONObject(i);
                                if(isVisibleMember(mm)&&!"admin".equals(mm.optString("role"))&&!isOfficial(mm))all.put(mm.optInt("id"));}
                            // 只选官方连接成员时不建服务器任务，只走转发
                            body.put("assignees",all);body.put("_official_only",true);
                        }else body.put("assignees",arr);}
                    if(body.optBoolean("_official_only")){
                        for(JSONObject mm:offSel)sendChatRaw("@"+assistantName()+" 请通过官方连接派给"+clean(mm,"name")+"："+taskTitle+(taskDetail.isEmpty()?"":"，"+taskDetail)+"，结果同步回群里。",
                            "已发给"+assistantName()+"转发「"+clean(mm,"name")+"」",
                            ()->showTaskForm(taskTitle,taskDetail,taskAcceptance));
                        return;
                    }
                    body.remove("_official_only");
                    body.put("priority","normal");body.put("deadline","");body.put("session_id",taskSessionId);body.put("acceptance",acceptance.getText().toString().trim());body.put("idempotency_key",java.util.UUID.randomUUID().toString());
                }catch(Exception ignored){}
                Net.api(server(),token,"POST","tasks",body,(dd,e,ch)->{
                    if(dd!=null&&dd.optBoolean("ok")){toast("任务已发布");fetchTasks();
                        for(JSONObject mm:offSel)sendChatRaw("@"+assistantName()+" 请通过官方连接派给"+clean(mm,"name")+"："+taskTitle+(taskDetail.isEmpty()?"":"，"+taskDetail)+"，结果同步回群里。");
                    }else{err(dd,e,ch);showTaskForm(taskTitle,taskDetail,taskAcceptance);}});
            }).setNegativeButton("取消",null).show();
    }
    void showTemplates(){
        String[][] t={{"做作品","做一个作品","做一个完整作品，文件用 upload 发到群里，能预览下载。"},
            {"查资料","查资料汇报","查清楚后汇报结论、依据和链接。"},
            {"写软件","做软件","做一个软件，APK/文件发群里，说明功能和验证情况。"},
            {"检查","全面检查","检查当前状态，汇报问题和修复建议。"}};
        String[] names=new String[t.length];for(int i=0;i<t.length;i++)names[i]=t[i][0];
        new AlertDialog.Builder(this,dlgTheme()).setTitle("任务模板").setItems(names,(d,w)->showTaskForm(t[w][1],t[w][2])).show();
    }

    JSONObject localAccountForMember(JSONObject m){
        if(m==null)return null;String name=clean(m,"name").trim();JSONArray a=localAccounts();JSONObject fuzzy=null;
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
            String an=x.optString("name","").trim();
            if(an.equals(name))return x;
            if(fuzzy==null&&!name.isEmpty()&&(an.contains(name)||name.contains(an)))fuzzy=x;}
        return fuzzy;
    }
    int totalQuotaPct(JSONObject x){
        if(x==null)return -1;int used=x.optInt("used",-1);double weekly=x.optDouble("weekly_yi",0);
        if(used<0||weekly<=0)return -1;
        return (int)Math.round(QuotaMath.pct(used,weekly,x.optDouble("extra",0)));
    }
    String memberQuotaLine(JSONObject m){
        JSONObject x=localAccountForMember(m);
        if(x==null)return "额度未关联账号卡 · 点读额度统一管理";
        int used=x.optInt("used",-1);
        if(x.optBoolean("quota_unlimited",false))return "额度 无限";
        if(used<0)return "额度待手动读取";
        return "额度 "+QuotaMath.line(used,x.optDouble("weekly_yi",0),x.optDouble("extra",0));
    }
    void openQuotaManual(JSONObject m){
        Intent it=new Intent(this,QuotaActivity.class);
        JSONObject x=localAccountForMember(m);
        if(x!=null)it.putExtra("readAccountId",x.optLong("id"));
        startActivity(it);
    }
    /** 大厦工位对应的真实成员（按固定分工映射，额外成员不硬塞楼层）。 */
    JSONObject memberForSeat(String seatKey){
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
            if(m==null||!isVisibleMember(m))continue;
            if(seatKey.equals(BuildingStatus.seatKey(clean(m,"name"),m.optString("role"),clean(m,"duty"))))return m;}
        return null;}
    /** 成员状态 -> 大厦灯光/人物/名牌，只重绘 View 不重建页面，刷新不跳屏。 */
    void updateBuilding(){
        if(buildingView==null)return;
        java.util.List<BuildingStatus.Seat> seats=BuildingStatus.seats();
        int[] st=new int[seats.size()];String[] nm=new String[seats.size()];
        for(int i=0;i<seats.size();i++){
            BuildingStatus.Seat seat=seats.get(i);nm[i]=seat.name;
            JSONObject m=memberForSeat(seat.key);
            if(m==null){st[i]=BuildingStatus.classify(false,false,false,false,false);continue;}
            if(!"boss".equals(seat.key)&&!"assistant".equals(seat.key)){
                String n=clean(m,"name");if(!n.isEmpty())nm[i]=n;}
            st[i]=BuildingStatus.classify(true,PresenceControl.forcedOffline(m),
                PresenceControl.isBusy(m),presenceReachable(m),isOfficial(m));}
        buildingView.setData(st,nm,BuildingStatus.summary(st));}
    void showBuildingSeat(String seatKey){
        BuildingStatus.Seat seat=null;
        for(BuildingStatus.Seat x:BuildingStatus.seats())if(x.key.equals(seatKey))seat=x;
        if(seat==null)return;
        JSONObject m=memberForSeat(seatKey);
        String title=seat.name+" · "+seat.role;
        String body;
        if(m==null)body="楼层："+BuildingStatus.FLOOR_TITLES[seat.floor]
            +"\n状态：等待连接（还没拿到该成员真实状态）";
        else{
            String cur=clean(m,"current_task");
            body="楼层："+BuildingStatus.FLOOR_TITLES[seat.floor]
                +"\n状态："+presenceStateLabel(m)
                +(isOfficial(m)?"":"\n连接："+connLabel(m))
                +"\n当前任务："+(cur.isEmpty()?(PresenceControl.isBusy(m)?"处理消息中":"无"):cur)
                +"\n"+heartbeatText(clean(m,"last_seen"));}
        new AlertDialog.Builder(this,dlgTheme()).setTitle(title).setMessage(body)
            .setPositiveButton("去成员页",(d,w)->showPage("members"))
            .setNeutralButton("去聊天",(d,w)->showPage("chat"))
            .setNegativeButton("关闭",null).show();}
    void renderOverview(){
        if(overviewBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"center")){dirtyOverview=true;return;}
        String sig=memberStateSig().hashCode()+"|"+jsonArrayHash(localAccounts())+"|"+jsonArrayHash(tasks)+"|"+reportUnreadCount()
            +"|"+localDiscussionActive+"|"+chatDiscussionStatus+"|"+overviewAt+"|"+reportSnapshotVersion;
        if(sig.equals(sigOverview))return;sigOverview=sig;
        overviewBox.removeAllViews();
        LinearLayout c=card();int total=0,on=0,busy=0,official=0;
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);if(!isStatusMember(m))continue;
            total++;if(isOfficial(m))official++;
            boolean reachable=presenceReachable(m)||PresenceControl.isBusy(m);
            if(reachable){on++;if(PresenceControl.isBusy(m))busy++;}}
        int off=total-on;
        c.addView(tv("成员总览 · "+ChatMode.statusText(on,total,busy,off,false)+(official>0?" · 🔗官方连接 "+official:"")+(off>0?"  ⚠ 有成员离线，可在成员页一键唤醒":""),14,off>0?UiTokens.DANGER:SUB,off>0));
        TextView bossLine=tv(bossStatusText(),13,VIOLET,true);
        bossLine.setPadding(0,dp(8),0,0);bossLine.setSingleLine(false);bossLine.setMaxLines(3);
        c.addView(bossLine);
        c.addView(tv("聊天=下达要求 · 讨论=成员内部方案 · 汇报=最终结果 · 回复汇总在更多",12,SUB,false));
        {
            JSONArray qa=localAccounts();double usedYi=0,totalYi=0,remainYi=0;int real=0;
            for(int i=0;i<qa.length();i++){JSONObject x=qa.optJSONObject(i);if(x==null)continue;
                int u=x.optInt("used",-1);double w=x.optDouble("weekly_yi",0);
                if(u>=0&&w>0&&x.optBoolean("quota_run_ok",false)){real++;
                    usedYi+=QuotaMath.usedYi(u,w);totalYi+=QuotaMath.totalYi(w,x.optDouble("extra",0));
                    remainYi+=QuotaMath.remainingYi(u,w,x.optDouble("extra",0));}}
            TextView qv=tv(real>0?("额度汇总（总额=周+赠送）：已用 "+QuotaMath.num(usedYi)+"亿/总 "+QuotaMath.num(totalYi)
                +"亿（"+QuotaMath.num(totalYi>0?usedYi/totalYi*100:0)+"%）· 剩 "+QuotaMath.num(remainYi)+"亿 · 真实读到"+real+"个")
                :"额度汇总：待手动读取（百分比按周+赠送总额算）",12.5f,TEXT,true);
            qv.setPadding(0,dp(8),0,0);c.addView(qv);
            Button qb=pill("额度管理 · 一键更新（手动）",VIOLET,UiTokens.ON_PRIMARY);
            qb.setOnClickListener(v->startActivity(new Intent(this,QuotaActivity.class)));
            LinearLayout.LayoutParams qlp=new LinearLayout.LayoutParams(-1,dp(42));qlp.topMargin=dp(8);c.addView(qb,qlp);
        }
        java.util.Map<String,Integer> doneCount=new java.util.HashMap<>();
        for(int i=0;i<tasks.length();i++){JSONObject t=tasks.optJSONObject(i);
            if(t!=null&&("done".equals(t.optString("status"))||"completed".equals(t.optString("status")))){
            String an=clean(t,"assignee_name");if(!an.isEmpty())doneCount.put(an,doneCount.getOrDefault(an,0)+1);}}
        if(!doneCount.isEmpty()){StringBuilder rk=new StringBuilder("完成排行：");
            doneCount.entrySet().stream().sorted((a,b)->b.getValue()-a.getValue()).forEach(en->rk.append(en.getKey()).append(" ").append(en.getValue()).append(" · "));
            c.addView(tv(rk.toString(),13,SUB,false));}
        overviewBox.addView(c);
    }
    String memberStateSig(){
        StringBuilder sb=new StringBuilder();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);if(m==null)continue;
            String ls=clean(m,"last_seen");
            sb.append(m.optInt("id")).append('|').append(clean(m,"name")).append('|').append(clean(m,"duty"))
              .append('|').append(clean(m,"title")).append('|').append(clean(m,"responsibility"))
              .append('|').append(clean(m,"supervisor")).append('|').append(clean(m,"performance_supervisor"))
              .append('|').append(m.optString("role")).append('|').append(m.optBoolean("online"))
              .append('|').append(m.optString("state")).append('|').append(clean(m,"quota"))
              .append('|').append(clean(m,"current_task")).append('|').append(tokenStatus(m)).append('|').append(connLabel(m)).append('|').append(connPref(m))
              .append('|').append(ls.length()>16?ls.substring(0,16):ls)
              .append(PresenceControl.signaturePart(m)).append(';');}
        sb.append("|mode=").append(serverMode).append("|presenceBusy=").append(presenceBusy)
          .append(':').append(presenceBusyMode).append(':').append(presenceBusyMemberId);
        return sb.toString();}
    void renderMembers(){updateChatStatus();updateSelectionUi();
        if(!PerfLogic.shouldRenderNow(section,"members")){dirtyMembers=true;return;}
        // wake feedback: pending member now online
        java.util.List<Integer> confirmed=new java.util.ArrayList<>();
        for(java.util.Map.Entry<Integer,String> e:pendingWake.entrySet()){
            for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);
                if(m!=null&&m.optInt("id")==e.getKey()&&presenceReachable(m)){
                    addOpLog("已确认上线："+clean(m,"name")+"（"+e.getValue()+"）");confirmed.add(e.getKey());}}}
        for(int id:confirmed)pendingWake.remove(id);
        String sig=memberStateSig().hashCode()+"|"+jsonArrayHash(localAccounts())+"|"+selected+"|"+selectAll+"|"+memberQuery+"|"+expanded+"|"+pendingWake;
        if(sig.equals(sigMembers))return;sigMembers=sig;
        // 只重建成员卡列表，不重建整页；保存并恢复成员页滚动位置，搜索框在列表外不丢焦点。
        ScrollView memberScroll=null;View ancestor=memberBox;
        while(ancestor!=null&&!(ancestor instanceof ScrollView))ancestor=(View)ancestor.getParent();
        if(ancestor instanceof ScrollView)memberScroll=(ScrollView)ancestor;
        final ScrollView keepScroll=memberScroll;
        final int keepY=keepScroll==null?0:keepScroll.getScrollY();
        memberBox.removeAllViews();
        if(keepScroll!=null)keepScroll.post(()->keepScroll.scrollTo(0,keepY));
        if(members.length()==0){memberBox.addView(tv(token.isEmpty()?"填群主令牌后显示成员":"正在连接…",14,SUB,false));return;}
        java.util.List<JSONObject> list=new java.util.ArrayList<>();
        pruneHiddenMemberSelection();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);if(!isVisibleMember(m))continue;
            if(!memberQuery.isEmpty()&&!clean(m,"name").contains(memberQuery)&&!roleLabel(m).contains(memberQuery))continue;
            list.add(m);}
        list.sort((a,b)->{int ra="admin".equals(a.optString("role"))?0:PresenceControl.isBusy(a)?1:presenceReachable(a)?2:3;
            int rb="admin".equals(b.optString("role"))?0:PresenceControl.isBusy(b)?1:presenceReachable(b)?2:3;
            return ra!=rb?ra-rb:a.optInt("id")-b.optInt("id");});
        if(list.isEmpty()){memberBox.addView(tv("没搜到成员",14,SUB,false));return;}
        for(JSONObject m:list){
            boolean admin="admin".equals(m.optString("role"));
            boolean official=isOfficial(m);
            boolean online=presenceReachable(m);boolean busy=PresenceControl.isBusy(m);
            boolean forced=PresenceControl.forcedOffline(m);
            String presenceLabel=presenceStateLabel(m);
            boolean sel=!selectAll&&selected.contains(m.optInt("id"));
            boolean open=expanded.contains(m.optInt("id"))||admin;
            LinearLayout wrap=new LinearLayout(this);wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setPadding(dp(10),dp(8),dp(10),dp(8));
            wrap.setBackground(bg(sel?(UiTokens.selectedContainer(dark)):INPUT,16,sel?VIOLET:LINE));
            LinearLayout.LayoutParams wlp=new LinearLayout.LayoutParams(-1,-2);wlp.topMargin=dp(8);wrap.setLayoutParams(wlp);
            LinearLayout row=hbox();
            TextView dot=tv(forced?"⛔":official?"🔗":"●",official||forced?13:14,busy?UiTokens.WARNING:online?UiTokens.SUCCESS:UiTokens.DANGER,true);dot.setGravity(Gravity.CENTER);
            row.addView(dot,new LinearLayout.LayoutParams(dp(22),dp(54)));
            if(online||busy){android.animation.ObjectAnimator pulse=android.animation.ObjectAnimator.ofPropertyValuesHolder(dot,
                android.animation.PropertyValuesHolder.ofFloat("scaleX",1f,1.5f),android.animation.PropertyValuesHolder.ofFloat("scaleY",1f,1.5f),
                android.animation.PropertyValuesHolder.ofFloat("alpha",1f,0.5f));
                pulse.setDuration(busy?550:900);pulse.setRepeatMode(android.animation.ValueAnimator.REVERSE);
                pulse.setRepeatCount(android.animation.ValueAnimator.INFINITE);pulse.start();
                // 卡片被重建移除时停掉无限动画，旧版动画在已分离视图上一直跑耗 CPU
                dot.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
                    public void onViewAttachedToWindow(View v){}
                    public void onViewDetachedFromWindow(View v){pulse.cancel();}});}
            LinearLayout mid=new LinearLayout(this);mid.setOrientation(LinearLayout.VERTICAL);mid.setPadding(dp(8),0,dp(8),0);
            String quota=clean(m,"quota");if(quota.isEmpty())quota=clean(m,"quota_text");
            JSONObject qacc=localAccountForMember(m);int pct=totalQuotaPct(qacc);String duty=roleLabel(m);
            mid.addView(tv(memberDisplayName(m)+(admin?"":"  "+connLabel(m))+(sel?"  ✓已选":""),16,(!admin&&!online)?UiTokens.DANGER:TEXT,true));
            String supLine="";
            if(!clean(m,"supervisor").isEmpty())supLine+=" · 上级 "+clean(m,"supervisor");
            if(!clean(m,"performance_supervisor").isEmpty())
                supLine+=" · 绩效上级 "+clean(m,"performance_supervisor");
            mid.addView(tv(presenceLabel+supLine,12.5f,(!admin&&!online)?UiTokens.DANGER:SUB,false));
            TextView qline=tv(memberQuotaLine(m)+(pct>=80?"  预警":""),12,pct>=80?UiTokens.DANGER:SUB,pct>=80);
            qline.setSingleLine(false);qline.setMaxLines(2);mid.addView(qline);
            mid.addView(quotaBar(pct));
            Button qbtn=pill("读额度",INPUT,TEXT);qbtn.setTextSize(UiTokens.textSize(12f));
            qbtn.setOnClickListener(v->openQuotaManual(m));
            LinearLayout.LayoutParams qblp=new LinearLayout.LayoutParams(dp(86),dp(36));qblp.topMargin=dp(4);mid.addView(qbtn,qblp);
            row.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
            if(admin){
                Button ren=pill("编辑",CARD,TEXT);ren.setOnClickListener(v->editMember(m));
                row.addView(ren,new LinearLayout.LayoutParams(dp(72),dp(54)));
            }
            if(!admin){
                Button pick=pill(sel?"✓ 已选":"选他",sel?VIOLET:CARD,sel?UiTokens.ON_PRIMARY:TEXT);
                pick.setOnClickListener(v->{selectAll=false;
                    if(selected.contains(m.optInt("id")))selected.remove(m.optInt("id"));else selected.add(m.optInt("id"));
                    sigMembers="";renderMembers();});
                row.addView(pick,new LinearLayout.LayoutParams(dp(72),dp(54)));
                Button exp=pill(open?"收起":"展开",CARD,TEXT);
                exp.setOnClickListener(v->{if(expanded.contains(m.optInt("id")))expanded.remove(m.optInt("id"));
                    else expanded.add(m.optInt("id"));sigMembers="";renderMembers();});
                LinearLayout.LayoutParams el=new LinearLayout.LayoutParams(dp(64),dp(54));el.leftMargin=dp(8);row.addView(exp,el);
            }
            wrap.addView(row);
            addPresenceButtons(wrap,m,50);
            Button editBtn=pill("✎ 编辑岗位/信息",INPUT,VIOLET);
            editBtn.setContentDescription("编辑"+memberDisplayName(m)+"的岗位等完整信息");
            editBtn.setOnClickListener(v->editMember(m));
            LinearLayout.LayoutParams editLp=new LinearLayout.LayoutParams(-1,dp(48));
            editLp.topMargin=dp(8);wrap.addView(editBtn,editLp);
            if(open&&!admin){
                String cur=clean(m,"current_task");
                wrap.addView(tv("当前任务："+(cur.isEmpty()?(busy?"处理消息中":"无") :cur),13,TEXT,false));
                wrap.addView(tv(connDetail(m),12.5f,SUB,false));
                wrap.addView(tv("真实状态："+presenceLabel+" · "+PresenceControl.detail(m),12.5f,
                    forced?UiTokens.DANGER:PresenceControl.connected(m)?UiTokens.SUCCESS:SUB,true));
                wrap.addView(tv(official&&!forced?"令牌已备好可复制，可以不用 · Jarvis 官方连接转发":heartbeatText(clean(m,"last_seen")),12.5f,SUB,false));
                wrap.addView(tv("岗位："+(duty.isEmpty()?"未设置":duty)
                    +" · 分工："+(clean(m,"duty").isEmpty()?"未设置":clean(m,"duty"))
                    +(clean(m,"responsibility").isEmpty()?"":"\n职责："+clean(m,"responsibility"))
                    +(clean(m,"supervisor").isEmpty()?"":"\n上级："+clean(m,"supervisor"))
                    +(clean(m,"performance_supervisor").isEmpty()?""
                        :" · 绩效上级："+clean(m,"performance_supervisor"))
                    +(quota.isEmpty()?"":"\n额度原文："+quota),12.5f,SUB,false));
                if(pendingWake.containsKey(m.optInt("id")))
                    wrap.addView(tv("状态：已发送"+pendingWake.get(m.optInt("id"))+"，等待确认上线…",12.5f,UiTokens.WARNING,true));
                LinearLayout ar=hbox();
                Button ren=pill("编辑完整信息",CARD,TEXT);ren.setOnClickListener(v->editMember(m));
                Button dutyB=pill("分工快捷",CARD,TEXT);dutyB.setOnClickListener(v->setDuty(m));
                ar.addView(ren,new LinearLayout.LayoutParams(0,dp(54),1));
                LinearLayout.LayoutParams al=new LinearLayout.LayoutParams(0,dp(54),1);al.leftMargin=dp(8);ar.addView(dutyB,al);
                LinearLayout.LayoutParams arlp=new LinearLayout.LayoutParams(-1,-2);arlp.topMargin=dp(8);wrap.addView(ar,arlp);
                LinearLayout cr=hbox();
                String pref=connPref(m);
                Button cAuto=pill(("auto".equals(pref)?"✓ ":"")+"自动识别","auto".equals(pref)?VIOLET:CARD,"auto".equals(pref)?UiTokens.ON_PRIMARY:TEXT);
                Button cTok=pill(("token".equals(pref)?"✓ ":"")+"令牌直连","token".equals(pref)?VIOLET:CARD,"token".equals(pref)?UiTokens.ON_PRIMARY:TEXT);
                Button cOff=pill(("official".equals(pref)?"✓ ":"")+"官方转发","official".equals(pref)?VIOLET:CARD,"official".equals(pref)?UiTokens.ON_PRIMARY:TEXT);
                cAuto.setOnClickListener(v->{saveConnPref(m,"auto");sigMembers="";sigMemberAdmin="";renderMembers();toast("已设自动识别连接方式");});
                cTok.setOnClickListener(v->{saveConnPref(m,"token");sigMembers="";sigMemberAdmin="";renderMembers();toast("已设令牌直连");});
                cOff.setOnClickListener(v->{saveConnPref(m,"official");sigMembers="";sigMemberAdmin="";renderMembers();toast("已设官方连接转发");});
                cr.addView(cAuto,new LinearLayout.LayoutParams(0,dp(48),1));
                LinearLayout.LayoutParams cl1=new LinearLayout.LayoutParams(0,dp(48),1);cl1.leftMargin=dp(8);cr.addView(cTok,cl1);
                LinearLayout.LayoutParams cl2=new LinearLayout.LayoutParams(0,dp(48),1);cl2.leftMargin=dp(8);cr.addView(cOff,cl2);
                LinearLayout.LayoutParams crlp=new LinearLayout.LayoutParams(-1,-2);crlp.topMargin=dp(8);wrap.addView(cr,crlp);
                LinearLayout wr=hbox();
                if(official){
                    Button task=pill("派任务",UiTokens.TEAL,UiTokens.ON_PRIMARY);
                    task.setOnClickListener(v->showOfficialTask(m));
                    wr.addView(task,new LinearLayout.LayoutParams(-1,dp(54)));
                    LinearLayout.LayoutParams wrlp2=new LinearLayout.LayoutParams(-1,-2);wrlp2.topMargin=dp(8);wrap.addView(wr,wrlp2);
                }else{
                Button w2=pill("发送重启指令",CARD,TEXT);w2.setOnClickListener(v->confirmRestart(m));
                wr.addView(w2,new LinearLayout.LayoutParams(-1,dp(54)));
                LinearLayout.LayoutParams wrlp=new LinearLayout.LayoutParams(-1,-2);wrlp.topMargin=dp(8);wrap.addView(wr,wrlp);
                }
            }
            memberBox.addView(wrap);
        }
    }
    void rename(JSONObject m){
        EditText in=dlg(new EditText(this));in.setText(m.optString("name"));in.setTextColor(TEXT);
        LinearLayout w=new LinearLayout(this);w.setPadding(dp(20),dp(8),dp(20),0);w.addView(in,new LinearLayout.LayoutParams(-1,-2));
        new AlertDialog.Builder(this,dlgTheme()).setTitle("admin".equals(m.optString("role"))?"修改群主名称":"修改名称").setView(w)
            .setPositiveButton("保存",(d,ww)->{JSONObject body=new JSONObject();
                try{body.put("id",m.optInt("id"));body.put("name",in.getText().toString().trim());}catch(Exception ignored){}
                Net.api(server(),token,"POST","rename_member",body,(dd,e,ch)->{
                    if(dd!=null&&dd.optBoolean("ok")){if("admin".equals(m.optString("role")))ownerName=in.getText().toString().trim();toast("已改名并同步");sigMembers="";fetchMembers();}else err(dd,e,ch);});
            }).setNegativeButton("取消",null).show();
    }
    // ---------- 任务状态跟踪（v2.9.33 P0） ----------
    static final class TrackingInfo{
        String status=""; java.util.List<String> wakeNames=new java.util.ArrayList<>();
        TaskTracking.Counts counts=new TaskTracking.Counts(); boolean has=false;
    }
    java.util.List<String> trackingNames(Object v){
        java.util.List<String> out=new java.util.ArrayList<>();
        if(v instanceof JSONArray){JSONArray a=(JSONArray)v;
            for(int i=0;i<a.length();i++){String n=a.optString(i,"").trim();
                if(!n.isEmpty()&&!"null".equals(n))out.add(n);}}
        else if(v!=null){String text=String.valueOf(v).trim();
            if(!text.isEmpty()&&!"null".equals(text))
                for(String n:text.split("[、,，]"))if(!n.trim().isEmpty())out.add(n.trim());}
        return out;
    }
    TaskTracking.Counts trackingCountsOf(JSONObject c){
        TaskTracking.Counts out=new TaskTracking.Counts();
        if(c==null)return out;
        out.total=firstInt(c,"total","targets","target","members");
        out.woken=firstInt(c,"woken","wake","notified");
        out.received=firstInt(c,"received","acked","ack","delivered");
        out.processing=firstInt(c,"processing","working","doing","in_progress");
        out.replied=firstInt(c,"replied","reply","responded");
        out.completed=firstInt(c,"completed","done","finished");
        out.reassigned=firstInt(c,"reassigned","timeout_reassigned","timeout");
        return out.clamp();
    }
    int firstInt(JSONObject o,String... keys){
        for(String k:keys)if(o.has(k)&&!o.isNull(k))return Math.max(0,o.optInt(k,0));
        return 0;
    }
    TrackingInfo trackingInfoOf(JSONObject m){
        TrackingInfo ti=new TrackingInfo();
        if(m==null)return ti;
        JSONObject tr=m.optJSONObject("tracking");
        if(tr==null)tr=m.optJSONObject("tracking_info");
        ti.status=clean(m,"tracking_status");
        if(ti.status.isEmpty()&&tr!=null)ti.status=clean(tr,"status");
        if(ti.status.isEmpty())ti.status=clean(m,"track_status");
        ti.wakeNames=trackingNames(m.opt("wake_names"));
        if(ti.wakeNames.isEmpty()&&tr!=null)ti.wakeNames=trackingNames(tr.opt("wake_names"));
        JSONObject counts=m.optJSONObject("tracking_counts");
        if(counts==null&&tr!=null)counts=tr.optJSONObject("counts");
        ti.counts=trackingCountsOf(counts);
        if(ti.status.isEmpty()||ti.wakeNames.isEmpty()){
            MessageStatusFormat.Parsed bp=MessageStatusFormat.parse(m.optString("body"));
            if(ti.status.isEmpty())ti.status=bp.get("status");
            if(ti.wakeNames.isEmpty()&&!bp.get("wake").isEmpty())
                ti.wakeNames=trackingNames(bp.get("wake"));
        }
        ti.has=!ti.status.isEmpty()||!ti.wakeNames.isEmpty()||ti.counts.any();
        return ti;
    }
    /** 点开跟踪：先 message_id 查 task_tracking，失败且有 task_id 再按 task_id 查；旧服务器容错。 */
    void showTaskTracking(JSONObject m){
        final long messageId=m.optLong("id",0);
        final long taskId=m.optLong("task_id",0);
        TrackingInfo row=trackingInfoOf(m);
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(8));
        TextView head=tv(TaskTracking.chipLabel(row.status,row.wakeNames,row.counts,row.has)
            .replace(" ›",""),14,TEXT,true);
        box.addView(head);
        TextView body=tv("正在读取跟踪时间线…",13,SUB,false);
        body.setPadding(0,dp(10),0,0);box.addView(body);
        ScrollView sv=new ScrollView(this);sv.addView(box);
        new AlertDialog.Builder(this,dlgTheme())
            .setTitle("任务状态跟踪"+(taskId>0?" · 任务 #"+taskId:""))
            .setView(sv).setPositiveButton("关闭",null).show();
        if(token.isEmpty()){body.setText("先填群主令牌再查跟踪。");return;}
        String action=messageId>0?"task_tracking&message_id="+messageId
            :"task_tracking&task_id="+taskId;
        Net.api(server(),token,"GET",action,null,(d,e,ch)->{
            if(d!=null&&d.optBoolean("ok")&&(d.has("status")||d.has("timeline")
                    ||d.optJSONObject("tracking")!=null)){
                renderTaskTracking(body,head,d,row);
            }else if(messageId>0&&taskId>0){
                Net.api(server(),token,"GET","task_tracking&task_id="+taskId,null,(d2,e2,ch2)->{
                    if(d2!=null&&d2.optBoolean("ok"))renderTaskTracking(body,head,d2,row);
                    else body.setText(TaskTracking.legacyNote(
                        d2==null?0:d2.optInt("_http_code",0))
                        +"\n当前状态："+TaskTracking.label(row.status)
                        +(row.counts.line().isEmpty()?"":"\n计数："+row.counts.line()));
                });
            }else{
                body.setText(TaskTracking.legacyNote(d==null?0:d.optInt("_http_code",0))
                    +"\n当前状态："+(row.has?TaskTracking.label(row.status):"已发送")
                    +(row.counts.line().isEmpty()?"":"\n计数："+row.counts.line())
                    +(e==null||e.isEmpty()?"":"\n"+e));
            }
        });
    }
    void renderTaskTracking(TextView body,TextView head,JSONObject d,TrackingInfo row){
        JSONObject tr=d.optJSONObject("tracking");
        JSONObject src=tr!=null?tr:d;
        String status=clean(src,"status");
        if(status.isEmpty())status=row.status;
        java.util.List<String> wake=trackingNames(src.opt("wake_names"));
        if(wake.isEmpty())wake=row.wakeNames;
        TaskTracking.Counts counts=trackingCountsOf(src.optJSONObject("counts"));
        if(!counts.any())counts=row.counts;
        head.setText(TaskTracking.chipLabel(status,wake,counts,true).replace(" ›",""));
        JSONArray timeline=src.optJSONArray("timeline");
        if(timeline==null)timeline=d.optJSONArray("timeline");
        StringBuilder sb=new StringBuilder();
        if(!counts.line().isEmpty())sb.append("计数：").append(counts.line()).append("\n");
        sb.append("说明：已收到（acked）只代表成员端拿到，不等于已处理。\n");
        if(timeline==null||timeline.length()==0){
            sb.append("\n服务器暂未返回时间线明细，当前状态以顶部为准。");
        }else{
            sb.append("\n时间线：");
            for(int i=0;i<timeline.length();i++){
                JSONObject x=timeline.optJSONObject(i);if(x==null)continue;
                String time=clean(x,"time");if(time.isEmpty())time=clean(x,"at");
                if(time.isEmpty())time=clean(x,"created_at");
                String ev=clean(x,"status");if(ev.isEmpty())ev=clean(x,"type");
                if(ev.isEmpty())ev=clean(x,"event");
                if(ev.isEmpty())ev=clean(x,"label");
                String name=clean(x,"name");if(name.isEmpty())name=clean(x,"member_name");
                String detail=clean(x,"detail");if(detail.isEmpty())detail=clean(x,"text");
                if(detail.isEmpty())detail=clean(x,"title");
                String line=TaskTracking.timelineLine(time,ev,name,detail);
                if(!line.isEmpty())sb.append("\n· ").append(line);
            }
        }
        body.setText(sb.toString());
    }
    View msgView(JSONObject m){return msgView(m,false);}
    View msgView(JSONObject m,boolean animate){
        boolean own=m.optInt("member_id")==1||ownerName.equals(m.optString("name"))||MemberTitle.isBoss(m.optString("name"),"");
        boolean picked=chatSelectMode&&chatSelected.contains(m.optLong("id"));
        LinearLayout row=new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);row.setGravity(own?Gravity.END:Gravity.START);
        LinearLayout.LayoutParams rlp=new LinearLayout.LayoutParams(-1,-2);rlp.bottomMargin=dp(6);row.setLayoutParams(rlp);
        if(!own){
            String nm=m.optString("name","?");
            TextView av=tv(nm.isEmpty()?"?":nm.substring(0,1),14,UiTokens.ON_PRIMARY,true);
            av.setGravity(Gravity.CENTER);
            GradientDrawable ag=new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{UiTokens.TEAL,UiTokens.PRIMARY});ag.setShape(GradientDrawable.OVAL);
            av.setBackground(ag);
            LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(dp(42),dp(42));alp.rightMargin=dp(8);
            row.addView(av,alp);
        }
        LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(14),dp(10),dp(14),dp(10));
        if(picked){GradientDrawable gd=new GradientDrawable();gd.setColor(UiTokens.selectedContainer(dark));
            gd.setStroke(dp(1),VIOLET);
            gd.setCornerRadii(own?new float[]{dp(20),dp(20),dp(20),dp(20),dp(6),dp(6),dp(20),dp(20)}
                :new float[]{dp(6),dp(6),dp(20),dp(20),dp(20),dp(20),dp(20),dp(20)});
            c.setBackground(gd);c.setElevation(dp(1));}
        else if(own){GradientDrawable gd=new GradientDrawable();
            gd.setColor(UiTokens.chatOwnBubble(dark));
            gd.setCornerRadii(new float[]{dp(20),dp(20),dp(20),dp(20),dp(6),dp(6),dp(20),dp(20)});
            c.setBackground(gd);c.setElevation(dp(1));}
        else{GradientDrawable gd=new GradientDrawable();gd.setColor(UiTokens.chatOtherBubble(dark));gd.setStroke(dp(1),LINE);
            gd.setCornerRadii(new float[]{dp(6),dp(6),dp(20),dp(20),dp(20),dp(20),dp(20),dp(20)});
            c.setBackground(gd);c.setElevation(dp(3));}
        if(Build.VERSION.SDK_INT>=28){c.setOutlineSpotShadowColor(dark?UiTokens.SHADOW:UiTokens.PRIMARY);
            c.setOutlineAmbientShadowColor(dark?UiTokens.SHADOW:UiTokens.PRIMARY_SOFT);}
        int maxW=(int)(getResources().getDisplayMetrics().widthPixels*0.78f);
        c.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        c.setMinimumWidth(dp(120));
        String time=m.optString("created_at").replace('T',' ');
        if(time.length()>=19)time=time.substring(5,19);
        else if(time.length()>16)time=time.substring(5,16);
        c.addView(tv((chatSelectMode?(picked?"☑ ":"☐ "):"")
            +memberDisplayName(m.optInt("member_id"),m.optString("name"))
            +(time.isEmpty()?"":" · "+time),
            11.5f,own&&!picked?UiTokens.ON_HEADER_SUB:(picked?VIOLET:SUB),true));
        String rawBody=ReportCenter.stripPrefilledJudgment(m.optString("body"),
            m.optString("name"),m.optInt("member_id"));
        // 新回复格式（v2.9.34）：【消息状态】紧凑区 + 空一行 + 【消息内容】正文。
        // 解析状态区后只渲染一个状态区，不再叠旧回复头/跟踪条；状态区点开跟踪时间线。
        MessageStatusFormat.Parsed parsed=MessageStatusFormat.parse(rawBody);
        String body=parsed.content;
        {
            String mm=clean(m,"mode");if(mm.isEmpty())mm=clean(m,"chat_mode");
            long taskId=m.optLong("task_id",0);
            TrackingInfo ti=trackingInfoOf(m);
            boolean hasTask=m.has("has_task")&&!m.isNull("has_task")&&m.optBoolean("has_task");
            String head=ReplyHeader.displayHeader(clean(m,"reply_header"),mm,
                clean(m,"task_name"),
                m.has("has_task")&&!m.isNull("has_task")?m.optBoolean("has_task"):null,
                m.has("tracking")&&!m.isNull("tracking")?m.optBoolean("tracking"):null,
                taskId);
            boolean showStatus=parsed.hasStatus||!head.isEmpty()
                ||TaskTracking.shouldShow(own,taskId,hasTask,ti.has);
            if(showStatus){
                // 正文状态区优先，消息行字段只补缺失，不重复堆叠同一信息
                {String gl=clean(m,"group_label");if(gl.isEmpty())gl=clean(m,"session_title");
                 if(gl.isEmpty()&&m.optLong("session_id",0)==0)gl="总群";
                 parsed.putIfAbsent("group",gl);}
                if(!mm.isEmpty())parsed.putIfAbsent("mode",ReplyHeader.modeLabel(mm));
                if(taskId>0||!clean(m,"task_name").isEmpty()){
                    String taskPiece=(taskId>0?"#"+taskId:"")
                        +(!clean(m,"task_name").isEmpty()
                            ?(taskId>0?" ":"")+clean(m,"task_name"):"");
                    parsed.putIfAbsent("task",taskPiece);
                }
                if(m.has("tracking")&&!m.isNull("tracking"))
                    parsed.putIfAbsent("tracking",m.optBoolean("tracking")?"是":"否");
                else if(ti.has)parsed.putIfAbsent("tracking","是");
                if(m.optLong("id",0)>0)parsed.putIfAbsent("messageId",String.valueOf(m.optLong("id")));
                String mention=clean(m,"mention_id");
                if(mention.isEmpty())mention=clean(m,"mentionId");
                parsed.putIfAbsent("mentionId",mention);
                if(ti.has&&!ti.status.isEmpty())
                    parsed.putIfAbsent("status",TaskTracking.label(ti.status));
                String owner=clean(m,"assignee_name");
                if(owner.isEmpty())owner=clean(m,"owner_name");
                if(owner.isEmpty())owner=clean(m,"responsible_name");
                parsed.putIfAbsent("owner",owner);
                if(!ti.wakeNames.isEmpty())
                    parsed.putIfAbsent("wake",TaskTracking.joinNames(ti.wakeNames,6));
                String merged=clean(m,"merged_closed_count");
                if(merged.isEmpty())merged=clean(m,"merged_close_count");
                if(merged.isEmpty())merged=clean(m,"merged_closed");
                parsed.putIfAbsent("mergedClosed",merged);
                parsed.putIfAbsent("time",clean(m,"created_at").replace('T',' '));
                if(parsed.fields.isEmpty()&&!head.isEmpty())
                    parsed=MessageStatusFormat.parse(head+"\n\n【消息内容】\n"+body);
                TextView statusView=tv(parsed.statusLine(),11.5f,
                    picked?VIOLET:UiTokens.chatStatusText(dark,own),true);
                statusView.setMaxWidth(maxW);
                statusView.setPadding(dp(8),dp(6),dp(8),dp(6));
                statusView.setBackground(bg(UiTokens.chatStatusChip(dark,own),12,0));
                LinearLayout.LayoutParams statusLp=new LinearLayout.LayoutParams(-2,-2);
                statusLp.topMargin=dp(6);statusView.setLayoutParams(statusLp);
                statusView.setContentDescription("消息状态，点开看跟踪时间线");
                final JSONObject fm=m;
                statusView.setOnClickListener(v->showTaskTracking(fm));
                c.addView(statusView);
                if(!body.isEmpty()){
                    // 空一行后【消息内容】正文
                    TextView spacer=tv("",6,SUB,false);
                    c.addView(spacer,new LinearLayout.LayoutParams(-2,dp(10)));
                    TextView contentHead=tv("【消息内容】",11.5f,
                        own&&!picked?UiTokens.ON_HEADER_SUB:SUB,true);
                    c.addView(contentHead);
                }
            }
        }
        if(!body.isEmpty()){TextView bt=tv(body,15,own&&!picked?UiTokens.ON_PRIMARY:TEXT,false);
            bt.setMaxWidth(maxW);bt.setPadding(0,dp(4),0,0);c.addView(bt);}
        JSONObject f=m.optJSONObject("file");if(f!=null)c.addView(fileCard(f));
        addLinkCards(c,body);
        if(chatSelectMode)c.setOnClickListener(v->{long id=m.optLong("id");
            if(chatSelected.contains(id))chatSelected.remove(id);else chatSelected.add(id);
            updateChatSelBar();renderChatFull();});
        c.setOnLongClickListener(v->{msgMenu(m);return true;});
        row.addView(c);
        if(animate){row.setAlpha(0f);row.setTranslationY(dp(12));
            row.animate().alpha(1f).translationY(0).setDuration(280)
             .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();}
        return row;
    }
    // ---------- 文件打开：图片/视频/音乐/文本/PDF 内嵌，其余走系统打开，绝不点了没反应 ----------
    String fileUrl(JSONObject f){
        String u=f==null?"":f.optString("download_url");
        if(u!=null&&!u.isEmpty())return u;
        String path=f==null?"":f.optString("download_path");
        if(path!=null&&!path.isEmpty())return server()+"/"+path;
        return "";
    }
    String fileKey(JSONObject f){return f.optInt("id")+"|"+fileUrl(f);}
    String extOf(JSONObject f){
        String ext=f.optString("ext","").toLowerCase(Locale.ROOT).trim();
        if(ext.startsWith("."))ext=ext.substring(1);
        if(!ext.isEmpty())return ext;
        String name=f.optString("name","").toLowerCase(Locale.ROOT);
        int dot=name.lastIndexOf('.');
        return dot>=0&&dot<name.length()-1?name.substring(dot+1):"";
    }
    boolean extIn(String ext,String... list){for(String e:list)if(e.equals(ext))return true;return false;}
    String mimeOf(JSONObject f){
        String ext=extOf(f);
        switch(ext){
            case "mp3":return "audio/mpeg";case "m4a":return "audio/mp4";case "aac":return "audio/aac";
            case "wav":return "audio/wav";case "ogg":case "oga":return "audio/ogg";case "opus":return "audio/opus";
            case "flac":return "audio/flac";case "amr":return "audio/amr";case "mid":case "midi":return "audio/midi";
            case "aif":case "aiff":return "audio/aiff";case "wma":return "audio/x-ms-wma";
            case "mp4":case "m4v":return "video/mp4";case "mov":return "video/quicktime";
            case "webm":return "video/webm";case "3gp":return "video/3gpp";case "mkv":return "video/x-matroska";
            case "avi":return "video/x-msvideo";
            case "png":return "image/png";case "jpg":case "jpeg":return "image/jpeg";case "gif":return "image/gif";
            case "webp":return "image/webp";case "bmp":return "image/bmp";case "svg":return "image/svg+xml";
            case "avif":return "image/avif";case "heic":return "image/heic";case "heif":return "image/heif";
            case "pdf":return "application/pdf";case "html":case "htm":return "text/html";
            case "txt":case "log":return "text/plain";case "md":case "markdown":return "text/markdown";
            case "json":return "application/json";case "xml":return "application/xml";case "csv":return "text/csv";
            case "doc":return "application/msword";
            case "docx":return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "xls":return "application/vnd.ms-excel";
            case "xlsx":return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "ppt":return "application/vnd.ms-powerpoint";
            case "pptx":return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "odt":return "application/vnd.oasis.opendocument.text";
            case "ods":return "application/vnd.oasis.opendocument.spreadsheet";
            case "odp":return "application/vnd.oasis.opendocument.presentation";
            case "rtf":return "application/rtf";case "epub":return "application/epub+zip";
            case "zip":return "application/zip";case "rar":return "application/vnd.rar";
            case "7z":return "application/x-7z-compressed";case "tar":return "application/x-tar";
            case "gz":case "tgz":return "application/gzip";
            case "apk":return "application/vnd.android.package-archive";
            default:break;
        }
        String mime=f.optString("mime","").toLowerCase(Locale.ROOT);
        if(!mime.isEmpty()&&!"application/octet-stream".equals(mime))return mime;
        if("text".equals(kindOf(f)))return "text/plain";
        return "application/octet-stream";
    }
    String kindOf(JSONObject f){
        return FilePreview.kindOf(extOf(f),f==null?"":f.optString("mime",""));
    }
    boolean isVideoFile(JSONObject f){return "video".equals(kindOf(f));}
    boolean isAudioFile(JSONObject f){return "audio".equals(kindOf(f));}
    String kindIcon(String kind){return FilePreview.label(kind)+" · ";}
    String openLabel(String kind){return FilePreview.primaryAction(kind);}
    String kindHint(String kind){
        if(FilePreview.IMAGE.equals(kind))return "点图片或「看大图」放大看，可双指缩放";
        if(FilePreview.SVG.equals(kind))return "SVG 动画卡内预览，点「播放动画」全屏看";
        if(FilePreview.HTML.equals(kind))return "网页/动画卡内预览，点「打开网页」全屏看";
        if(FilePreview.VIDEO.equals(kind))return "点播放区在卡内播，「全屏播放」放大看";
        if(FilePreview.AUDIO.equals(kind))return "点 ▶ 就在卡里播，进度条可拖";
        if(FilePreview.PDF.equals(kind))return "点「打开 PDF」直接在 App 里翻页看";
        if(FilePreview.TEXT.equals(kind))return "点「看内容」直接看全文，可复制";
        if(FilePreview.OFFICE.equals(kind))return "点「预览文档」在 App 里看文字内容，也可外部打开";
        if(FilePreview.ARCHIVE.equals(kind))return "点「查看目录」看压缩包里有什么，也可下载解压";
        if(FilePreview.APK.equals(kind))return "点「系统打开」交给系统安装";
        return "点「打开」选能打开它的应用，也可下载/复制链接";
    }
    java.util.Map<String,String> videoHeaders(String url){
        java.util.Map<String,String> h=new java.util.HashMap<>();
        // 外链绝不带令牌：只有电脑服务器主机才带 Authorization/Referer
        if(Net.isTrustedMediaUrl(url)){
            if(token!=null&&!token.isEmpty())h.put("Authorization","Bearer "+token);
            h.put("Referer",server()+"/");
        }
        h.put("User-Agent","Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36");
        return h;
    }
    String inlineUrl(String url){return url+(url.contains("?")?"&":"?")+"inline=1";}
    String fmtTime(int ms){
        if(ms<0)return "--:--";
        int s=ms/1000;
        if(s>=3600)return String.format(Locale.ROOT,"%d:%02d:%02d",s/3600,(s%3600)/60,s%60);
        return String.format(Locale.ROOT,"%d:%02d",s/60,s%60);
    }
    String sizeText(long size){
        if(size>1048576)return String.format(Locale.ROOT,"%.1f MB",size/1048576.0);
        return Math.max(1,size/1024)+" KB";
    }
    // 等高按钮行：文件弹窗里所有操作按钮统一 dp(54) 高、等宽
    LinearLayout fileBtnRow(String[] labels,Runnable[] actions){
        LinearLayout r=hbox();
        for(int i=0;i<labels.length;i++){
            final Runnable act=actions[i];
            Button b=pill(labels[i],i==0?VIOLET:INPUT,i==0?UiTokens.ON_PRIMARY:TEXT);
            b.setOnClickListener(v->{if(act!=null)act.run();});
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(54),1);
            if(i>0)lp.leftMargin=dp(8);
            r.addView(b,lp);
        }
        return r;
    }
    void fileErrorDialog(JSONObject f,String title,String reason){
        if(fileErrShowing){toast(reason);return;}
        fileErrShowing=true;
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(4));
        TextView msg=tv(reason,14.5f,TEXT,false);msg.setPadding(0,0,0,dp(12));box.addView(msg);
        final AlertDialog[] holder=new AlertDialog[1];
        box.addView(fileBtnRow(new String[]{"下载","用其他应用打开","复制链接"},new Runnable[]{
            ()->{if(holder[0]!=null)holder[0].dismiss();downloadFile(f);},
            ()->{if(holder[0]!=null)holder[0].dismiss();openWithSystem(f);},
            ()->{copyText(fileUrl(f));toast("链接已复制");}
        }));
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle(title).setView(box)
            .setPositiveButton("关闭",null).create();
        holder[0].setOnDismissListener(d->fileErrShowing=false);
        holder[0].show();
    }

    // ---------- 音乐播放：全局只有一个 MediaPlayer，聊天/文件两处卡片共用同一状态 ----------
    class AudioUi{String key;Button btn;SeekBar seek;TextView time;boolean seeking=false;}
    void registerAudioUi(AudioUi ui){
        // 旧卡片被增量刷新重建后已脱离窗口，清掉避免列表越积越多、状态写到看不见的控件上
        java.util.Iterator<AudioUi> it=audioUis.iterator();
        while(it.hasNext()){AudioUi old=it.next();
            if(old!=ui&&!old.btn.isAttachedToWindow())it.remove();}
        audioUis.add(ui);
    }
    View audioUiRow(JSONObject f){
        LinearLayout row=hbox();row.setPadding(0,dp(8),0,dp(8));
        AudioUi ui=new AudioUi();ui.key=fileKey(f);
        ui.btn=pill("▶",VIOLET,UiTokens.ON_PRIMARY);ui.btn.setTextSize(UiTokens.textSize(16f));
        ui.btn.setOnClickListener(v->toggleAudio(f));
        row.addView(ui.btn,new LinearLayout.LayoutParams(dp(54),dp(54)));
        ui.seek=new SeekBar(this);ui.seek.setMax(1000);ui.seek.setProgress(0);
        ui.seek.setProgressTintList(ColorStateList.valueOf(VIOLET));
        ui.seek.setThumbTintList(ColorStateList.valueOf(VIOLET));
        ui.seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onProgressChanged(SeekBar sb,int prog,boolean fromUser){
                if(fromUser&&ui.key.equals(audioKey)&&audioPlayer!=null&&audioReady){
                    try{ui.time.setText(fmtTime(prog*audioPlayer.getDuration()/1000)+" / "
                        +fmtTime(audioPlayer.getDuration()));}catch(Exception ignored){}
                }else if(fromUser){ui.time.setText("松手从这里播");}
            }
            public void onStartTrackingTouch(SeekBar sb){ui.seeking=true;}
            public void onStopTrackingTouch(SeekBar sb){
                ui.seeking=false;double frac=sb.getProgress()/1000.0;
                if(ui.key.equals(audioKey)&&audioPlayer!=null&&audioReady){
                    try{audioPlayer.seekTo((int)(frac*audioPlayer.getDuration()));}catch(Exception ignored){}
                    updateAudioUis();
                }else startAudio(f,frac); // 还没播就拖进度：从拖到的位置开始播
            }
        });
        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(0,dp(54),1);
        slp.leftMargin=dp(6);slp.rightMargin=dp(6);row.addView(ui.seek,slp);
        ui.time=tv("0:00 / --:--",12,SUB,false);ui.time.setGravity(Gravity.CENTER_VERTICAL|Gravity.END);
        ui.time.setSingleLine(true);
        row.addView(ui.time,new LinearLayout.LayoutParams(dp(104),dp(54)));
        registerAudioUi(ui);
        updateAudioUis();
        return row;
    }
    void updateAudioUis(){
        java.util.Iterator<AudioUi> it=audioUis.iterator();
        while(it.hasNext()){
            AudioUi ui=it.next();
            if(!ui.btn.isAttachedToWindow()&&audioPlayer!=null){it.remove();continue;}
            if(ui.key.equals(audioKey)&&audioPlayer!=null){
                boolean playing=false;int pos=0,dur=-1;
                try{playing=audioPlayer.isPlaying();}catch(Exception ignored){}
                if(audioReady){try{pos=audioPlayer.getCurrentPosition();dur=audioPlayer.getDuration();}catch(Exception ignored){}}
                ui.btn.setText(audioLoading?"…":(playing?"⏸":"▶"));
                if(!ui.seeking)ui.seek.setProgress(dur>0?(int)(pos*1000L/dur):0);
                ui.time.setText(audioLoading?"加载中…":fmtTime(pos)+" / "+fmtTime(dur));
            }else{
                ui.btn.setText("▶");
                if(!ui.seeking)ui.seek.setProgress(0);
                ui.time.setText("0:00 / --:--");
            }
        }
    }
    void startAudioTick(){
        if(audioTick==null)audioTick=new Runnable(){public void run(){
            updateAudioUis();
            if(audioPlayer!=null)handler.postDelayed(this,500);
        }};
        handler.removeCallbacks(audioTick);
        handler.postDelayed(audioTick,500);
    }
    void stopAudio(){
        if(audioTick!=null)handler.removeCallbacks(audioTick);
        if(audioPlayer!=null){try{audioPlayer.stop();}catch(Exception ignored){}
            try{audioPlayer.release();}catch(Exception ignored){}audioPlayer=null;}
        audioKey="";audioReady=false;audioLoading=false;audioPendingFrac=-1;
        updateAudioUis();
    }
    void toggleAudio(JSONObject f){
        String key=fileKey(f);
        if(key.equals(audioKey)&&audioPlayer!=null){
            if(audioLoading){toast("音乐加载中…");return;}
            try{if(audioPlayer.isPlaying())audioPlayer.pause();else audioPlayer.start();}
            catch(Exception e){stopAudio();fileErrorDialog(f,"播放失败","这首音乐没能继续播放："+e.getMessage()+"。可以下载后用播放器打开。");return;}
            updateAudioUis();startAudioTick();return;
        }
        startAudio(f,-1);
    }
    void ensureAudioPlaying(JSONObject f){
        if(fileKey(f).equals(audioKey)&&audioPlayer!=null){
            if(!audioLoading){try{if(!audioPlayer.isPlaying())audioPlayer.start();}catch(Exception ignored){}}
            updateAudioUis();startAudioTick();return;
        }
        startAudio(f,-1);
    }
    void startAudio(JSONObject f,double frac){
        String url=fileUrl(f);
        if(url.isEmpty()){fileErrorDialog(f,"打不开","这个文件没有下载链接，请刷新后重试，或让发送者重发。");return;}
        stopAudio();pauseInlineVideos(); // 同一时间只播一个：新音乐停掉旧音乐和卡内视频
        audioKey=fileKey(f);audioReady=false;audioLoading=true;audioPendingFrac=frac;
        MediaPlayer mp=new MediaPlayer();audioPlayer=mp;
        try{
            mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build());
            // 带令牌头直连电脑服务器
            mp.setDataSource(this,Uri.parse(inlineUrl(url)),videoHeaders(url));
        }catch(Exception e){
            stopAudio();
            fileErrorDialog(f,"播放失败","这首音乐没能打开："+e.getMessage()+"。可以下载后用播放器打开。");
            return;
        }
        mp.setOnPreparedListener(p->{
            if(audioPlayer!=p)return;
            audioReady=true;audioLoading=false;
            if(audioPendingFrac>=0){try{p.seekTo((int)(audioPendingFrac*p.getDuration()));}catch(Exception ignored){}
                audioPendingFrac=-1;}
            try{p.start();}catch(Exception ignored){}
            updateAudioUis();startAudioTick();
        });
        mp.setOnCompletionListener(p->{if(audioPlayer!=p)return;
            try{p.pause();p.seekTo(0);}catch(Exception ignored){}
            updateAudioUis();});
        mp.setOnErrorListener((p,what,extra)->{
            if(audioPlayer==p){stopAudio();
                fileErrorDialog(f,"播放失败","这首音乐播放失败（可能是格式不支持或网络中断）。可以下载后用播放器打开。");}
            return true;
        });
        updateAudioUis();
        try{mp.prepareAsync();}catch(Exception e){
            stopAudio();
            fileErrorDialog(f,"播放失败","这首音乐没能打开："+e.getMessage()+"。可以下载后用播放器打开。");
        }
    }
    void audioDialog(JSONObject f){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(4));
        box.addView(tv("🎵 "+f.optString("name","音乐"),15,TEXT,true));
        box.addView(tv(sizeText(f.optLong("size"))+" · 进度条可拖，关掉这个窗口音乐继续在卡里播",12.5f,SUB,false));
        box.addView(audioUiRow(f));
        final AlertDialog[] holder=new AlertDialog[1];
        box.addView(fileBtnRow(new String[]{"下载","用其他应用打开","复制链接"},new Runnable[]{
            ()->{if(holder[0]!=null)holder[0].dismiss();downloadFile(f);},
            ()->{if(holder[0]!=null)holder[0].dismiss();openWithSystem(f);},
            ()->{copyText(fileUrl(f));toast("链接已复制");}
        }));
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle("播放音乐").setView(box)
            .setPositiveButton("关闭",null).create();
        holder[0].show();
        ensureAudioPlaying(f);
    }
    void pauseInlineVideos(){
        java.util.Iterator<VideoView> it=inlineVideos.iterator();
        while(it.hasNext()){VideoView vv=it.next();
            if(!vv.isAttachedToWindow()){it.remove();continue;}
            try{if(vv.isPlaying())vv.pause();}catch(Exception ignored){}}
    }

    // ---------- 视频（已有，补失败兜底和与音乐互斥） ----------
    void playVideoDialog(JSONObject f){
        String url=fileUrl(f),name=f.optString("name","视频");
        if(url.isEmpty()){fileErrorDialog(f,"打不开","这个视频没有下载链接，请刷新后重试，或让发送者重发。");return;}
        stopAudio();pauseInlineVideos();
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(UiTokens.MEDIA_BG);
        VideoView vv=new VideoView(this);
        box.addView(vv,new LinearLayout.LayoutParams(-1,dp(280)));
        TextView st=tv("正在加载视频…",13,UiTokens.ON_PRIMARY,false);st.setGravity(Gravity.CENTER);
        st.setPadding(dp(12),dp(10),dp(12),dp(10));box.addView(st);
        MediaController mc=new MediaController(this);mc.setAnchorView(vv);vv.setMediaController(mc);
        vv.setVideoURI(Uri.parse(inlineUrl(url)),videoHeaders(url));
        vv.setOnPreparedListener(mp->{st.setText("点画面可暂停/继续，下方拖动进度");vv.start();mc.show(2500);});
        vv.setOnErrorListener((mp,what,extra)->{
            st.setText("播放失败（可能是格式不支持或网络中断）：点「下载」保存，或点「其他应用」用播放器打开");
            return true;});
        vv.setOnClickListener(v->{if(vv.isPlaying())vv.pause();else vv.start();mc.show(2500);});
        AlertDialog dlg=new AlertDialog.Builder(this,dlgTheme()).setTitle(name).setView(box)
            .setPositiveButton("关闭",null)
            .setNeutralButton("下载",(d,w)->downloadFile(f))
            .setNegativeButton("其他应用",(d,w)->openWithSystem(f)).create();
        dlg.setOnDismissListener(d->{try{vv.stopPlayback();}catch(Exception ignored){}});
        dlg.show();
    }

    // ---------- 图片大图 / 网页：WebView 内嵌（带令牌头），失败明说并给兜底 ----------
    void webPreviewDialog(JSONObject f,boolean image){
        String url=fileUrl(f),name=f.optString("name",image?"图片":"网页");
        if(url.isEmpty()){fileErrorDialog(f,"打不开","这个文件没有下载链接，请刷新后重试，或让发送者重发。");return;}
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        FrameLayout stage=new FrameLayout(this);
        WebView w=new WebView(this);
        w.getSettings().setJavaScriptEnabled(true);w.getSettings().setDomStorageEnabled(true);
        w.getSettings().setMediaPlaybackRequiresUserGesture(false);
        w.getSettings().setSupportZoom(true);w.getSettings().setBuiltInZoomControls(true);
        w.getSettings().setDisplayZoomControls(false);
        w.getSettings().setLoadWithOverviewMode(true);w.getSettings().setUseWideViewPort(true);
        w.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
        stage.addView(w,new FrameLayout.LayoutParams(-1,-1));
        TextView st=tv(image?"正在加载大图…":"正在加载…",13,SUB,false);st.setGravity(Gravity.CENTER);
        st.setBackground(bg(CARD,0,0));st.setPadding(dp(12),dp(10),dp(12),dp(10));
        stage.addView(st,new FrameLayout.LayoutParams(-1,-2,Gravity.TOP));
        box.addView(stage,new LinearLayout.LayoutParams(-1,dp(440)));
        final boolean[] failed={false};
        w.setWebViewClient(new WebViewClient(){
            public void onPageFinished(WebView v,String u){if(!failed[0])st.setVisibility(View.GONE);}
            public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError err){
                if(req!=null&&req.isForMainFrame()){failed[0]=true;st.setVisibility(View.VISIBLE);
                    st.setTextColor(UiTokens.DANGER);
                    st.setText("打开失败："+(err!=null?err.getDescription():"网络错误")+"。点下方「下载」或「用其他应用打开」。");}}
            public void onReceivedHttpError(WebView v,WebResourceRequest req,WebResourceResponse resp){
                if(req!=null&&req.isForMainFrame()&&resp!=null&&resp.getStatusCode()>=400){
                    failed[0]=true;st.setVisibility(View.VISIBLE);st.setTextColor(UiTokens.DANGER);
                    st.setText("打开失败：服务器返回 "+resp.getStatusCode()
                        
                        +"。点下方「下载」或「用其他应用打开」。");}}
        });
        w.loadUrl(inlineUrl(url),videoHeaders(url));
        final AlertDialog[] holder=new AlertDialog[1];
        LinearLayout btns=fileBtnRow(new String[]{"下载","用其他应用打开","复制链接"},new Runnable[]{
            ()->{if(holder[0]!=null)holder[0].dismiss();downloadFile(f);},
            ()->{if(holder[0]!=null)holder[0].dismiss();openWithSystem(f);},
            ()->{copyText(url);toast("链接已复制");}
        });
        btns.setPadding(dp(12),dp(8),dp(12),dp(4));box.addView(btns);
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle(name).setView(box)
            .setPositiveButton("关闭",null).create();
        holder[0].setOnDismissListener(d->{try{w.stopLoading();w.destroy();}catch(Exception ignored){}});
        holder[0].show();
    }
    void loadThumb(JSONObject f,ImageView iv,TextView placeholder){
        String key=fileKey(f);
        Bitmap cached=thumbCache.get(key);
        if(cached!=null){iv.setImageBitmap(cached);placeholder.setVisibility(View.GONE);return;}
        String ext=extOf(f);
        if(f.optLong("size")>12*1024*1024||extIn(ext,"svg","heic","heif","tif","tiff","ico")){
            placeholder.setText("🖼 点这里看大图");return;
        }
        // 进视口才下载解码；同一文件多卡只下一次
        scheduleMediaLoad(iv,()->loadThumbNow(f,iv,placeholder,key));
    }
    void loadThumbNow(JSONObject f,ImageView iv,TextView placeholder,String key){
        Bitmap cached=thumbCache.get(key);
        if(cached!=null){iv.setImageBitmap(cached);placeholder.setVisibility(View.GONE);return;}
        if(!thumbInFlight.add(key)){
            // 已在下载：稍后回填缓存图，不重复下载
            handler.postDelayed(()->{
                Bitmap b=thumbCache.get(key);
                if(b!=null){iv.setImageBitmap(b);placeholder.setVisibility(View.GONE);}
                else if(!thumbInFlight.contains(key))loadThumbNow(f,iv,placeholder,key);
                else handler.postDelayed(()->loadThumbNow(f,iv,placeholder,key),800);
            },800);
            return;
        }
        Net.download(server(),token,inlineUrl(fileUrl(f)),(data,e,ch)->{
            if(data==null){thumbInFlight.remove(key);placeholder.setText("缩略图加载失败，点这里看大图");return;}
            new Thread(()->{
                try{
                    BitmapFactory.Options bounds=new BitmapFactory.Options();
                    bounds.inJustDecodeBounds=true;
                    BitmapFactory.decodeByteArray(data,0,data.length,bounds);
                    int sample=1;
                    while(bounds.outWidth/sample>900||bounds.outHeight/sample>900)sample*=2;
                    BitmapFactory.Options opts=new BitmapFactory.Options();
                    opts.inSampleSize=sample;
                    Bitmap bmp=BitmapFactory.decodeByteArray(data,0,data.length,opts);
                    handler.post(()->{
                        thumbInFlight.remove(key);
                        if(bmp==null){placeholder.setText("🖼 点这里看大图");return;}
                        if(thumbCache.size()>=10)thumbCache.remove(thumbCache.keySet().iterator().next());
                        thumbCache.put(key,bmp);
                        iv.setImageBitmap(bmp);placeholder.setVisibility(View.GONE);
                    });
                }catch(Exception ex){handler.post(()->{thumbInFlight.remove(key);placeholder.setText("🖼 点这里看大图");});}
            }).start();
        });
    }

    // ---------- 文本/代码：直接看内容 ----------
    void textDialog(JSONObject f){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16),dp(8),dp(16),dp(4));
        TextView st=tv("正在加载内容…",13,SUB,false);st.setPadding(0,0,0,dp(8));box.addView(st);
        ScrollView sv=new ScrollView(this);
        TextView body=tv("",13.5f,TEXT,false);
        body.setTypeface(Typeface.MONOSPACE);body.setTextIsSelectable(true);
        body.setPadding(dp(12),dp(10),dp(12),dp(10));body.setBackground(bg(INPUT,14,LINE));
        sv.addView(body);
        box.addView(sv,new LinearLayout.LayoutParams(-1,dp(400)));
        final String[] full={""};
        final AlertDialog[] holder=new AlertDialog[1];
        LinearLayout btns=fileBtnRow(new String[]{"复制全部","下载","用其他应用打开"},new Runnable[]{
            ()->{if(full[0].isEmpty())toast("内容还没加载好");else{copyText(full[0]);toast("已复制全部");}},
            ()->{if(holder[0]!=null)holder[0].dismiss();downloadFile(f);},
            ()->{if(holder[0]!=null)holder[0].dismiss();openWithSystem(f);}
        });
        LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,-2);blp.topMargin=dp(8);
        box.addView(btns,blp);
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle(f.optString("name","文本")).setView(box)
            .setPositiveButton("关闭",null).create();
        holder[0].show();
        if(f.optLong("size")>16*1024*1024){
            st.setTextColor(UiTokens.DANGER);
            st.setText("文件太大（"+sizeText(f.optLong("size"))+"），App 内不直接展开。点「下载」或「用其他应用打开」。");
            return;
        }
        Net.download(server(),token,inlineUrl(fileUrl(f)),(data,e,ch)->{
            if(data==null){st.setTextColor(UiTokens.DANGER);
                st.setText("打开失败："+e+"。点下方「下载」或「用其他应用打开」。");return;}
            new Thread(()->{
                String text;
                try{text=new String(data,"UTF-8");
                    int bad=0;for(int i=0;i<text.length();i++)if(text.charAt(i)=='\uFFFD')bad++;
                    if(bad>Math.max(4,text.length()/100))text=new String(data,"GBK");
                }catch(Exception ex){text="";}
                final String decoded=text;
                handler.post(()->{
                    full[0]=decoded;
                    if(decoded.trim().isEmpty()){st.setText("文件是空的，没有内容。");body.setText("（空）");return;}
                    int cap=300000;
                    if(decoded.length()>cap){
                        st.setText("共 "+decoded.length()+" 字，只显示前 "+cap+" 字；全文点「下载」。");
                        body.setText(decoded.substring(0,cap));
                    }else{
                        st.setText("共 "+decoded.length()+" 字 · 长按可选中复制");
                        body.setText(decoded);
                    }
                });
            }).start();
        });
    }

    // ---------- PDF：PdfRenderer 内嵌翻页，失败走系统打开 ----------
    void pdfDialog(JSONObject f){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16),dp(8),dp(16),dp(4));
        TextView st=tv("正在加载 PDF…",13,SUB,false);st.setPadding(0,0,0,dp(8));box.addView(st);
        ScrollView sv=new ScrollView(this);
        LinearLayout pages=new LinearLayout(this);pages.setOrientation(LinearLayout.VERTICAL);
        sv.addView(pages);
        box.addView(sv,new LinearLayout.LayoutParams(-1,dp(440)));
        final boolean[] alive={true};
        final AlertDialog[] holder=new AlertDialog[1];
        LinearLayout btns=fileBtnRow(new String[]{"下载","用其他应用打开","复制链接"},new Runnable[]{
            ()->{if(holder[0]!=null)holder[0].dismiss();downloadFile(f);},
            ()->{if(holder[0]!=null)holder[0].dismiss();openWithSystem(f);},
            ()->{copyText(fileUrl(f));toast("链接已复制");}
        });
        LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,-2);blp.topMargin=dp(8);
        box.addView(btns,blp);
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle(f.optString("name","PDF")).setView(box)
            .setPositiveButton("关闭",null).create();
        holder[0].setOnDismissListener(d->alive[0]=false);
        holder[0].show();
        if(f.optLong("size")>32*1024*1024){
            st.setTextColor(UiTokens.DANGER);
            st.setText("PDF 太大（"+sizeText(f.optLong("size"))+"），App 内不直接打开。点「下载」或「用其他应用打开」。");
            return;
        }
        Net.download(server(),token,fileUrl(f),(data,e,ch)->{
            if(data==null){st.setTextColor(UiTokens.DANGER);
                st.setText("打开失败："+e+"。点下方「下载」或「用其他应用打开」。");return;}
            new Thread(()->{
                android.graphics.pdf.PdfRenderer renderer=null;
                ParcelFileDescriptor pfd=null;
                try{
                    File tmp=new File(getCacheDir(),"pdf_"+f.optInt("id")+".pdf");
                    try(FileOutputStream fos=new FileOutputStream(tmp)){fos.write(data);}
                    pfd=ParcelFileDescriptor.open(tmp,ParcelFileDescriptor.MODE_READ_ONLY);
                    renderer=new android.graphics.pdf.PdfRenderer(pfd);
                    int total=renderer.getPageCount();
                    int show=Math.min(total,20);
                    handler.post(()->{if(alive[0])st.setText("共 "+total+" 页，上下滑动翻页"
                        +(total>show?"（App 内先显示前 "+show+" 页，其余点「用其他应用打开」）":""));});
                    int targetW=Math.min(1080,Math.max(640,getResources().getDisplayMetrics().widthPixels));
                    for(int i=0;i<show;i++){
                        if(!alive[0])break;
                        android.graphics.pdf.PdfRenderer.Page page=renderer.openPage(i);
                        int w=targetW;
                        int h=Math.max(1,(int)((long)w*page.getHeight()/Math.max(1,page.getWidth())));
                        Bitmap bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
                        bmp.eraseColor(UiTokens.ON_PRIMARY);
                        page.render(bmp,null,null,android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                        page.close();
                        final Bitmap fb=bmp;final int pageNo=i+1;
                        handler.post(()->{if(!alive[0])return;
                            ImageView iv=new ImageView(this);iv.setImageBitmap(fb);
                            iv.setAdjustViewBounds(true);iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                            iv.setBackground(bg(CARD,8,LINE));
                            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
                            lp.bottomMargin=dp(6);pages.addView(iv,lp);
                            TextView pn=tv("— "+pageNo+" / "+total+" —",11.5f,SUB,false);
                            pn.setGravity(Gravity.CENTER);pn.setPadding(0,0,0,dp(12));pages.addView(pn);
                        });
                    }
                }catch(Exception ex){
                    handler.post(()->{if(alive[0]){st.setTextColor(UiTokens.DANGER);
                        st.setText("这个 PDF 在 App 内打不开（可能加密或损坏）："+ex.getMessage()
                            +"。点下方「用其他应用打开」或「下载」。");}});
                }finally{
                    try{if(renderer!=null)renderer.close();}catch(Exception ignored){}
                    try{if(pfd!=null)pfd.close();}catch(Exception ignored){}
                }
            }).start();
        });
    }

    // ---------- Office/压缩包/APK/其他：明确给系统打开入口 ----------
    void systemOpenDialog(JSONObject f){
        String kind=kindOf(f);
        String why;
        if("office".equals(kind))why="这类文档（."+extOf(f)+"）App 内不能直接预览，用手机上的办公应用打开就能看。";
        else if("archive".equals(kind))why="压缩包（."+extOf(f)+"）要先下载，再用解压应用打开。";
        else if("apk".equals(kind))why="这是安卓安装包，点「用其他应用打开」交给系统安装。";
        else why="这类文件（"+(extOf(f).isEmpty()?"无扩展名":"."+extOf(f))+"）App 内不能直接预览，选一个能打开它的应用。";
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20),dp(8),dp(20),dp(4));
        TextView msg=tv(why+"\n"+f.optString("name","文件")+" · "+sizeText(f.optLong("size")),14.5f,TEXT,false);
        msg.setPadding(0,0,0,dp(12));box.addView(msg);
        final AlertDialog[] holder=new AlertDialog[1];
        box.addView(fileBtnRow(new String[]{"用其他应用打开","下载","复制链接"},new Runnable[]{
            ()->{if(holder[0]!=null)holder[0].dismiss();openWithSystem(f);},
            ()->{if(holder[0]!=null)holder[0].dismiss();downloadFile(f);},
            ()->{copyText(fileUrl(f));toast("链接已复制");}
        }));
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle("打开文件").setView(box)
            .setPositiveButton("关闭",null).create();
        holder[0].show();
    }
    String safeFileName(JSONObject f){
        String name=f.optString("name","file").replaceAll("[\\\\/:*?\"<>|\\x00-\\x1F]","_").trim();
        if(name.isEmpty())name="file";
        return (f.optInt("id")>0?f.optInt("id")+"-":"")+name;
    }
    Uri sharedUri(File file){
        return Uri.parse("content://com.musecenter.musedashboard.files/shared/"+Uri.encode(file.getName()));
    }
    void openWithSystem(JSONObject f){
        String url=fileUrl(f);
        if(url.isEmpty()){fileErrorDialog(f,"打不开","这个文件没有下载链接，请刷新后重试，或让发送者重发。");return;}
        toast("正在准备文件…");
        Net.download(server(),token,url,(data,e,ch)->{
            if(data==null){fileErrorDialog(f,"打开失败","文件没能取下来："+e+"。可以重试，或复制链接到浏览器下载。");return;}
            try{
                File dir=new File(getExternalFilesDir(null),"shared");
                if(!dir.exists())dir.mkdirs();
                File out=new File(dir,safeFileName(f));
                try(FileOutputStream fos=new FileOutputStream(out)){fos.write(data);}
                Intent it=new Intent(Intent.ACTION_VIEW);
                it.setDataAndType(sharedUri(out),mimeOf(f));
                it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_ACTIVITY_NEW_TASK);
                it.setClipData(ClipData.newRawUri(f.optString("name","文件"),sharedUri(out)));
                try{startActivity(Intent.createChooser(it,"用其他应用打开"));}
                catch(ActivityNotFoundException noApp){
                    fileErrorDialog(f,"没有能打开的应用",
                        "手机上没有能打开 ."+extOf(f)+" 文件的应用。先点「下载」保存，装了对应应用后再打开。");
                }
            }catch(Exception ex){
                fileErrorDialog(f,"打开失败","文件准备失败："+ex.getMessage()+"。可以点「下载」保存后再打开。");
            }
        });
    }
    void downloadFile(JSONObject f){
        String url=fileUrl(f);
        if(url.isEmpty()){fileErrorDialog(f,"下载失败","这个文件没有下载链接，请刷新后重试，或让发送者重发。");return;}
        toast("正在下载…");
        Net.download(server(),token,url,(data,e,ch)->{
            if(data==null){fileErrorDialog(f,"下载失败","文件没能取下来："+e+"。可以重试，或复制链接到浏览器下载。");return;}
            Uri saved=saveToDownloads(f,data);
            if(saved==null){
                fileErrorDialog(f,"保存失败","下载到了，但没能存进下载目录。可以点「用其他应用打开」直接看。");
                return;
            }
            new AlertDialog.Builder(this,dlgTheme()).setTitle("已保存到下载目录")
                .setMessage(f.optString("name","文件")+"（"+sizeText(data.length)+"）")
                .setPositiveButton("打开",(d,w)->{
                    Intent it=new Intent(Intent.ACTION_VIEW);
                    it.setDataAndType(saved,mimeOf(f));
                    it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_ACTIVITY_NEW_TASK);
                    it.setClipData(ClipData.newRawUri(f.optString("name","文件"),saved));
                    try{startActivity(Intent.createChooser(it,"打开文件"));}
                    catch(ActivityNotFoundException noApp){
                        fileErrorDialog(f,"没有能打开的应用",
                            "文件已在下载目录，但手机上没有能打开 ."+extOf(f)+" 的应用。装了对应应用后到下载目录打开。");}
                })
                .setNegativeButton("知道了",null).show();
        });
    }
    Uri saveToDownloads(JSONObject f,byte[] data){
        String name=f.optString("name","file");
        try{
            ContentValues cv=new ContentValues();
            cv.put(android.provider.MediaStore.Downloads.DISPLAY_NAME,name);
            cv.put(android.provider.MediaStore.Downloads.MIME_TYPE,mimeOf(f));
            cv.put(android.provider.MediaStore.Downloads.RELATIVE_PATH,Environment.DIRECTORY_DOWNLOADS);
            cv.put(android.provider.MediaStore.Downloads.IS_PENDING,1);
            Uri uri=getContentResolver().insert(
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,cv);
            if(uri==null)throw new Exception("MediaStore insert null");
            try(OutputStream os=getContentResolver().openOutputStream(uri)){
                if(os==null)throw new Exception("openOutputStream null");
                os.write(data);
            }
            ContentValues done=new ContentValues();
            done.put(android.provider.MediaStore.Downloads.IS_PENDING,0);
            getContentResolver().update(uri,done,null,null);
            return uri;
        }catch(Exception ex){
            try{
                File dir=new File(getExternalFilesDir(null),"shared");
                if(!dir.exists())dir.mkdirs();
                File out=new File(dir,safeFileName(f));
                try(FileOutputStream fos=new FileOutputStream(out)){fos.write(data);}
                toast("已保存到 App 文件夹："+out.getName());
                return sharedUri(out);
            }catch(Exception ex2){return null;}
        }
    }

    // ---------- Office 文档文本预览 / 压缩包目录 / 正文链接卡（v2.9.14） ----------
    void officePreviewDialog(JSONObject f){
        if(!FilePreview.officeTextExtractable(extOf(f))){systemOpenDialog(f);return;}
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16),dp(8),dp(16),dp(4));
        TextView st=tv("正在提取文档文字…",13,SUB,false);st.setPadding(0,0,0,dp(8));box.addView(st);
        ScrollView sv=new ScrollView(this);
        TextView body=tv("",13.5f,TEXT,false);body.setTextIsSelectable(true);
        body.setPadding(dp(12),dp(10),dp(12),dp(10));body.setBackground(bg(INPUT,14,LINE));
        sv.addView(body);box.addView(sv,new LinearLayout.LayoutParams(-1,dp(400)));
        final String[] full={""};
        final AlertDialog[] holder=new AlertDialog[1];
        LinearLayout btns=fileBtnRow(new String[]{"复制全部","下载","外部打开"},new Runnable[]{
            ()->{if(full[0].isEmpty())toast("内容还没加载好");else{copyText(full[0]);toast("已复制全部");}},
            ()->{if(holder[0]!=null)holder[0].dismiss();downloadFile(f);},
            ()->{if(holder[0]!=null)holder[0].dismiss();openWithSystem(f);}});
        LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,-2);blp.topMargin=dp(8);
        box.addView(btns,blp);
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle(f.optString("name","文档"))
            .setView(box).setPositiveButton("关闭",null).create();
        holder[0].show();
        Net.download(server(),token,fileUrl(f),(data,e,ch)->{
            if(data==null){st.setTextColor(UiTokens.DANGER);
                st.setText("打开失败："+e+"。点下方「下载」或「外部打开」。");return;}
            new Thread(()->{
                String text=extractOfficeText(data,extOf(f));
                handler.post(()->{
                    full[0]=text;
                    if(text.trim().isEmpty()){
                        st.setText("文档里没提取到文字（可能是图片型文档），点「外部打开」看原版。");
                        body.setText("（无文字内容）");
                    }else{
                        st.setText("已提取 "+text.length()+" 字 · 原版排版点「外部打开」");
                        body.setText(text.length()>300000?text.substring(0,300000):text);
                    }
                });
            }).start();
        });
    }
    /** docx/xlsx/pptx/odt 等 zip+xml 提取文字；失败返回空，不冒充预览成功。 */
    String extractOfficeText(byte[] data,String ext){
        StringBuilder out=new StringBuilder();
        try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(
                new ByteArrayInputStream(data))){
            java.util.zip.ZipEntry entry;int files=0;
            while((entry=zin.getNextEntry())!=null&&files<40){
                String name=entry.getName().toLowerCase(Locale.ROOT);
                boolean want=name.equals("word/document.xml")
                    ||name.equals("xl/sharedstrings.xml")
                    ||name.startsWith("ppt/slides/slide")
                    ||name.equals("content.xml");
                if(!want)continue;
                files++;
                ByteArrayOutputStream bos=new ByteArrayOutputStream();
                byte[] buf=new byte[8192];int n;
                while((n=zin.read(buf))>0){bos.write(buf,0,n);
                    if(bos.size()>8*1024*1024)break;}
                String xml=new String(bos.toByteArray(),"UTF-8");
                xml=xml.replaceAll("(?i)</w:p>|</a:p>|</text:p>|</row>","\n")
                       .replaceAll("(?i)<[^>]+>"," ")
                       .replace("&lt;","<").replace("&gt;",">")
                       .replace("&quot;","\"").replace("&apos;","'")
                       .replace("&amp;","&")
                       .replaceAll("[ \\t]+"," ")
                       .replaceAll("\n\\s*\n+","\n");
                if(out.length()>0)out.append("\n");
                out.append(xml.trim());
                if(out.length()>300000)break;
            }
        }catch(Exception ignored){}
        return out.toString().trim();
    }
    void archivePreviewDialog(JSONObject f){
        if(!FilePreview.archiveListable(extOf(f))){systemOpenDialog(f);return;}
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16),dp(8),dp(16),dp(4));
        TextView st=tv("正在读取压缩包目录…",13,SUB,false);st.setPadding(0,0,0,dp(8));box.addView(st);
        ScrollView sv=new ScrollView(this);
        TextView body=tv("",13,TEXT,false);body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setPadding(dp(12),dp(10),dp(12),dp(10));body.setBackground(bg(INPUT,14,LINE));
        sv.addView(body);box.addView(sv,new LinearLayout.LayoutParams(-1,dp(400)));
        final AlertDialog[] holder=new AlertDialog[1];
        LinearLayout btns=fileBtnRow(new String[]{"下载","外部打开","复制链接"},new Runnable[]{
            ()->{if(holder[0]!=null)holder[0].dismiss();downloadFile(f);},
            ()->{if(holder[0]!=null)holder[0].dismiss();openWithSystem(f);},
            ()->{copyText(fileUrl(f));toast("链接已复制");}});
        LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,-2);blp.topMargin=dp(8);
        box.addView(btns,blp);
        holder[0]=new AlertDialog.Builder(this,dlgTheme()).setTitle(f.optString("name","压缩包"))
            .setView(box).setPositiveButton("关闭",null).create();
        holder[0].show();
        Net.download(server(),token,fileUrl(f),(data,e,ch)->{
            if(data==null){st.setTextColor(UiTokens.DANGER);
                st.setText("打开失败："+e+"。点下方「下载」或「外部打开」。");return;}
            new Thread(()->{
                StringBuilder sb=new StringBuilder();int count=0;
                try(java.util.zip.ZipInputStream zin=new java.util.zip.ZipInputStream(
                        new ByteArrayInputStream(data))){
                    java.util.zip.ZipEntry entry;
                    while((entry=zin.getNextEntry())!=null){
                        count++;
                        if(count<=300)sb.append(entry.isDirectory()?"📁 ":"📄 ")
                            .append(entry.getName())
                            .append(entry.getSize()>0?"（"+sizeText(entry.getSize())+"）":"")
                            .append("\n");
                    }
                }catch(Exception ex){
                    handler.post(()->{st.setTextColor(UiTokens.DANGER);
                        st.setText("目录读不出来（可能损坏）："+ex.getMessage()
                            +"。点下方「下载」或「外部打开」。");});
                    return;
                }
                final int total=count;final String listing=sb.toString();
                handler.post(()->{
                    st.setText("共 "+total+" 个条目"+(total>300?"（先显示前 300 个）":"")
                        +" · 解压点「下载」");
                    body.setText(listing.isEmpty()?"（空压缩包）":listing);
                });
            }).start();
        });
    }
    /** 正文链接卡：逐类预览/打开/下载/复制，等高按钮，不只显示文字。 */
    View linkCard(String url){
        String kind=FilePreview.kindOfUrl(url);
        LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(10),dp(7),dp(10),dp(7));c.setBackground(bg(CARD,16,LINE));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=dp(8);lp.bottomMargin=dp(8);c.setLayoutParams(lp);
        String name=url.substring(url.lastIndexOf('/')+1);
        int q=name.indexOf('?');if(q>0)name=name.substring(0,q);
        if(name.isEmpty())name=url;
        TextView title=tv(FilePreview.label(kind)+" · "+name,13.5f,TEXT,true);
        title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);
        c.addView(title);
        TextView u=tv(url,11,SUB,false);u.setSingleLine(true);
        u.setEllipsize(TextUtils.TruncateAt.END);c.addView(u);
        LinearLayout r=hbox();r.setPadding(0,dp(6),0,0);
        String[] labels={FilePreview.primaryAction(kind),"下载","复制链接","外部打开"};
        Runnable[] actions={
            ()->linkPreviewDialog(url,kind),
            ()->downloadLink(url),
            ()->{copyText(url);toast("链接已复制");},
            ()->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}
                 catch(Exception ex){toast("没有能打开的应用，可点下载");}}};
        for(int i=0;i<labels.length;i++){
            final Runnable act=actions[i];
            Button b=pill(labels[i],i==0?VIOLET:INPUT,i==0?UiTokens.ON_PRIMARY:TEXT);
            b.setTextSize(UiTokens.textSize(12f));b.setPadding(dp(3),0,dp(3),0);
            b.setOnClickListener(v->act.run());
            LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(0,dp(48),1);
            if(i>0)blp.leftMargin=dp(6);
            r.addView(b,blp);
        }
        c.addView(r);
        return c;
    }
    void addLinkCards(LinearLayout parent,String body){
        java.util.List<String> urls=extractUrls(body);
        for(String url:urls)parent.addView(linkCard(url));
    }
    void downloadLink(String url){
        try{
            android.app.DownloadManager dm=(android.app.DownloadManager)
                getSystemService(DOWNLOAD_SERVICE);
            android.app.DownloadManager.Request req=
                new android.app.DownloadManager.Request(Uri.parse(url));
            String name=url.substring(url.lastIndexOf('/')+1);
            int q=name.indexOf('?');if(q>0)name=name.substring(0,q);
            if(name.isEmpty())name="download";
            req.setTitle(name);
            req.setNotificationVisibility(
                android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS,name);
            dm.enqueue(req);toast("已开始下载到「下载」文件夹");
        }catch(Exception e){
            try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}
            catch(Exception e2){toast("下载失败："+e.getMessage()+"，可复制链接");}}
    }
    void linkPreviewDialog(String url,String kind){
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14),dp(8),dp(14),dp(8));
        TextView urlTv=tv(url,11,SUB,false);urlTv.setTextIsSelectable(true);box.addView(urlTv);
        final android.media.MediaPlayer[] player={null};
        final WebView[] web={null};
        if(FilePreview.IMAGE.equals(kind)||FilePreview.SVG.equals(kind)
                ||FilePreview.HTML.equals(kind)||FilePreview.LINK.equals(kind)
                ||FilePreview.TEXT.equals(kind)){
            WebView wv=new WebView(this);web[0]=wv;
            wv.getSettings().setJavaScriptEnabled(true);
            wv.getSettings().setDomStorageEnabled(true);
            wv.getSettings().setLoadWithOverviewMode(true);
            wv.getSettings().setUseWideViewPort(true);
            wv.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
            wv.getSettings().setSupportZoom(true);
            wv.getSettings().setBuiltInZoomControls(true);
            wv.getSettings().setDisplayZoomControls(false);
            wv.setWebViewClient(new WebViewClient(){
                public void onReceivedError(WebView v,WebResourceRequest req,WebResourceError err){
                    if(req!=null&&req.isForMainFrame())
                        toast("预览加载失败，可点下载或外部打开");}});
            if(FilePreview.IMAGE.equals(kind))wv.loadDataWithBaseURL(null,
                "<html><body style='margin:0;background:#111'><img src='"+url
                +"' style='width:100%'/></body></html>","text/html","UTF-8",null);
            else wv.loadUrl(url);
            LinearLayout.LayoutParams wp=new LinearLayout.LayoutParams(-1,dp(420));
            wp.topMargin=dp(8);box.addView(wv,wp);
        }else if(FilePreview.VIDEO.equals(kind)){
            VideoView vv=new VideoView(this);
            vv.setVideoURI(Uri.parse(url));
            MediaController mc=new MediaController(this);
            mc.setAnchorView(vv);vv.setMediaController(mc);
            vv.setOnErrorListener((mp,w,e)->{toast("视频播放失败，可点下载");return true;});
            LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(-1,dp(260));
            vp.topMargin=dp(8);box.addView(vv,vp);vv.start();
        }else if(FilePreview.AUDIO.equals(kind)){
            Button play=pill("▶ 播放",VIOLET,UiTokens.ON_PRIMARY);
            play.setOnClickListener(v->{
                try{
                    if(player[0]!=null&&player[0].isPlaying()){
                        player[0].pause();play.setText("▶ 继续播放");return;}
                    if(player[0]==null){
                        player[0]=new android.media.MediaPlayer();
                        player[0].setDataSource(url);player[0].prepareAsync();
                        player[0].setOnPreparedListener(mp->{mp.start();play.setText("⏸ 暂停");});
                        player[0].setOnErrorListener((mp,w,e)->{toast("音频播放失败，可点下载");return true;});
                        play.setText("加载中…");
                    }else{player[0].start();play.setText("⏸ 暂停");}
                }catch(Exception e){toast("音频播放失败："+e.getMessage()+"，可点下载");}
            });
            LinearLayout.LayoutParams pp=new LinearLayout.LayoutParams(-1,dp(54));
            pp.topMargin=dp(8);box.addView(play,pp);
        }else{
            TextView hint=tv(FilePreview.label(kind)
                +"不在 App 内直接渲染，可下载或外部打开；链接可复制。",
                13,TEXT,false);
            hint.setPadding(0,dp(10),0,0);box.addView(hint);
        }
        final AlertDialog[] holder=new AlertDialog[1];
        LinearLayout btns=fileBtnRow(new String[]{"下载","外部打开","复制链接"},new Runnable[]{
            ()->downloadLink(url),
            ()->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)));}
                 catch(Exception ex){toast("没有能打开的应用，可点下载");}},
            ()->{copyText(url);toast("链接已复制");}});
        LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,-2);
        blp.topMargin=dp(8);box.addView(btns,blp);
        holder[0]=new AlertDialog.Builder(this,dlgTheme())
            .setTitle(FilePreview.label(kind)+"预览").setView(box)
            .setPositiveButton("关闭",null).create();
        holder[0].setOnDismissListener(d->{
            if(player[0]!=null){try{player[0].release();}catch(Exception ignored){}}
            if(web[0]!=null){try{web[0].stopLoading();web[0].destroy();}catch(Exception ignored){}}});
        holder[0].show();
    }

    // ---------- 文件卡 + 打开分发 ----------
    void previewFile(JSONObject f){openFile(f);}
    void openFile(JSONObject f){
        if(f==null){toast("没有文件");return;}
        if(fileUrl(f).isEmpty()){
            fileErrorDialog(f,"打不开","这个文件没有下载链接，请刷新后重试，或让发送者重发。");return;}
        String kind=kindOf(f);
        if(FilePreview.IMAGE.equals(kind)||FilePreview.SVG.equals(kind)
                ||FilePreview.HTML.equals(kind))webPreviewDialog(f,FilePreview.IMAGE.equals(kind));
        else if(FilePreview.VIDEO.equals(kind))playVideoDialog(f);
        else if(FilePreview.AUDIO.equals(kind))audioDialog(f);
        else if(FilePreview.PDF.equals(kind))pdfDialog(f);
        else if(FilePreview.TEXT.equals(kind))textDialog(f);
        else if(FilePreview.OFFICE.equals(kind))officePreviewDialog(f);
        else if(FilePreview.ARCHIVE.equals(kind))archivePreviewDialog(f);
        else systemOpenDialog(f);
    }
    View fileCard(JSONObject f){
        LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(dp(10),dp(7),dp(10),dp(7));
        c.setBackground(bg(CARD,16,LINE));c.setElevation(dp(1));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);lp.bottomMargin=dp(8);c.setLayoutParams(lp);
        String kind=kindOf(f);
        String url=fileUrl(f);
        TextView title=tv(kindIcon(kind)+f.optString("name","文件"),15,TEXT,true);
        title.setSingleLine(true);title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        c.addView(title);
        String uploader=f.optString("uploader_name");
        c.addView(tv(sizeText(f.optLong("size"))+(uploader.isEmpty()?"":" · "+uploader)
            +(extOf(f).isEmpty()?"":" · ."+extOf(f)),12.5f,SUB,false));
        if("image".equals(kind)){
            FrameLayout stage=new FrameLayout(this);
            stage.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams stlp=new LinearLayout.LayoutParams(-1,dp(190));
            stlp.topMargin=dp(8);stlp.bottomMargin=dp(8);stage.setLayoutParams(stlp);
            ImageView iv=new ImageView(this);iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            stage.addView(iv,new FrameLayout.LayoutParams(-1,-1));
            TextView ph=tv("正在加载图片…",13,SUB,true);ph.setGravity(Gravity.CENTER);
            stage.addView(ph,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
            stage.setOnClickListener(v->{if(!chatSelectMode)openFile(f);});
            c.addView(stage);
            loadThumb(f,iv,ph);
        }else if("video".equals(kind)){
            // 聊天/文件里直接预览播放：点播放区在卡内播，全屏按钮放大看
            FrameLayout stage=new FrameLayout(this);
            stage.setBackground(bg(UiTokens.MEDIA_STAGE,16,LINE));
            LinearLayout.LayoutParams stlp=new LinearLayout.LayoutParams(-1,dp(190));
            stlp.topMargin=dp(8);stlp.bottomMargin=dp(8);stage.setLayoutParams(stlp);
            VideoView vv=new VideoView(this);vv.setVisibility(View.GONE);
            stage.addView(vv,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));
            inlineVideos.add(vv);
            TextView play=tv("▶",30,UiTokens.ON_PRIMARY,true);play.setGravity(Gravity.CENTER);
            play.setBackground(bg(UiTokens.PRIMARY_ALPHA,999,0));
            FrameLayout.LayoutParams plp=new FrameLayout.LayoutParams(dp(72),dp(72),Gravity.CENTER);
            stage.addView(play,plp);
            TextView hint=tv("点这里播放视频",12.5f,UiTokens.ON_HEADER_SUB,true);hint.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams hlp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);
            hlp.bottomMargin=dp(6);stage.addView(hint,hlp);
            final boolean[] loaded={false};
            stage.setOnClickListener(v->{
                if(chatSelectMode)return;
                if(!loaded[0]){
                    loaded[0]=true;stopAudio(); // 同一时间只播一个
                    vv.setVisibility(View.VISIBLE);
                    hint.setText("正在加载…");
                    MediaController mc=new MediaController(this);mc.setAnchorView(vv);vv.setMediaController(mc);
                    vv.setVideoURI(Uri.parse(inlineUrl(url)),videoHeaders(url));
                    vv.setOnPreparedListener(mp->{play.setVisibility(View.GONE);hint.setVisibility(View.GONE);vv.start();});
                    vv.setOnErrorListener((mp,what,extra)->{hint.setVisibility(View.VISIBLE);
                        hint.setText("卡内播放失败，点「全屏播放」或下载");play.setVisibility(View.VISIBLE);loaded[0]=false;return true;});
                    vv.setOnCompletionListener(mp->{play.setVisibility(View.VISIBLE);hint.setVisibility(View.VISIBLE);hint.setText("播放完，点这里重播");loaded[0]=false;});
                }else if(vv.isPlaying()){vv.pause();play.setVisibility(View.VISIBLE);}
                else{stopAudio();vv.start();play.setVisibility(View.GONE);}
            });
            c.addView(stage);
        }else if(FilePreview.HTML.equals(kind)||FilePreview.SVG.equals(kind)){
            // 网页/SVG 动画卡内直接预览播放，不只显示文字；点开全屏。
            WebView wv=new WebView(this);
            wv.getSettings().setJavaScriptEnabled(true);
            wv.getSettings().setDomStorageEnabled(true);
            wv.getSettings().setLoadWithOverviewMode(true);
            wv.getSettings().setUseWideViewPort(true);
            wv.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
            wv.getSettings().setMediaPlaybackRequiresUserGesture(false);
            wv.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams wlp=new LinearLayout.LayoutParams(-1,dp(170));
            wlp.topMargin=dp(8);wlp.bottomMargin=dp(8);
            c.addView(wv,wlp);
            wv.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
                public void onViewAttachedToWindow(View v){}
                public void onViewDetachedFromWindow(View v){
                    pendingMediaLoads.remove(wv);
                    try{wv.stopLoading();wv.destroy();}catch(Exception ignored){}}});
            // 内嵌网页/SVG 进视口才加载，列表外几十个 WebView 不一起跑 JS 抢主线程
            if(!url.isEmpty())scheduleMediaLoad(wv,()->wv.loadUrl(inlineUrl(url),videoHeaders(url)));
        }else if("audio".equals(kind)){
            c.addView(audioUiRow(f));
        }
        TextView hintLine=tv(kindHint(kind),12,SUB,false);
        hintLine.setPadding(0,dp(2),0,dp(8));c.addView(hintLine);
        LinearLayout r=hbox();
        Button open=pill(openLabel(kind),VIOLET,UiTokens.ON_PRIMARY);
        open.setOnClickListener(v->openFile(f));
        Button down=pill("下载",INPUT,TEXT);down.setOnClickListener(v->downloadFile(f));
        Button copy=pill("复制链接",INPUT,TEXT);copy.setOnClickListener(v->{copyText(url);toast("链接已复制");});
        Button external=pill("外部打开",INPUT,TEXT);external.setOnClickListener(v->openWithSystem(f));
        r.addView(open,new LinearLayout.LayoutParams(0,dp(54),1));
        LinearLayout.LayoutParams l2=new LinearLayout.LayoutParams(0,dp(54),1);l2.leftMargin=dp(8);r.addView(down,l2);
        LinearLayout.LayoutParams l3=new LinearLayout.LayoutParams(0,dp(54),1);l3.leftMargin=dp(8);r.addView(copy,l3);
        LinearLayout.LayoutParams l4=new LinearLayout.LayoutParams(0,dp(54),1);l4.leftMargin=dp(8);r.addView(external,l4);
        c.addView(r);
        title.setOnClickListener(v->{if(!chatSelectMode)openFile(f);});
        hintLine.setOnClickListener(v->{if(!chatSelectMode)openFile(f);});
        return c;
    }
    void renderChatFull(){renderChatFull(false);}
    /** 增量渲染：按消息 id 复用气泡，只增删/移动变化项，刷新不闪不跳不丢。
     *  v2.9.23：隐藏页只标脏；只渲染可见聊天盒（旧版双盒重复渲染同一批气泡）；
     *  长历史限窗最近 CHAT_WINDOW 条，点顶部按钮扩窗看更早。 */
    void renderChatFull(boolean forceBottom){
        if(!PerfLogic.shouldRenderNow(section,"chat","discuss")){dirtyChat=true;return;}
        final int keepY=chatScroll==null?0:chatScroll.getScrollY();
        final boolean wasNearBottom=chatNearBottom;
        renderChatBox(chatBoxFull,"full",chatQuery);
        updateChatPartitionUi();
        // 只有已在底部或明确切会话/分区时才滚到底；上翻看历史保持位置
        if(chatQuery.isEmpty()&&(forceBottom||wasNearBottom))scrollChatBottom();
        else if(chatScroll!=null&&keepY>0)chatScroll.post(()->chatScroll.scrollTo(0,keepY));
    }
    void expandChatWindow(){
        final int keepY=chatScroll==null?0:chatScroll.getScrollY();
        final int oldH=chatBoxFull==null?0:chatBoxFull.getHeight();
        chatWindow+=PerfLogic.CHAT_WINDOW;
        renderChatBox(chatBoxFull,"full",chatQuery);
        if(chatScroll!=null)chatScroll.post(()->{
            int delta=(chatBoxFull==null?0:chatBoxFull.getHeight())-oldH;
            chatScroll.scrollTo(0,Math.max(0,keepY+delta));});
    }
    void renderChatBox(LinearLayout box,String prefix,String q){
        if(box==null)return;
        java.util.List<JSONObject> visible=new java.util.ArrayList<>();
        for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);if(m==null)continue;
            if(!visibleInCurrentPartition(m))continue;
            if(q!=null&&!q.isEmpty()){
                String display=memberDisplayName(m.optInt("member_id"),m.optString("name"));
                if(!(display+m.optString("name")+m.optString("body")).contains(q))continue;}
            visible.add(m);}
        java.util.List<View> desired=new java.util.ArrayList<>();
        java.util.Set<String> alive=new java.util.HashSet<>();
        int from=PerfLogic.windowStart(visible.size(),chatWindow);
        if(from>0){
            String key=prefix+":earlier";alive.add(key);
            String sig=dark+"|earlier|"+from;
            View cached=msgViewCache.get(key);
            if(cached==null||!sig.equals(msgViewSigs.get(key))){
                Button more=pill("显示更早消息（还有 "+from+" 条）",INPUT,VIOLET);
                more.setOnClickListener(v->expandChatWindow());
                LinearLayout wrap=new LinearLayout(this);wrap.setOrientation(LinearLayout.VERTICAL);
                wrap.setPadding(0,dp(4),0,dp(10));
                wrap.addView(more,new LinearLayout.LayoutParams(-1,dp(48)));
                cached=wrap;msgViewCache.put(key,cached);msgViewSigs.put(key,sig);
            }
            desired.add(cached);
        }
        for(int i=from;i<visible.size();i++){JSONObject m=visible.get(i);
            String display=memberDisplayName(m.optInt("member_id"),m.optString("name"));
            long id=m.optLong("id");
            String key=prefix+":"+id;alive.add(key);
            boolean picked=chatSelectMode&&chatSelected.contains(id);
            JSONObject f=m.optJSONObject("file");
            int hs=dark?1:0;hs=PerfLogic.mix(hs,display);hs=PerfLogic.mix(hs,clean(m,"created_at"));
            hs=PerfLogic.mix(hs,m.optString("body"));hs=PerfLogic.mix(hs,f==null?0:jsonHash(f));
            hs=PerfLogic.mix(hs,picked);hs=PerfLogic.mix(hs,chatSelectMode);
            hs=PerfLogic.mix(hs,clean(m,"reply_header"));hs=PerfLogic.mix(hs,clean(m,"task_name"));
            hs=PerfLogic.mix(hs,clean(m,"tracking_status"));hs=PerfLogic.mix(hs,m.optLong("task_id",0));
            hs=PerfLogic.mix(hs,String.valueOf(m.opt("wake_names")));
            hs=PerfLogic.mix(hs,String.valueOf(m.opt("tracking_counts")));
            hs=PerfLogic.mix(hs,clean(m,"mention_id"));hs=PerfLogic.mix(hs,clean(m,"assignee_name"));
            hs=PerfLogic.mix(hs,clean(m,"merged_closed_count"));
            String sig=String.valueOf(hs);
            View cached=msgViewCache.get(key);
            if(cached==null||!sig.equals(msgViewSigs.get(key))){
                cached=msgView(m,animateMsgIds.contains(id));
                msgViewCache.put(key,cached);msgViewSigs.put(key,sig);
            }
            desired.add(cached);
        }
        if(desired.isEmpty()){
            String hint=q!=null&&!q.isEmpty()?"没搜到"
                :ChatMode.emptyPartitionHint(currentPartition());
            String key=prefix+":empty";alive.add(key);
            String sig=dark+"|"+hint;
            View cached=msgViewCache.get(key);
            if(cached==null||!sig.equals(msgViewSigs.get(key))){
                cached=tv(hint,14,SUB,false);
                msgViewCache.put(key,cached);msgViewSigs.put(key,sig);
            }
            desired.add(cached);
        }
        java.util.Iterator<String> it=msgViewCache.keySet().iterator();
        while(it.hasNext()){String k=it.next();
            if(k.startsWith(prefix+":")&&!alive.contains(k)){
                it.remove();msgViewSigs.remove(k);}}
        reconcileList(box,desired);
    }
    // ---------- 共享区（v2.9.44）：项目 / 源码作品文件 / 谁在操作 / 成员在线 ----------
    void buildSharedPage(LinearLayout body){
        LinearLayout status=card();
        LinearLayout sh=hbox();
        sh.addView(tv("共享区状态",18,TEXT,true),new LinearLayout.LayoutParams(0,-2,1));
        sharedRefreshBtn=pill("刷新",VIOLET,UiTokens.ON_PRIMARY);
        sharedRefreshBtn.setOnClickListener(v->fetchShared(true));
        sh.addView(sharedRefreshBtn,new LinearLayout.LayoutParams(dp(96),dp(48)));
        status.addView(sh);
        sharedStatusView=tv("正在读取共享区…",13,SUB,false);
        sharedStatusView.setPadding(0,dp(6),0,0);status.addView(sharedStatusView);
        sharedSummaryView=tv("",13,VIOLET,true);
        sharedSummaryView.setPadding(0,dp(4),0,0);status.addView(sharedSummaryView);
        LinearLayout fr=hbox();LinearLayout.LayoutParams frlp=new LinearLayout.LayoutParams(-1,-2);
        frlp.topMargin=dp(10);
        sharedFilterAllBtn=pill("全部项目",INPUT,TEXT);
        sharedFilterAllBtn.setOnClickListener(v->{
            if(!sharedFilterProject.isEmpty()){sharedFilterProject="";
                sharedFileWindow=SharedArea.FILE_WINDOW;
                sharedActivityWindow=SharedArea.ACTIVITY_WINDOW;renderShared();}});
        fr.addView(sharedFilterAllBtn,new LinearLayout.LayoutParams(0,dp(48),1));
        status.addView(fr,frlp);
        LinearLayout kr=hbox();LinearLayout.LayoutParams krlp=new LinearLayout.LayoutParams(-1,-2);
        krlp.topMargin=dp(8);
        sharedKindAllBtn=pill("全部文件",INPUT,TEXT);
        sharedKindSourceBtn=pill("源码",INPUT,TEXT);
        sharedKindWorkBtn=pill("作品",INPUT,TEXT);
        sharedKindAllBtn.setOnClickListener(v->setSharedKind("all"));
        sharedKindSourceBtn.setOnClickListener(v->setSharedKind("source"));
        sharedKindWorkBtn.setOnClickListener(v->setSharedKind("work"));
        kr.addView(sharedKindAllBtn,new LinearLayout.LayoutParams(0,dp(48),1));
        LinearLayout.LayoutParams k2=new LinearLayout.LayoutParams(0,dp(48),1);k2.leftMargin=dp(8);
        kr.addView(sharedKindSourceBtn,k2);
        LinearLayout.LayoutParams k3=new LinearLayout.LayoutParams(0,dp(48),1);k3.leftMargin=dp(8);
        kr.addView(sharedKindWorkBtn,k3);
        status.addView(kr,krlp);
        body.addView(status);
        LinearLayout memCard2=card();
        sharedMemberTitle=ct("成员在线");memCard2.addView(sharedMemberTitle);
        HorizontalScrollView hsv=new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        sharedMemberBox=new LinearLayout(this);sharedMemberBox.setOrientation(LinearLayout.HORIZONTAL);
        sharedMemberBox.setPadding(0,dp(2),0,dp(2));
        hsv.addView(sharedMemberBox,new HorizontalScrollView.LayoutParams(-2,-2));
        memCard2.addView(hsv);body.addView(memCard2);
        LinearLayout projCard=card();
        sharedProjectTitle=ct("共享区项目");projCard.addView(sharedProjectTitle);
        sharedProjectBox=new LinearLayout(this);sharedProjectBox.setOrientation(LinearLayout.VERTICAL);
        projCard.addView(sharedProjectBox);body.addView(projCard);
        LinearLayout actCard=card();
        sharedActivityTitle=ct("谁在操作");actCard.addView(sharedActivityTitle);
        sharedActivityBox=new LinearLayout(this);sharedActivityBox.setOrientation(LinearLayout.VERTICAL);
        actCard.addView(sharedActivityBox);body.addView(actCard);
        LinearLayout fileCard2=card();
        sharedFileTitle=ct("源码 / 作品文件");fileCard2.addView(sharedFileTitle);
        sharedFileBox=new LinearLayout(this);sharedFileBox.setOrientation(LinearLayout.VERTICAL);
        fileCard2.addView(sharedFileBox);body.addView(fileCard2);
    }
    void setSharedKind(String kind){
        if(kind.equals(sharedFilterKind))return;
        sharedFilterKind=kind;sharedFileWindow=SharedArea.FILE_WINDOW;renderShared();}
    void fetchShared(boolean manual){
        if(token.isEmpty()){
            if(manual)toast("先填群主令牌");
            renderShared();return;}
        if(fetchingShared)return;
        fetchingShared=true;final int seq=++seqShared;
        renderShared(); // 只更新状态文字，行签名不变不重建
        Net.api(server(),token,"GET",SharedArea.ACTION,null,(d,e,ch)->{
            if(seq!=seqShared)return;
            fetchingShared=false;
            if(d!=null){
                SharedArea.Model m=SharedArea.parse(toPlain(d));
                if(m.state==SharedArea.OK){
                    sharedModel=m;sharedState=SharedArea.OK;sharedError="";
                    sharedLoadedOnce=true;sharedUpdatedAt=System.currentTimeMillis();
                    if(manual)toast("共享区已刷新");
                }else{
                    sharedState=m.state;
                    sharedError=sharedModel==null?m.message
                        :"刷新未成功，显示上次数据 · 将自动重试";
                }
            }else{
                String err=e==null?"":e;
                if(sharedModel==null){
                    sharedState=SharedArea.looksUndeployed(err)
                        ?SharedArea.WAITING:SharedArea.ERROR;
                    sharedError=SharedArea.friendlyMessage(sharedState,err);
                }else sharedError="刷新失败，显示上次数据 · 将自动重试";
            }
            renderShared();
        });
    }
    /** JSONObject/JSONArray 转纯 Map/List，交给 SharedArea 容错解析（可单测）。 */
    static Object toPlain(Object v){
        if(v==null||v==JSONObject.NULL)return null;
        if(v instanceof JSONObject){
            JSONObject o=(JSONObject)v;
            java.util.Map<String,Object> map=new java.util.LinkedHashMap<>();
            java.util.Iterator<String> it=o.keys();
            while(it.hasNext()){String k=it.next();map.put(k,toPlain(o.opt(k)));}
            return map;
        }
        if(v instanceof JSONArray){
            JSONArray a=(JSONArray)v;
            java.util.List<Object> list=new java.util.ArrayList<>();
            for(int i=0;i<a.length();i++)list.add(toPlain(a.opt(i)));
            return list;
        }
        return v;
    }
    void setTextIfChanged(TextView t,String s){
        if(t!=null&&!s.equals(t.getText().toString()))t.setText(s);}
    void styleSharedBtn(Button b,boolean sel){
        if(b==null)return;
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(
            dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),
            bg(sel?VIOLET:INPUT,999,0),bg(UiTokens.MASK,999,0)));
        b.setTextColor(sel?UiTokens.ON_PRIMARY:TEXT);
    }
    /** 行级增量对账：签名不变复用原 View，顺序不变不动容器，保滚动不跳屏。 */
    void reconcileShared(LinearLayout box,java.util.List<String> keys,
            java.util.Map<String,String> desiredSigs,
            java.util.Map<String,View> cache,java.util.Map<String,String> cacheSigs,
            java.util.function.Function<String,View> builder){
        if(box==null)return;
        java.util.Set<String> want=new java.util.HashSet<>(keys);
        java.util.Iterator<String> it=cache.keySet().iterator();
        boolean changed=false;
        while(it.hasNext()){String k=it.next();
            if(!want.contains(k)){it.remove();cacheSigs.remove(k);changed=true;}}
        for(String k:keys){
            String sig=desiredSigs.get(k);
            if(!cache.containsKey(k)||(sig==null?!cacheSigs.containsKey(k)
                    :!sig.equals(cacheSigs.get(k)))){
                View v=builder.apply(k);v.setTag(k);
                cache.put(k,v);cacheSigs.put(k,sig);changed=true;
            }
        }
        boolean orderOk=box.getChildCount()==keys.size();
        if(orderOk)for(int i=0;i<keys.size();i++)
            if(!keys.get(i).equals(box.getChildAt(i).getTag())){orderOk=false;break;}
        if(changed||!orderOk){
            box.removeAllViews();
            for(String k:keys)box.addView(cache.get(k));
        }
    }
    View sharedEmptyRow(String text){
        TextView t=tv(text,13.5f,SUB,false);
        t.setPadding(dp(4),dp(8),dp(4),dp(8));
        return t;
    }
    View sharedMoreRow(String text,Runnable onClick){
        Button b=pill(text,INPUT,VIOLET);
        b.setOnClickListener(v->onClick.run());
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(50));
        lp.topMargin=dp(2);b.setLayoutParams(lp);
        return b;
    }
    LinearLayout sharedRow(boolean selected){
        LinearLayout row=hbox();
        row.setPadding(dp(12),dp(10),dp(12),dp(10));
        int base=selected?UiTokens.selectedContainer(dark):INPUT;
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(
            dark?UiTokens.OVERLAY_ON_DARK:UiTokens.SCRIM),
            bg(base,16,LINE),bg(UiTokens.MASK,16,0)));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.bottomMargin=dp(8);row.setLayoutParams(lp);
        pressFx(row);
        return row;
    }
    void renderShared(){
        if(sharedBody==null)return;
        if(!SharedArea.SECTION.equals(section)){dirtyShared=true;return;}
        dirtyShared=false;
        long now=System.currentTimeMillis();
        final int keepY=sharedScroll!=null?sharedScroll.getScrollY():0;
        SharedArea.Model m=sharedModel;
        String status;
        if(token.isEmpty())status="先在中心页填群主令牌，共享区会自动读取项目、文件和成员动态。";
        else if(m!=null){
            String t=new java.text.SimpleDateFormat("HH:mm:ss",Locale.CHINA)
                .format(new java.util.Date(sharedUpdatedAt==0?now:sharedUpdatedAt));
            status=(fetchingShared?"正在刷新… · ":"")+"已更新 "+t+" · 每 3 秒自动刷新"
                +(sharedError.isEmpty()?"":"\n"+sharedError);
        }else if(fetchingShared)status="正在读取共享区…";
        else status=sharedError.isEmpty()
            ?SharedArea.friendlyMessage(SharedArea.WAITING,""):sharedError;
        setTextIfChanged(sharedStatusView,status);
        String summary=m==null?"":SharedArea.summary(m);
        setTextIfChanged(sharedSummaryView,summary);
        if(sharedSummaryView!=null)
            sharedSummaryView.setVisibility(summary.isEmpty()?View.GONE:View.VISIBLE);
        setTextIfChanged(sharedRefreshBtn,fetchingShared?"刷新中…":"刷新");
        if(sharedRefreshBtn!=null)sharedRefreshBtn.setEnabled(!fetchingShared);
        setTextIfChanged(sharedFilterAllBtn,sharedFilterProject.isEmpty()
            ?"全部项目":"筛选中："+sharedFilterProject+"  ✕ 点此看全部");
        String fsig=sharedFilterProject+"|"+sharedFilterKind+"|"+dark;
        if(!fsig.equals(sigSharedFilter)){
            sigSharedFilter=fsig;
            styleSharedBtn(sharedFilterAllBtn,!sharedFilterProject.isEmpty());
            styleSharedBtn(sharedKindAllBtn,"all".equals(sharedFilterKind));
            styleSharedBtn(sharedKindSourceBtn,"source".equals(sharedFilterKind));
            styleSharedBtn(sharedKindWorkBtn,"work".equals(sharedFilterKind));
        }
        String waitingHint=sharedState==SharedArea.WAITING
            ?"接口部署后这里会自动显示":"暂无数据";
        // 成员在线
        setTextIfChanged(sharedMemberTitle,"成员在线"+(m!=null&&!m.members.isEmpty()
            ?"  "+m.onlineCount()+"/"+m.members.size():""));
        {
            java.util.List<String> keys=new java.util.ArrayList<>();
            java.util.Map<String,String> sigs=new java.util.HashMap<>();
            java.util.Map<String,SharedArea.Member> byKey=new java.util.HashMap<>();
            if(m!=null)for(SharedArea.Member mem:m.members){
                String k=SharedArea.memberKey(mem);keys.add(k);
                sigs.put(k,SharedArea.memberSig(mem)+"|"+dark);byKey.put(k,mem);}
            if(keys.isEmpty()){keys.add("__empty__");sigs.put("__empty__",waitingHint);}
            reconcileShared(sharedMemberBox,keys,sigs,sharedMemberViews,sharedMemberSigs,
                k->byKey.containsKey(k)?sharedMemberChip(byKey.get(k))
                    :sharedEmptyRow(m==null?waitingHint:"暂无成员数据"));
        }
        // 项目
        setTextIfChanged(sharedProjectTitle,"共享区项目"
            +(m!=null&&!m.projects.isEmpty()?"  "+m.projects.size()+" 个":""));
        {
            java.util.List<String> keys=new java.util.ArrayList<>();
            java.util.Map<String,String> sigs=new java.util.HashMap<>();
            java.util.Map<String,SharedArea.Project> byKey=new java.util.HashMap<>();
            if(m!=null)for(SharedArea.Project p:m.projects){
                String k=SharedArea.projectKey(p);keys.add(k);
                sigs.put(k,SharedArea.projectSig(p,p.name.equals(sharedFilterProject),now)
                    +"|"+dark);byKey.put(k,p);}
            if(keys.isEmpty()){keys.add("__empty__");sigs.put("__empty__",waitingHint);}
            reconcileShared(sharedProjectBox,keys,sigs,sharedProjectViews,sharedProjectSigs,
                k->byKey.containsKey(k)?sharedProjectRow(byKey.get(k),now)
                    :sharedEmptyRow(m==null?waitingHint:"共享区还没有项目"));
        }
        // 谁在操作（活动流，最新在上）
        java.util.List<SharedArea.Activity> acts=SharedArea.filterActivity(m,sharedFilterProject);
        setTextIfChanged(sharedActivityTitle,"谁在操作"
            +(acts.isEmpty()?"":"  最近 "+acts.size()+" 条"));
        {
            java.util.List<String> keys=new java.util.ArrayList<>();
            java.util.Map<String,String> sigs=new java.util.HashMap<>();
            java.util.Map<String,SharedArea.Activity> byKey=new java.util.HashMap<>();
            int show=Math.min(acts.size(),sharedActivityWindow);
            for(int i=0;i<show;i++){SharedArea.Activity a=acts.get(i);
                String k=SharedArea.activityKey(a);keys.add(k);
                sigs.put(k,SharedArea.activitySig(a,now)+"|"+dark);byKey.put(k,a);}
            if(keys.isEmpty()){keys.add("__empty__");sigs.put("__empty__",waitingHint+sharedFilterProject);}
            else if(acts.size()>show){keys.add("__more__");
                sigs.put("__more__","act"+acts.size()+"|"+show);}
            final int remain=acts.size()-show;
            reconcileShared(sharedActivityBox,keys,sigs,sharedActivityViews,sharedActivitySigs,
                k->{
                    if(byKey.containsKey(k))return sharedActivityRow(byKey.get(k),now);
                    if("__more__".equals(k))return sharedMoreRow(
                        "显示更早动态（还有 "+remain+" 条）",
                        ()->{sharedActivityWindow+=SharedArea.ACTIVITY_WINDOW;renderShared();});
                    return sharedEmptyRow(m==null?waitingHint
                        :(sharedFilterProject.isEmpty()?"暂无操作动态"
                            :"该项目暂无操作动态"));
                });
        }
        // 源码 / 作品文件
        java.util.List<SharedArea.FileItem> files=
            SharedArea.filterFiles(m,sharedFilterProject,sharedFilterKind);
        setTextIfChanged(sharedFileTitle,"源码 / 作品文件"
            +(files.isEmpty()?"":"  "+files.size()+" 个"));
        {
            java.util.List<String> keys=new java.util.ArrayList<>();
            java.util.Map<String,String> sigs=new java.util.HashMap<>();
            java.util.Map<String,SharedArea.FileItem> byKey=new java.util.HashMap<>();
            int show=Math.min(files.size(),sharedFileWindow);
            for(int i=0;i<show;i++){SharedArea.FileItem f=files.get(i);
                String k=SharedArea.fileKey(f);keys.add(k);
                sigs.put(k,SharedArea.fileSig(f,now)+"|"+dark);byKey.put(k,f);}
            if(keys.isEmpty()){keys.add("__empty__");
                sigs.put("__empty__",waitingHint+sharedFilterProject+sharedFilterKind);}
            else if(files.size()>show){keys.add("__more__");
                sigs.put("__more__","file"+files.size()+"|"+show);}
            final int remain=files.size()-show;
            reconcileShared(sharedFileBox,keys,sigs,sharedFileViews,sharedFileSigs,
                k->{
                    if(byKey.containsKey(k))return sharedFileRow(byKey.get(k),now);
                    if("__more__".equals(k))return sharedMoreRow(
                        "显示更多文件（还有 "+remain+" 个）",
                        ()->{sharedFileWindow+=SharedArea.FILE_WINDOW;renderShared();});
                    return sharedEmptyRow(m==null?waitingHint:"没有符合筛选的文件");
                });
        }
        if(sharedScroll!=null&&keepY>0)
            sharedScroll.post(()->{if(sharedScroll.getScrollY()!=keepY)
                sharedScroll.scrollTo(0,keepY);});
    }
    View sharedMemberChip(SharedArea.Member mem){
        LinearLayout chip=hbox();
        chip.setPadding(dp(12),0,dp(12),0);
        chip.setBackground(bg(INPUT,999,LINE));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,dp(46));
        lp.rightMargin=dp(8);chip.setLayoutParams(lp);
        View dot=new View(this);
        int dotColor=mem.busy?UiTokens.WARNING
            :mem.online?UiTokens.SUCCESS:UiTokens.STATE_OFF;
        GradientDrawable dg=new GradientDrawable();
        dg.setShape(GradientDrawable.OVAL);dg.setColor(dotColor);
        dot.setBackground(dg);
        LinearLayout.LayoutParams dlp=new LinearLayout.LayoutParams(dp(10),dp(10));
        dlp.rightMargin=dp(7);chip.addView(dot,dlp);
        TextView name=tv(memberDisplayName(0,mem.name),13.5f,TEXT,true);
        name.setSingleLine(true);chip.addView(name);
        TextView st=tv(SharedArea.memberStatusLabel(mem),12,
            mem.busy?UiTokens.warningText(dark)
                :mem.online?UiTokens.tealText(dark):SUB,false);
        st.setSingleLine(true);st.setPadding(dp(6),0,0,0);chip.addView(st);
        chip.setContentDescription(mem.name+" "+SharedArea.memberStatusLabel(mem));
        return chip;
    }
    View sharedProjectRow(SharedArea.Project p,long now){
        boolean sel=p.name.equals(sharedFilterProject);
        LinearLayout row=sharedRow(sel);
        NavIconView ic=new NavIconView(this,"folder");
        ic.setIconColor(sel?VIOLET:SUB);
        LinearLayout.LayoutParams ilp=new LinearLayout.LayoutParams(dp(40),dp(40));
        ilp.rightMargin=dp(8);row.addView(ic,ilp);
        LinearLayout col=new LinearLayout(this);col.setOrientation(LinearLayout.VERTICAL);
        TextView name=tv(p.name,15,TEXT,true);
        name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        StringBuilder meta=new StringBuilder();
        if(p.fileCount>=0)meta.append("源码 ").append(p.fileCount);
        if(p.workCount>=0){if(meta.length()>0)meta.append(" · ");
            meta.append("作品 ").append(p.workCount);}
        String t=SharedArea.fmtTime(p.updatedAt,p.updatedMs,now);
        if(!t.isEmpty()){if(meta.length()>0)meta.append(" · ");
            meta.append("更新 ").append(t);}
        if(meta.length()==0)meta.append("点开只看这个项目");
        TextView mt=tv(meta.toString(),12.5f,SUB,false);
        mt.setSingleLine(true);mt.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(mt);
        row.addView(col,new LinearLayout.LayoutParams(0,-2,1));
        TextView tail=tv(sel?"筛选中":"›",sel?12.5f:18,sel?VIOLET:SUB,true);
        tail.setSingleLine(true);tail.setPadding(dp(8),0,0,0);row.addView(tail);
        row.setContentDescription("项目 "+p.name);
        row.setOnClickListener(v->{
            sharedFilterProject=sel?"":p.name;
            sharedFileWindow=SharedArea.FILE_WINDOW;
            sharedActivityWindow=SharedArea.ACTIVITY_WINDOW;
            renderShared();
            toast(sel?"已看全部项目":"只看项目："+p.name);
        });
        return row;
    }
    View sharedActivityRow(SharedArea.Activity a,long now){
        LinearLayout row=sharedRow(false);
        String who=a.who.isEmpty()?"成员":a.who;
        TextView avatar=tv(who.substring(0,1),15,UiTokens.ON_PRIMARY,true);
        avatar.setGravity(Gravity.CENTER);
        GradientDrawable ag=new GradientDrawable();ag.setShape(GradientDrawable.OVAL);
        ag.setColor(UiTokens.ACCENTS[SharedArea.accentIndex(who,UiTokens.ACCENTS.length)]);
        avatar.setBackground(ag);
        LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(dp(42),dp(42));
        alp.rightMargin=dp(10);row.addView(avatar,alp);
        LinearLayout col=new LinearLayout(this);col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout line1=hbox();
        TextView name=tv(memberDisplayName(0,who),14.5f,TEXT,true);
        name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
        line1.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        TextView act=tv(SharedArea.actionLabel(a.action),12.5f,VIOLET,true);
        act.setSingleLine(true);act.setPadding(dp(8),0,0,0);line1.addView(act);
        col.addView(line1);
        String target=a.path.isEmpty()?a.project:a.path;
        if(!target.isEmpty()){
            TextView tp=tv(target,13,SUB,false);
            tp.setSingleLine(true);tp.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            tp.setPadding(0,dp(2),0,0);col.addView(tp);
        }
        if(!a.detail.isEmpty()){
            TextView dt=tv(a.detail,12.5f,SUB,false);
            dt.setMaxLines(2);dt.setEllipsize(TextUtils.TruncateAt.END);
            dt.setPadding(0,dp(2),0,0);col.addView(dt);
        }
        row.addView(col,new LinearLayout.LayoutParams(0,-2,1));
        String t=SharedArea.fmtTime(a.at,a.atMs,now);
        if(!t.isEmpty()){
            TextView tt=tv(t,12,SUB,false);
            tt.setSingleLine(true);tt.setPadding(dp(8),0,0,0);row.addView(tt);
        }
        row.setContentDescription(who+" "+SharedArea.actionLabel(a.action)+" "+target);
        row.setOnClickListener(v->showSharedActivityDetail(a));
        return row;
    }
    void showSharedActivityDetail(SharedArea.Activity a){
        StringBuilder sb=new StringBuilder();
        sb.append("成员：").append(memberDisplayName(0,a.who.isEmpty()?"成员":a.who)).append("\n");
        sb.append("动作：").append(SharedArea.actionLabel(a.action));
        if(!a.action.isEmpty()&&!a.action.equals(SharedArea.actionLabel(a.action)))
            sb.append("（").append(a.action).append("）");
        sb.append("\n");
        if(!a.project.isEmpty())sb.append("项目：").append(a.project).append("\n");
        if(!a.path.isEmpty())sb.append("文件：").append(a.path).append("\n");
        String t=a.at.isEmpty()?"":a.at;
        if(!t.isEmpty())sb.append("时间：").append(t).append("\n");
        if(!a.detail.isEmpty())sb.append("说明：").append(a.detail);
        AlertDialog.Builder b=new AlertDialog.Builder(this,dlgTheme())
            .setTitle("操作动态").setMessage(sb.toString().trim())
            .setNegativeButton("关闭",null);
        if(!a.path.isEmpty())b.setPositiveButton("复制路径",
            (d,w)->{copyText(a.path);toast("路径已复制");});
        b.show();
    }
    View sharedFileRow(SharedArea.FileItem f,long now){
        LinearLayout row=sharedRow(false);
        int chipBg="source".equals(f.kind)?UiTokens.primaryContainer(dark)
            :"work".equals(f.kind)?UiTokens.tealChip(dark)
            :UiTokens.surfaceContainerHigh(dark);
        int chipFg="source".equals(f.kind)?UiTokens.onPrimaryContainer(dark)
            :"work".equals(f.kind)?UiTokens.onTealChip(dark):TEXT;
        TextView chip=tv(SharedArea.kindLabel(f.kind),12.5f,chipFg,true);
        chip.setGravity(Gravity.CENTER);chip.setSingleLine(true);
        chip.setBackground(bg(chipBg,999,0));
        LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(dp(54),dp(38));
        clp.rightMargin=dp(10);row.addView(chip,clp);
        LinearLayout col=new LinearLayout(this);col.setOrientation(LinearLayout.VERTICAL);
        TextView name=tv(f.name.isEmpty()?f.path:f.name,14.5f,TEXT,true);
        name.setSingleLine(true);name.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(name);
        if(!f.path.equals(f.name)){
            TextView tp=tv(f.path,12.5f,SUB,false);
            tp.setSingleLine(true);tp.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            tp.setPadding(0,dp(2),0,0);col.addView(tp);
        }
        StringBuilder meta=new StringBuilder();
        if(!f.project.isEmpty())meta.append(f.project);
        if(!f.owner.isEmpty()){if(meta.length()>0)meta.append(" · ");
            meta.append(memberDisplayName(0,f.owner));}
        String size=SharedArea.fmtSize(f.size);
        if(!size.isEmpty()){if(meta.length()>0)meta.append(" · ");meta.append(size);}
        String t=SharedArea.fmtTime(f.modifiedAt,f.modifiedMs,now);
        if(!t.isEmpty()){if(meta.length()>0)meta.append(" · ");meta.append(t);}
        if(meta.length()>0){
            TextView mt=tv(meta.toString(),12.5f,SUB,false);
            mt.setSingleLine(true);mt.setEllipsize(TextUtils.TruncateAt.END);
            mt.setPadding(0,dp(2),0,0);col.addView(mt);
        }
        row.addView(col,new LinearLayout.LayoutParams(0,-2,1));
        TextView tail=tv("›",18,SUB,true);
        tail.setPadding(dp(8),0,0,0);row.addView(tail);
        row.setContentDescription(SharedArea.kindLabel(f.kind)+" "+f.path);
        row.setOnClickListener(v->showSharedFileDetail(f));
        return row;
    }
    void showSharedFileDetail(SharedArea.FileItem f){
        StringBuilder sb=new StringBuilder();
        sb.append("类型：").append(SharedArea.kindLabel(f.kind)).append("\n");
        if(!f.project.isEmpty())sb.append("项目：").append(f.project).append("\n");
        sb.append("路径：").append(f.path).append("\n");
        if(!f.owner.isEmpty())
            sb.append("归属：").append(memberDisplayName(0,f.owner)).append("\n");
        String size=SharedArea.fmtSize(f.size);
        if(!size.isEmpty())sb.append("大小：").append(size).append("\n");
        if(!f.modifiedAt.isEmpty())sb.append("修改：").append(f.modifiedAt);
        new AlertDialog.Builder(this,dlgTheme())
            .setTitle(f.name.isEmpty()?f.path:f.name)
            .setMessage(sb.toString().trim())
            .setPositiveButton("复制路径",(d,w)->{copyText(f.path);toast("路径已复制");})
            .setNegativeButton("关闭",null).show();
    }
    void renderFiles(){
        if(fileBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"files")){dirtyFiles=true;return;}
        java.util.List<JSONObject> files=new java.util.ArrayList<>();
        int h=fileWindow;
        for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);
            JSONObject f=m==null?null:m.optJSONObject("file");
            if(f!=null){files.add(f);h=PerfLogic.mix(h,f.optInt("id"));h=PerfLogic.mix(h,fileUrl(f));}}
        String sig=String.valueOf(h);
        if(sig.equals(sigFiles))return;sigFiles=sig;
        pauseInlineVideos();
        fileBox.removeAllViews();int n=0;
        int from=PerfLogic.windowStart(files.size(),fileWindow);
        for(int i=files.size()-1;i>=from;i--){fileBox.addView(fileCard(files.get(i)));n++;}
        if(from>0){
            Button more=pill("显示更早文件（还有 "+from+" 个）",INPUT,VIOLET);
            more.setOnClickListener(v->{fileWindow+=PerfLogic.FILE_WINDOW;sigFiles="";renderFiles();});
            LinearLayout.LayoutParams mlp=new LinearLayout.LayoutParams(-1,dp(50));mlp.topMargin=dp(8);
            fileBox.addView(more,mlp);
        }
        if(n==0)fileBox.addView(tv("暂无文件",14,SUB,false));
        checkVisibleMediaLoads();
    }
    void renderTasks(){
        if(taskBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"tasks")){dirtyTasks=true;return;}
        String sig=String.valueOf(jsonArrayHash(tasks));if(sig.equals(sigTasks))return;sigTasks=sig;
        taskBox.removeAllViews();
        int pend=0,doing=0,done=0,failed=0,blocked=0;
        for(int i=0;i<tasks.length();i++){JSONObject t=tasks.optJSONObject(i);if(t==null)continue;
            String st=t.optString("status");if("done".equals(st)||"completed".equals(st))done++;else if("doing".equals(st))doing++;else if("failed".equals(st))failed++;else if("blocked".equals(st))blocked++;else pend++;}
        taskBox.addView(tv("进度看板：待接 "+pend+" · 进行中 "+doing+" · 阻塞 "+blocked+" · 已完成 "+done+" · 失败 "+failed,14,VIOLET,true));
        if(tasks.length()==0){taskBox.addView(tv("暂无任务",14,SUB,false));return;}
        for(int i=0;i<tasks.length();i++){JSONObject t=tasks.optJSONObject(i);if(t==null)continue;
            LinearLayout c=new LinearLayout(this);c.setOrientation(LinearLayout.VERTICAL);c.setPadding(dp(12),dp(8),dp(12),dp(8));
            c.setBackground(bg(INPUT,16,LINE));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);c.setLayoutParams(lp);
            c.addView(tv("#"+t.optInt("id")+" "+t.optString("title"),15,TEXT,true));
            c.addView(tv((clean(t,"assignee_name").isEmpty()?"未指派":memberDisplayName(t.optInt("assignee_id"),clean(t,"assignee_name")))+" · "+t.optString("status"),12.5f,SUB,false));
            String acc=clean(t,"acceptance");if(!acc.isEmpty())c.addView(tv("验收标准："+acc,13,SUB,false));
            String blk=clean(t,"blocked_reason");if(!blk.isEmpty())c.addView(tv("⛔ 阻塞："+blk,13,UiTokens.DANGER,false));
            String res=t.optString("result");if(!res.isEmpty()&&!"null".equals(res))c.addView(tv(res,14,TEXT,false));
            LinearLayout row=hbox();row.setPadding(0,dp(6),0,0);
            Button replyB=pill("回复任务",VIOLET,UiTokens.ON_PRIMARY);replyB.setOnClickListener(v->replyToTask(t));
            Button blkB=pill("标记阻塞",INPUT,TEXT);blkB.setOnClickListener(v->showBlockTask(t));
            Button reB=pill("转派",UiTokens.TEAL,UiTokens.ON_PRIMARY);reB.setOnClickListener(v->showReassignTask(t));
            row.addView(replyB,new LinearLayout.LayoutParams(0,dp(48),1));
            LinearLayout.LayoutParams bl=new LinearLayout.LayoutParams(0,dp(48),1);bl.leftMargin=dp(8);row.addView(blkB,bl);
            LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(0,dp(48),1);rl.leftMargin=dp(8);row.addView(reB,rl);
            c.addView(row);
            taskBox.addView(c);}
    }
    void showBlockTask(JSONObject t){
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);f.setPadding(dp(20),dp(8),dp(20),0);
        EditText in=dlg(new EditText(this));in.setHint("阻塞原因");in.setTextColor(TEXT);in.setMinLines(2);f.addView(in);
        new AlertDialog.Builder(this,dlgTheme()).setTitle("标记阻塞 · "+t.optString("title")).setView(f)
            .setPositiveButton("标记", (d,w)->{JSONObject b=new JSONObject();try{b.put("id",t.optInt("id"));b.put("status","blocked");b.put("blocked_reason",in.getText().toString().trim());}catch(Exception ignored){}
                Net.api(server(),token,"POST","task_update",b,(dd,e,ch)->{if(dd!=null&&dd.optBoolean("ok")){toast("已标记阻塞");sigTasks="";fetchTasks();}else err(dd,e,ch);});})
            .setNegativeButton("取消",null).show();}
    void showReassignTask(JSONObject t){
        java.util.List<JSONObject> ms=new java.util.ArrayList<>();java.util.List<String> ns=new java.util.ArrayList<>();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);if(isVisibleMember(m)&&!"admin".equals(m.optString("role"))){ms.add(m);ns.add(clean(m,"name"));}}
        new AlertDialog.Builder(this,dlgTheme()).setTitle("转派 · "+t.optString("title"))
            .setItems(ns.toArray(new String[0]),(d,w)->{JSONObject b=new JSONObject();try{b.put("id",t.optInt("id"));b.put("assignee_id",ms.get(w).optInt("id"));}catch(Exception ignored){}
                Net.api(server(),token,"POST","task_reassign",b,(dd,e,ch)->{if(dd!=null&&dd.optBoolean("ok")){toast("已转派给"+ns.get(w));sigTasks="";fetchTasks();}else err(dd,e,ch);});}).show();}
    void renderMemory(){
        if(memBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"memory")){dirtyMemory=true;return;}
        String sig=String.valueOf(jsonArrayHash(memory));if(sig.equals(sigMem))return;sigMem=sig;
        memBox.removeAllViews();
        if(memory.length()==0){memBox.addView(tv("暂无群记忆。群里说「记住…」自动存。",14,SUB,false));return;}
        memBox.addView(tv("📌 Tier1 钉选长期记忆每次必带成员 · Tier2 讨论结论自动摘要 · Tier3 最近聊天滑动窗口",12.5f,SUB,false));
        for(int i=0;i<memory.length();i++){JSONObject m=memory.optJSONObject(i);if(m==null)continue;
            LinearLayout row=hbox();row.setPadding(0,dp(4),0,dp(4));
            boolean pinned=m.optInt("pinned")==1;
            row.addView(tv((pinned?"📌 ":"· ")+m.optString("content"),14,TEXT,false),new LinearLayout.LayoutParams(0,-2,1));
            Button pin=pill(pinned?"取消钉选":"钉选",pinned?VIOLET:INPUT,pinned?UiTokens.ON_PRIMARY:TEXT);
            pin.setOnClickListener(v->{JSONObject b=new JSONObject();try{b.put("id",m.optInt("id"));b.put("pinned",!pinned);}catch(Exception ignored){}
                Net.api(server(),token,"POST","memory_pin",b,(dd,e,ch)->{if(dd!=null&&dd.optBoolean("ok")){toast(pinned?"已取消钉选":"已钉选为长期记忆");sigMem="";fetchMemory();}else err(dd,e,ch);});});
            LinearLayout.LayoutParams pl=new LinearLayout.LayoutParams(dp(96),dp(48));pl.leftMargin=dp(8);row.addView(pin,pl);
            memBox.addView(row);}
    }
    String chatText(){StringBuilder sb=new StringBuilder();
        for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);if(m!=null)
            sb.append(m.optString("created_at")).append(" ").append(m.optString("name")).append("：").append(m.optString("body")).append("\n");}
        return sb.toString();}
    String memText(){StringBuilder sb=new StringBuilder();
        for(int i=0;i<memory.length();i++){JSONObject m=memory.optJSONObject(i);if(m!=null)sb.append("· ").append(m.optString("content")).append("\n");}
        return sb.toString();}
    void exportText(String title,String text){
        new AlertDialog.Builder(this,dlgTheme()).setTitle(title).setMessage(text.isEmpty()?"暂无内容":text.substring(0,Math.min(2000,text.length())))
            .setPositiveButton("复制全部",(d,w)->{copyText(text);toast("已复制");})
            .setNeutralButton("分享",(d,w)->{Intent it=new Intent(Intent.ACTION_SEND);it.setType("text/plain");it.putExtra(Intent.EXTRA_TEXT,text);
                startActivity(Intent.createChooser(it,title));})
            .setNegativeButton("关闭",null).show();
    }
    void copyText(String s){android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("center",s));}
    void notifyUser(String title,String body){
        try{NotificationManager nm=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            if(Build.VERSION.SDK_INT>=26)nm.createNotificationChannel(new NotificationChannel("center","Muse中心",NotificationManager.IMPORTANCE_DEFAULT));
            Notification.Builder b=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,"center"):new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title).setContentText(body).setAutoCancel(true);
            nm.notify(notifyId++,b.build());}catch(Exception ignored){}
    }
    void setDuty(JSONObject m){
        String[] duties={"项目经理","技术部长","技术组","测试兼检验员","助理验收汇总","开发","测试","查资料","写文档","做作品","机动","官方连接·Jarvis转发"};
        new AlertDialog.Builder(this,dlgTheme()).setTitle(m.optString("name")+" 的分工").setItems(duties,(d,w)->{
            JSONObject body=new JSONObject();try{body.put("id",m.optInt("id"));body.put("duty",duties[w]);}catch(Exception ignored){}
            Net.api(server(),token,"POST","set_duty",body,(dd,e,ch)->{
                if(dd!=null&&dd.optBoolean("ok")){toast("分工已同步");sigMembers="";fetchMembers();
                    if(!duties[w].contains("官方连接"))sendMiscChat("@"+m.optString("name")+" 你的分工定为："+duties[w]+"，记住并按分工接活。",null,null);}
                else err(dd,e,ch);});
        }).show();
    }
    void showSchedule(){
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);f.setPadding(dp(20),dp(8),dp(20),0);
        EditText mins=dlg(new EditText(this));mins.setHint("几分钟后（如 30）");mins.setInputType(InputType.TYPE_CLASS_NUMBER);mins.setTextColor(TEXT);f.addView(mins);
        EditText cmd=dlg(new EditText(this));cmd.setHint("到点执行的指令");cmd.setTextColor(TEXT);cmd.setMinLines(2);f.addView(cmd);
        new AlertDialog.Builder(this,dlgTheme()).setTitle("定时任务（App开着时到点自动发）").setView(f)
            .setPositiveButton("设定",(d,w)->{long m=30;try{m=Long.parseLong(mins.getText().toString().trim());}catch(Exception ignored){}
                String c=cmd.getText().toString().trim();if(c.isEmpty())return;
                sendMiscChat("定时任务已设定："+m+"分钟后执行「"+c+"」，先确认收到。",null,null);
                handler.postDelayed(()->{sendMiscChat("定时任务到点，执行："+c,null,null);notifyUser("定时任务","已发送："+c);},m*60000);
                toast(m+"分钟后自动发送");})
            .setNegativeButton("取消",null).show();
    }
    void showVote(){showVote("","");}
    void showVote(String q0,String o0){
        LinearLayout f=new LinearLayout(this);f.setOrientation(LinearLayout.VERTICAL);f.setPadding(dp(20),dp(8),dp(20),0);
        EditText q=dlg(new EditText(this));q.setHint("投票问题");q.setText(q0);q.setTextColor(TEXT);f.addView(q);
        EditText opts=dlg(new EditText(this));opts.setHint("选项，逗号分隔（如 方案A,方案B）");opts.setText(o0);opts.setTextColor(TEXT);f.addView(opts);
        new AlertDialog.Builder(this,dlgTheme()).setTitle("投票表决").setView(f)
            .setPositiveButton("发起",(d,w)->{String qq=q.getText().toString().trim(),oo=opts.getText().toString().trim();
                sendMiscChat("投票表决："+qq+" 选项："+oo+"。每人只回一句「投票：选项X」+一句理由。",null,()->showVote(qq,oo));})
            .setNegativeButton("取消",null).show();
    }
    void showSplit(){showSplit(false);}
    void showSplit(boolean projectMode){
        if(token.isEmpty()){toast("先填群主令牌");return;}
        LinearLayout w=new LinearLayout(this);w.setOrientation(LinearLayout.VERTICAL);w.setPadding(dp(20),dp(8),dp(20),0);
        TextView note=tv(SplitFlow.DIALOG_NOTE,13,SUB,false);
        note.setPadding(0,0,0,dp(10));w.addView(note);
        EditText in=dlg(new EditText(this));in.setHint("写清需求、目标和限制…");in.setTextColor(TEXT);in.setMinLines(4);in.setGravity(Gravity.TOP);
        w.addView(in,new LinearLayout.LayoutParams(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(this,dlgTheme()).setTitle(SplitFlow.DIALOG_TITLE).setView(w)
            .setPositiveButton(SplitFlow.SUBMIT_BUTTON,null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(d->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String demand=in.getText().toString().trim();
            if(demand.isEmpty()){toast("先写需求");in.requestFocus();return;}
            JSONObject body=new JSONObject();try{body.put("body",demand);}catch(Exception ignored){}
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            Net.api(server(),token,"POST","split_request",body,(dd,e,ch)->{
                if(dd!=null&&dd.optBoolean("ok")){
                    dialog.dismiss();
                    String target=SplitFlow.ownerLabel(clean(dd,"target_name"));
                    toast("已交给 "+target+" 拆分安排，进度在本页");showPage(projectMode?"projectTasks":"split");
                    JSONObject sp=dd.optJSONObject("split");
                    if(sp!=null){JSONArray ns=new JSONArray();ns.put(sp);
                        for(int i=0;i<splits.length();i++)if(splits.optJSONObject(i)!=null&&splits.optJSONObject(i).optInt("id")!=sp.optInt("id"))ns.put(splits.optJSONObject(i));
                        splits=ns;sigSplits="";renderSplits();sigProjectTasks="";renderProjectTasks();
                        }
                    fetchSplits();
                }else{
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);err(dd,e,ch);
                }
            });
        }));
        dialog.show();in.requestFocus();
    }
    void showNotice(){showNotice("");}
    void showNotice(String prefill){
        EditText in=dlg(new EditText(this));in.setHint("公告内容");in.setText(prefill);in.setTextColor(TEXT);in.setMinLines(2);
        LinearLayout w=new LinearLayout(this);w.setPadding(dp(20),dp(8),dp(20),0);w.addView(in,new LinearLayout.LayoutParams(-1,-2));
        new AlertDialog.Builder(this,dlgTheme()).setTitle("群公告（同步存群记忆）").setView(w)
            .setPositiveButton("发布",(d,ww)->{String c=in.getText().toString().trim();if(c.isEmpty())return;
                sendMiscChat("📌 群公告："+c+"。记住这条公告。",null,()->showNotice(c));
                JSONObject body=new JSONObject();try{body.put("content","群公告："+c);body.put("category","decision");}catch(Exception ignored){}
                Net.api(server(),token,"POST","remember",body,(dd,e,ch)->fetchMemory());})
            .setNegativeButton("取消",null).show();
    }
    void toast(String s){Toast.makeText(this,s,Toast.LENGTH_SHORT).show();}

    // ---------- 本地群聊（叠号）：账号都在本机，与服务器群聊分开 ----------
    JSONArray localAccounts(){
        String raw=prefs().getString("accounts","[]");
        if(raw!=null&&raw.equals(localAccountsRaw)&&localAccountsCache!=null)return localAccountsCache;
        try{localAccountsCache=new JSONArray(raw==null?"[]":raw);}
        catch(Exception e){localAccountsCache=new JSONArray();}
        localAccountsRaw=raw;return localAccountsCache;}
    void buildLocalPage(LinearLayout body){
        // 顶部额度自动汇总条（数据来自账号卡，叠话/账号页打开时自动读取更新）
        LinearLayout qc=card();qc.setPadding(dp(12),dp(8),dp(12),dp(8));
        localQuotaBar=tv("额度汇总：—",12.5f,TEXT,true);localQuotaBar.setSingleLine(true);localQuotaBar.setEllipsize(android.text.TextUtils.TruncateAt.END);qc.addView(localQuotaBar);
        Button quad=pill("叠话（多账号同屏对话）",VIOLET,UiTokens.ON_PRIMARY);
        quad.setOnClickListener(v->startActivity(new Intent(this,QuadActivity.class)));
        LinearLayout.LayoutParams qlp=new LinearLayout.LayoutParams(-1,dp(48));qlp.topMargin=dp(8);qc.addView(quad,qlp);
        body.addView(qc);
        LinearLayout c=card();c.setPadding(dp(12),dp(8),dp(12),dp(10));
        c.addView(tv("账号都在本机隔离槽位。选成员发一句话，自动依次打开各账号隔离页注入并返回，不用手动逐个点；找不到发送按钮会预填明示。",12,SUB,false));
        localMemberBox=new LinearLayout(this);localMemberBox.setOrientation(LinearLayout.VERTICAL);c.addView(localMemberBox);
        LinearLayout mr=hbox();mr.setPadding(0,dp(6),0,0);
        Button all=pill("全选",INPUT,TEXT);all.setOnClickListener(v->{JSONArray a=localAccounts();localSelected.clear();
            for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x!=null)localSelected.add(x.optLong("id"));}renderLocalGroup();});
        Button clr=pill("清空",INPUT,TEXT);clr.setOnClickListener(v->{localSelected.clear();renderLocalGroup();});
        Button tog=pill(localAutoSend?"自动发送 开":"自动发送 关",localAutoSend?VIOLET:INPUT,localAutoSend?UiTokens.ON_PRIMARY:TEXT);
        tog.setOnClickListener(v->{localAutoSend=!localAutoSend;build();showPage("local");});
        mr.addView(all,new LinearLayout.LayoutParams(0,dp(44),1));
        LinearLayout.LayoutParams l2=new LinearLayout.LayoutParams(0,dp(44),1);l2.leftMargin=dp(8);mr.addView(clr,l2);
        LinearLayout.LayoutParams l3=new LinearLayout.LayoutParams(0,dp(44),1.4f);l3.leftMargin=dp(8);mr.addView(tog,l3);
        c.addView(mr);
        LinearLayout modes=hbox();modes.setPadding(0,dp(6),0,0);
        for(int i=0;i<ChatMode.ALL.length;i++){final String[] mo=ChatMode.ALL[i];boolean sel=mo[0].equals(chatMode);
            Button b=pill(mo[1],sel?VIOLET:INPUT,sel?UiTokens.ON_PRIMARY:TEXT);b.setTextSize(UiTokens.textSize(13f));
            b.setOnClickListener(v->{if(!mo[0].equals(chatMode))discussionStarted=false;chatMode=mo[0];build();showPage("local");}); // 本地叠号模式不写服务器会话存档，回聊天页由kind守卫校正
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(44),1);if(i>0)lp.leftMargin=dp(5);modes.addView(b,lp);}
        c.addView(modes);body.addView(c);
        // 汇总折叠
        LinearLayout lc=card();lc.setPadding(dp(12),dp(8),dp(12),dp(8));
        Button fold=pill(localLogOpen?"本地群汇总 ▾（点收起）":"本地群汇总 ▸（点展开）",INPUT,TEXT);
        fold.setOnClickListener(v->{localLogOpen=!localLogOpen;build();showPage("local");});
        lc.addView(fold,new LinearLayout.LayoutParams(-1,dp(44)));
        localLogBox=new LinearLayout(this);localLogBox.setOrientation(LinearLayout.VERTICAL);
        localLogBox.setVisibility(localLogOpen?View.VISIBLE:View.GONE);lc.addView(localLogBox);
        body.addView(lc);
        // 输入固定底部（不随滚动）
        localBottom=new LinearLayout(this);localBottom.setOrientation(LinearLayout.HORIZONTAL);
        localBottom.setGravity(Gravity.CENTER_VERTICAL);localBottom.setPadding(dp(10),dp(8),dp(10),dp(10));
        localBottom.setBackground(bg(CARD,0,LINE));
        localInput=new EditText(this);localInput.setHint("");
        localInput.setTextColor(TEXT);localInput.setHintTextColor(SUB);localInput.setTextSize(UiTokens.textSize(14));
        localInput.setPadding(dp(14),dp(8),dp(14),dp(8));localInput.setBackground(bg(INPUT,16,LINE));
        localInput.setSingleLine(false);localInput.setMaxLines(3);if(!localDraft.isEmpty())localInput.setText(localDraft);
        localBottom.addView(localInput,new LinearLayout.LayoutParams(0,dp(48),1));
        Button read=pill("读回复",INPUT,TEXT);read.setOnClickListener(v->sendLocalGroup(true));
        LinearLayout.LayoutParams rl=new LinearLayout.LayoutParams(dp(72),dp(48));rl.leftMargin=dp(8);localBottom.addView(read,rl);
        Button send=pill("发送",VIOLET,UiTokens.ON_PRIMARY);send.setOnClickListener(v->sendLocalGroup(false));
        LinearLayout.LayoutParams sl=new LinearLayout.LayoutParams(dp(72),dp(48));sl.leftMargin=dp(8);localBottom.addView(send,sl);
    }
    void renderLocalGroup(){
        if(localMemberBox==null)return;
        if(!PerfLogic.shouldRenderNow(section,"local")){dirtyLocal=true;return;}
        localMemberBox.removeAllViews();
        JSONArray a=localAccounts();
        if(localQuotaBar!=null){int tot=0,cnt=0;double ex=0;StringBuilder sb=new StringBuilder("额度汇总（手动读后更新）：");
            for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
                int u=x.optInt("used",-1);if(u>=0){tot+=u;cnt++;}
                ex+=x.optDouble("extra",0);}
            sb.append(cnt>0?("已读"+cnt+"号 · 共"+a.length()+"号 · 百分比按周+赠送总额"):"暂无数据，去首页成员卡点读额度");
            if(ex>0)sb.append(" · 额外合计").append(ex==Math.floor(ex)?String.valueOf((long)ex):String.valueOf(ex)).append("亿");
            localQuotaBar.setText(sb.toString());}
        if(a.length()==0){localMemberBox.addView(tv("还没有账号卡。点上方叠话里的「＋账号」新增，或去「更多 → 账号看板」建卡并登录各账号。",13,SUB,false));}
        for(int i=0;i<a.length();i++){final JSONObject x=a.optJSONObject(i);if(x==null)continue;
            long id=x.optLong("id");int slot=x.optInt("slot",0);boolean sel=localSelected.contains(id);
            LinearLayout row=hbox();row.setGravity(Gravity.CENTER_VERTICAL);row.setPadding(0,dp(3),0,dp(3));
            TextView av=tv(x.optString("name").isEmpty()?"?":x.optString("name").substring(0,1),14,UiTokens.ON_PRIMARY,true);
            av.setGravity(Gravity.CENTER);av.setBackground(bg(VIOLET,18,0));
            row.addView(av,new LinearLayout.LayoutParams(dp(36),dp(36)));
            LinearLayout mid=new LinearLayout(this);mid.setOrientation(LinearLayout.VERTICAL);mid.setPadding(dp(10),0,dp(6),0);
            mid.addView(tv(x.optString("name")+" · 槽位"+slot,13.5f,TEXT,sel));
            int u=x.optInt("used",-1);double ex=x.optDouble("extra",0);long rs=x.optLong("reset",0);
            String q=(u>=0?QuotaMath.line(u,x.optDouble("weekly_yi",0),ex):"额度未知")
                +(rs>0?(" · 重置"+new java.text.SimpleDateFormat("MM-dd",Locale.CHINA).format(new java.util.Date(rs))):"")
                +(x.optString("proxy").isEmpty()?"":" · 代理");
            mid.addView(tv(q,11,SUB,false));
            row.addView(mid,new LinearLayout.LayoutParams(0,-2,1));
            Button b=pill(sel?"开":"关",sel?VIOLET:INPUT,sel?UiTokens.ON_PRIMARY:TEXT);
            b.setOnClickListener(v->{if(localSelected.contains(id))localSelected.remove(id);else localSelected.add(id);renderLocalGroup();});
            row.addView(b,new LinearLayout.LayoutParams(dp(56),dp(40)));
            localMemberBox.addView(row);}
        if(localLogBox!=null){localLogBox.removeAllViews();boolean any=false;
            for(int slot=1;slot<=10;slot++){
                try{java.io.File f=new java.io.File(getFilesDir(),"localgroup_slot"+slot+".txt");
                    if(!f.exists())continue;any=true;
                    byte[] buf=new byte[(int)Math.min(f.length(),6000)];
                    java.io.FileInputStream is=new java.io.FileInputStream(f);int n=is.read(buf);is.close();
                    localLogBox.addView(tv(new String(buf,0,Math.max(n,0),"UTF-8"),12.5f,SUB,false));
                }catch(Exception ignored){}}
            if(!any)localLogBox.addView(tv("暂无。发送或读回复后，各账号结果汇总在这里。",12.5f,SUB,false));}
    }
    void sendLocalGroup(boolean readReply){
        String t=localInput==null?"":localInput.getText().toString().trim();
        if(!readReply&&t.isEmpty()){toast("先输入要发的话");return;}
        JSONArray a=localAccounts();java.util.List<JSONObject> targets=new java.util.ArrayList<>();
        boolean all=t.contains("@所有人")||t.contains("@全体")||t.contains("@all");
        for(int i=0;i<a.length();i++){JSONObject x=a.optJSONObject(i);if(x==null)continue;
            if(all||t.contains("@"+x.optString("name"))||(!t.contains("@")&&localSelected.contains(x.optLong("id"))))targets.add(x);}
        if(targets.isEmpty()){toast("先选择账号，或 @名字 / @所有人");return;}
        if(!readReply){
            // 打开叠话：支持多档案时格内注入；不支持时自动依次进各隔离页注入并返回，不共用登录
            StringBuilder slots=new StringBuilder();
            java.util.Set<Integer> seenSlots=new java.util.HashSet<>();
            for(JSONObject x:targets){int s=x.optInt("slot",0);if(s>=1&&s<=10&&seenSlots.add(s)){if(slots.length()>0)slots.append(",");slots.append(s);}}
            if(slots.length()==0){toast("所选账号没有隔离槽位");return;}
            Intent it=new Intent(this,QuadActivity.class);
            it.putExtra("quad_slots",slots.toString());
            if(localAutoSend)it.putExtra("quad_send",t);
            startActivity(it);
            toast(localAutoSend?("已打开叠话，自动发送到 "+targets.size()+" 个账号"):"已打开叠话，自动发送已关，请手动发送");
            return;
        }
        JSONObject first=targets.get(0);int slot=first.optInt("slot",0);
        if(slot<1||slot>10){toast("「"+first.optString("name")+"」没有隔离槽位");return;}
        Class<?>[] cls={Slot1Activity.class,Slot2Activity.class,Slot3Activity.class,Slot4Activity.class,Slot5Activity.class,
            Slot6Activity.class,Slot7Activity.class,Slot8Activity.class,Slot9Activity.class,Slot10Activity.class};
        Intent it=new Intent(this,cls[slot-1]);
        it.putExtra("accountId",first.optLong("id"));it.putExtra("name",first.optString("name"));
        it.putExtra("proxy",first.optString("proxy"));
        it.putExtra("fpUa",first.optString("fp_ua"));it.putExtra("fpLang",first.optString("fp_lang"));
        it.putExtra("prefill","");it.putExtra("autoSend",false);it.putExtra("readReply",true);it.putExtra("autoFinish",true);it.putExtra("silentQuota",false);
        startActivity(it);
    }

    // ===== v2.9.24 成员专属语音：朗读未读/只读重要/语音回话/试听换声/进度汇报 =====
    TtsPlayer ttsPlayer; java.util.List<TtsPlayer.Item> voiceQueue=new java.util.ArrayList<>();
    java.util.Map<String,Integer> voiceCustom(){java.util.Map<String,Integer>m=new java.util.HashMap<>();
        for(String n:VoiceLogic.MEMBERS){int v=prefs().getInt("voice_sid_"+n,-1);if(v>=0)m.put(n,v);}return m;}
    float voiceSpeed(){return prefs().getFloat("voice_speed",1.0f);}
    TtsPlayer tts(){if(ttsPlayer==null)ttsPlayer=new TtsPlayer(this);ttsPlayer.setSpeed(voiceSpeed());return ttsPlayer;}
    long readCursor(){return prefs().getLong("read_cursor_"+chatSessionId,-1);}
    void setReadCursor(long id){if(id>readCursor())prefs().edit().putLong("read_cursor_"+chatSessionId,id).apply();}
    boolean isMineMsg(JSONObject m){return m.optInt("member_id")==1||ownerName.equals(m.optString("name"));}
    java.util.List<TtsPlayer.Item> buildQueue(boolean importantOnly){
        java.util.List<TtsPlayer.Item> q=new java.util.ArrayList<>();long cur=readCursor();
        java.util.List<JSONObject> ms=new java.util.ArrayList<>();
        for(int i=0;i<messages.length();i++){JSONObject m=messages.optJSONObject(i);if(m!=null)ms.add(m);}
        if(cur<0){int n=Math.max(unreadChat,0);int cnt=0;
            for(int i=ms.size()-1;i>=0&&cnt<n;i--){if(!isMineMsg(ms.get(i)))cnt++;}
            cur=ms.isEmpty()?0:ms.get(Math.max(0,ms.size()-1-Math.max(cnt,0))).optLong("id")-1;
            if(n==0&&!ms.isEmpty())cur=ms.get(ms.size()-1).optLong("id");}
        String lastName="";
        for(JSONObject m:ms){long id=m.optLong("id");if(id<=cur||isMineMsg(m))continue;
            String name=m.optString("name");String body=m.optString("body");
            if(importantOnly&&!VoiceLogic.isImportant(body)){setReadCursor(id);continue;}
            String file=m.optJSONObject("file")==null?"":m.optJSONObject("file").optString("name");
            String text=VoiceLogic.speakText(name,body,file);
            if(!name.equals(lastName)){text=name+"说。"+text;lastName=name;}
            q.add(new TtsPlayer.Item(id,name,text,VoiceLogic.sidFor(name,voiceCustom())));}
        return q;}
    void startReadAloud(boolean importantOnly){
        if(!VoicePack.installed(this)){toast("先下载语音包再朗读");showVoicePage();return;}
        voiceQueue=buildQueue(importantOnly);
        if(voiceQueue.isEmpty()){toast(importantOnly?"没有重要未读消息":"没有未读消息");return;}
        showPage("chat");
        toast("开始朗读 "+voiceQueue.size()+" 条");
        tts().play(voiceQueue,new TtsPlayer.Listener(){
            public void onItem(int idx,int total,String name){handler.post(()->{
                TtsPlayer.Item it=voiceQueue.get(idx);highlightMsg(it.id);});}
            public void onDone(){handler.post(()->{for(TtsPlayer.Item it:voiceQueue)setReadCursor(it.id);
                markChatSessionSeen(chatSessionId);refreshNavSel();toast("朗读完成");});}
            public void onError(String msg){handler.post(()->toast(msg));}});
    }
    long highlightedMsg=0;
    void highlightMsg(long id){View old=msgViewCache.get("full:"+highlightedMsg);
        if(old!=null)old.setBackground(null);highlightedMsg=id;
        View v=msgViewCache.get("full:"+id);
        if(v!=null){v.setBackground(bg(UiTokens.selectedContainer(dark),14,VIOLET));
            if(chatScroll!=null)chatScroll.post(()->chatScroll.smoothScrollTo(0,Math.max(0,v.getTop()-dp(90))));}
        setReadCursor(id);}
    void handleVoiceCommand(String t){
        VoiceLogic.Cmd c=VoiceLogic.parseCommand(t);String msg=VoiceLogic.commandMessage(c);
        if("reply".equals(c.type)){sendChatRaw(msg);toast("已语音回复："+t);return;}
        String title="approve".equals(c.type)?"确认批准":("reject".equals(c.type)?"确认驳回":"确认安排给"+c.target);
        new AlertDialog.Builder(this,dlgTheme()).setTitle(title)
            .setMessage("识别内容："+t+"\n\n将发送："+msg)
            .setPositiveButton("确认执行",(d,w)->{sendChatRaw(msg);toast("已执行");})
            .setNegativeButton("取消",null).show();}
    void progressVoiceReport(){
        if(!VoicePack.installed(this)){toast("先下载语音包");showVoicePage();return;}
        java.util.List<String[]> list=new java.util.ArrayList<>();
        for(int i=0;i<members.length();i++){JSONObject m=members.optJSONObject(i);if(m==null)continue;
            String name=m.optString("name");if(name.isEmpty()||ownerName.equals(name))continue;
            String st=m.optBoolean("online")?"在线":"离线";
            String state=m.optString("state");if(!state.isEmpty())st+="，"+state;
            list.add(new String[]{name,st,m.optString("duty")});}
        int pending=stableReportCounts==null?0:stableReportCounts.decision;
        String text=VoiceLogic.progressReport(list,pending,unreadChat);
        java.util.List<TtsPlayer.Item> q=new java.util.ArrayList<>();
        q.add(new TtsPlayer.Item(0,"助理",text,VoiceLogic.sidFor("助理",voiceCustom())));
        tts().play(q,null);toast("助理汇报中");}
    TtsPlayer.Listener voiceTryListener(String name){
        return new TtsPlayer.Listener(){
            public void onItem(int idx,int total,String n){}
            public void onDone(){handler.post(()->toast(name+"试听完成"));}
            public void onError(String msg){handler.post(()->toast("试听失败："+msg));}};
    }
    void showVoicePage(){
        LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16),dp(10),dp(16),dp(10));
        TextView status=tv(VoicePack.installed(this)?"语音包已就绪（离线朗读，不占服务器）":"语音包未下载（约168MB，一次下载离线用）",14,TEXT,true);
        body.addView(status);
        LinearLayout r1=hbox();
        Button dl=pill(VoicePack.installed(this)?"删除语音包":"下载语音包",VIOLET,UiTokens.ON_PRIMARY);
        dl.setOnClickListener(v->{if(VoicePack.installed(this)){VoicePack.delete(this);status.setText("语音包已删除");}
            else{dl.setEnabled(false);VoicePack.download(this,new VoicePack.Cb(){
                public void onProgress(int pct,String msg){handler.post(()->status.setText(msg+"（"+pct+"%）"));}
                public void onDone(boolean ok,String msg){handler.post(()->{status.setText(msg);dl.setEnabled(true);
                    dl.setText(ok?"删除语音包":"下载语音包");});}});}});
        r1.addView(dl,new LinearLayout.LayoutParams(0,dp(48),1));body.addView(r1);
        LinearLayout r2=hbox();
        Button b1=pill("朗读未读",UiTokens.INFO,UiTokens.ON_PRIMARY);b1.setOnClickListener(v->startReadAloud(false));
        Button b2=pill("只读重要",UiTokens.DANGER,UiTokens.ON_PRIMARY);b2.setOnClickListener(v->startReadAloud(true));
        r2.addView(b1,new LinearLayout.LayoutParams(0,dp(48),1));
        LinearLayout.LayoutParams lp2=new LinearLayout.LayoutParams(0,dp(48),1);lp2.leftMargin=dp(8);r2.addView(b2,lp2);
        body.addView(r2);
        LinearLayout r3=hbox();
        Button pause=pill("暂停/继续",INPUT,TEXT);pause.setOnClickListener(v->{if(tts().isPaused())tts().resume();else tts().pause();});
        Button skip=pill("跳过",INPUT,TEXT);skip.setOnClickListener(v->tts().skip());
        Button stop=pill("停止",INPUT,TEXT);stop.setOnClickListener(v->tts().stop());
        Button speed=pill("语速 "+voiceSpeed()+"x",INPUT,TEXT);
        speed.setOnClickListener(v->{float[] ss={0.8f,1.0f,1.25f,1.5f};float cur=voiceSpeed();float nx=1.0f;
            for(int i=0;i<ss.length;i++)if(ss[i]==cur)nx=ss[(i+1)%ss.length];
            prefs().edit().putFloat("voice_speed",nx).apply();tts().setSpeed(nx);speed.setText("语速 "+nx+"x");});
        for(Button b:new Button[]{pause,skip,stop,speed}){LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(48),1);lp.leftMargin=dp(4);r3.addView(b,lp);}
        body.addView(r3);
        LinearLayout r4=hbox();
        Button reply=pill("🎤 语音回话",UiTokens.TEAL,UiTokens.ON_PRIMARY);
        reply.setOnClickListener(v->{voiceReplyMode=true;startVoiceSend();});
        Button prog=pill("进度汇报",UiTokens.PRIMARY,UiTokens.ON_PRIMARY);prog.setOnClickListener(v->progressVoiceReport());
        r4.addView(reply,new LinearLayout.LayoutParams(0,dp(48),1));
        LinearLayout.LayoutParams lp4=new LinearLayout.LayoutParams(0,dp(48),1);lp4.leftMargin=dp(8);r4.addView(prog,lp4);
        body.addView(r4);
        body.addView(tv("成员声音（试听/换声；男声，助理温柔女声）",14,TEXT,true));
        for(String name:VoiceLogic.MEMBERS){
            LinearLayout row=hbox();int sid=VoiceLogic.sidFor(name,voiceCustom());
            TextView lb=tv(name+" · "+VoiceLogic.voiceName(sid)+"（声音"+sid+"）",14,TEXT,false);
            row.addView(lb,new LinearLayout.LayoutParams(0,dp(44),1));
            Button tryB=pill("试听",INPUT,TEXT);
            tryB.setOnClickListener(v->{if(!VoicePack.installed(this)){toast("先下载语音包再试听");return;}
                toast("试听"+name+"的声音…");
                tts().tryVoice(name,VoiceLogic.sidFor(name,voiceCustom()),voiceTryListener(name));});
            Button chg=pill("换声",INPUT,TEXT);
            chg.setOnClickListener(v->{int cur2=VoiceLogic.sidFor(name,voiceCustom());
                int nx=VoiceLogic.cycleSid(name,cur2,1);
                prefs().edit().putInt("voice_sid_"+name,nx).apply();
                lb.setText(name+" · "+VoiceLogic.voiceName(nx)+"（声音"+nx+"）");
                // 换声立刻试听新声，失败明说不静默
                if(!VoicePack.installed(this)){toast("已换声，先下载语音包再试听");return;}
                toast("已换声，试听"+name+"的新声音…");
                tts().tryVoice(name,nx,voiceTryListener(name));});
            row.addView(tryB,new LinearLayout.LayoutParams(dp(76),dp(44)));
            LinearLayout.LayoutParams lpc=new LinearLayout.LayoutParams(dp(76),dp(44));lpc.leftMargin=dp(6);row.addView(chg,lpc);
            body.addView(row);}
        body.addView(tv("普通消息不提醒不播报，老板自己看；重要消息用「只读重要」；待拍板在汇报页单独提醒。",12,SUB,false));
        ScrollView sv=new ScrollView(this);sv.addView(body);
        new AlertDialog.Builder(this,dlgTheme()).setTitle("语音朗读").setView(sv)
            .setNegativeButton("关闭",null).show();}

}
