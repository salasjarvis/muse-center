package com.musecenter.musedashboard;
/** v2.9.34：汇报角标全局口径/清积压、页面层级、ETag/聚合/局域网探测。 */
public class V2933LogicTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        ok(BuildVersion.NAME.equals("2.9.34")&&BuildVersion.CODE==2115,"version 2.9.34/2115");
        // 全局基集：只排除隐藏/测试，筛选条件不进准入
        ok(ReportCenter.isGlobalBase(ReportCenter.BOSS,false),"global boss in");
        ok(ReportCenter.isGlobalBase(ReportCenter.RESULT,false),"global result in");
        ok(!ReportCenter.isGlobalBase(ReportCenter.HIDDEN,false),"global hidden out");
        ok(!ReportCenter.isGlobalBase(ReportCenter.BOSS,true),"global test out");
        // 角标计数：全局行 83 条未读口径（boss含decision子集不重复）
        java.util.List<ReportCenter.CountRow> global=new java.util.ArrayList<>();
        for(int i=0;i<50;i++)global.add(new ReportCenter.CountRow(
            ReportCenter.BOSS,"assistant",false,false,1));
        for(int i=0;i<10;i++)global.add(new ReportCenter.CountRow(
            ReportCenter.DECISION,"assistant",false,false,2));
        for(int i=0;i<23;i++)global.add(new ReportCenter.CountRow(
            ReportCenter.RESULT,"tech",false,false,3));
        global.add(new ReportCenter.CountRow(ReportCenter.BOSS,"assistant",true,false,1)); // 已读不计
        global.add(new ReportCenter.CountRow(ReportCenter.BOSS,ReportCenter.HIDDEN,false,false,1)); // 隐藏不计
        ReportCenter.Counts badge=ReportCenter.badgeCounts(global);
        ok(badge.total==83,"badge global 83 got "+badge.total);
        ok(badge.boss==60&&badge.decision==10&&badge.result==23,"badge split boss/decision/result");
        ok(badge.consistent(),"badge consistent");
        // 筛选子集计数与角标分离：子集变小不改变全局角标
        java.util.List<ReportCenter.CountRow> subset=global.subList(0,5);
        ok(ReportCenter.countUnread(subset,-1).total==5,"filtered subset 5");
        ok(ReportCenter.badgeCounts(global).total==83,"badge unaffected by filter");
        // 清积压：只保留待老板拍板未读；空快照不跑；只跑一次
        ok(ReportCenter.backlogPreserveUnread(true),"backlog preserve boss pending");
        ok(!ReportCenter.backlogPreserveUnread(false),"backlog clear ordinary");
        ok(ReportCenter.shouldClearBacklog(false,83),"backlog run first snapshot");
        ok(!ReportCenter.shouldClearBacklog(false,0),"backlog skip empty snapshot");
        ok(!ReportCenter.shouldClearBacklog(true,83),"backlog only once");
        ok(!ReportCenter.backlogClearedKey().isEmpty(),"backlog key persistent");
        // 已读持久口径：显式已读优先于水位线，显式未读（保留待拍板）不被水位线吞
        ok(ReportCenter.isReadByWatermark("2026-12-25 09:00:00","2026-12-25 08:00:00",Boolean.TRUE),
            "explicit read persists");
        ok(!ReportCenter.isReadByWatermark("2026-12-25 07:00:00","2026-12-25 08:00:00",Boolean.FALSE),
            "explicit unread preserved");
        // 页面层级：面包屑/发送目标/总分工单入口
        ok("聊天 › 总聊天 › 普通聊天".equals(
            ChatMode.breadcrumb("聊天","总聊天",ChatMode.PARTITION_NORMAL)),"breadcrumb general");
        ok("讨论 › 项目A › 讨论专区".equals(
            ChatMode.breadcrumb("讨论","项目A",ChatMode.PARTITION_DISCUSSION)),"breadcrumb discuss");
        ok("聊天 › ⚑ 总分工".equals(
            ChatMode.breadcrumb("聊天","⚑ 总分工",ChatMode.PARTITION_TOTAL_DIVISION)),
            "breadcrumb total no dup");
        ok("发送到：总聊天 · 普通聊天 · 普通模式".equals(
            ChatMode.sendTargetLabel("总聊天",ChatMode.PARTITION_NORMAL,ChatMode.NORMAL,"")),
            "send target plain");
        ok(ChatMode.sendTargetLabel("项目A",ChatMode.PARTITION_TOTAL_DIVISION,
            ChatMode.TOTAL_DIVISION,"卧龙").contains("回复 卧龙"),"send target reply");
        boolean panelHasTotal=false;
        for(String[] m:ChatMode.panelModes())if(ChatMode.TOTAL_DIVISION.equals(m[0]))panelHasTotal=true;
        ok(!panelHasTotal,"panel no total duplicate entry");
        ok(ChatMode.panelModes().length==ChatMode.ALL.length-1,"panel modes count");
        // ETag/聚合
        ok(SyncLogic.cacheableGet("GET",true,"/taskgroup/api.php?action=messages&lite=1"),
            "etag cacheable messages");
        ok(!SyncLogic.cacheableGet("POST",true,"/taskgroup/api.php?action=send"),"etag no post");
        ok(!SyncLogic.cacheableGet("GET",false,"/taskgroup/api.php?action=messages"),"etag no bytes");
        ok(SyncLogic.etagUsable("\"abc123\""),"etag strong usable");
        ok(SyncLogic.etagUsable("W/\"abc\""),"etag weak usable");
        ok(!SyncLogic.etagUsable("abc"),"etag bare rejected");
        ok(!SyncLogic.etagUsable("\"a\"\nInjected: x"),"etag injection rejected");
        ok(SyncLogic.shouldStoreEtag("GET",true,"/taskgroup/api.php?action=tasks",200,"\"x1y\"",1000),
            "etag store ok");
        ok(!SyncLogic.shouldStoreEtag("GET",true,"/taskgroup/api.php?action=tasks",200,"\"x1y\"",
            SyncLogic.ETAG_MAX_BODY_BYTES+1),"etag store too big rejected");
        ok(SyncLogic.reuseOnNotModified(304,true),"304 reuse cached");
        ok(!SyncLogic.reuseOnNotModified(304,false),"304 no cache no fake");
        ok(!SyncLogic.reuseOnNotModified(200,true),"200 not reuse");
        ok(SyncLogic.coalesceable("GET",true,"/taskgroup/api.php?action=members"),"coalesce get");
        ok(!SyncLogic.coalesceable("POST",true,"/taskgroup/api.php?action=send"),"no coalesce post");
        ok(!SyncLogic.syncKey("/taskgroup/api.php?action=members","fp1")
            .equals(SyncLogic.syncKey("/taskgroup/api.php?action=members","fp2")),
            "sync key token scoped");
        // 局域网校验
        ok(SyncLogic.isPrivateIpv4("192.168.1.10"),"lan 192.168");
        ok(SyncLogic.isPrivateIpv4("10.0.0.5"),"lan 10");
        ok(SyncLogic.isPrivateIpv4("172.16.0.5"),"lan 172.16");
        ok(!SyncLogic.isPrivateIpv4("172.32.0.5"),"lan 172.32 public rejected");
        ok(!SyncLogic.isPrivateIpv4("8.8.8.8"),"lan public rejected");
        ok(!SyncLogic.isPrivateIpv4("127.0.0.1"),"lan loopback rejected");
        ok(!SyncLogic.isPrivateIpv4("010.0.0.1"),"lan leading zero rejected");
        SyncLogic.LanTarget t=SyncLogic.parseLanTarget("192.168.1.10:18767");
        ok(t!=null&&"http://192.168.1.10:18767".equals(t.base()),"lan parse host port");
        ok(SyncLogic.parseLanTarget("192.168.1.10")!=null
            &&SyncLogic.parseLanTarget("192.168.1.10").port==18767,"lan default port");
        ok(SyncLogic.parseLanTarget("https://10.1.2.3:8443")!=null,"lan https parse");
        ok(SyncLogic.parseLanTarget("http://8.8.8.8:18767")==null,"lan public url rejected");
        ok(SyncLogic.parseLanTarget("http://user:pass@192.168.1.10:18767")==null,
            "lan credentials rejected");
        ok(SyncLogic.parseLanTarget("192.168.1.10:18767/path")==null,"lan path rejected");
        ok(SyncLogic.parseLanTarget("example.com:18767")==null,"lan domain rejected");
        ok(SyncLogic.parseLanTarget("192.168.1.10:99999")==null,"lan bad port rejected");
        ok(SyncLogic.lanProbeLabel(t,true,12).contains("主线路未切换"),"lan label no switch");
        // 任务状态跟踪 P0：acked≠已处理、计数一致、旧服务器容错
        ok(TaskTracking.RECEIVED.equals(TaskTracking.normalize("acked")),"acked is received");
        ok(!TaskTracking.isHandled("acked"),"acked not handled");
        ok(TaskTracking.isHandled("processing"),"processing handled");
        ok(TaskTracking.isHandled("completed"),"completed handled");
        ok("已收到·待处理".equals(TaskTracking.label("acked")),"acked label");
        ok("已唤醒".equals(TaskTracking.label("woken")),"woken label");
        ok("超时转派".equals(TaskTracking.label("timeout_reassigned")),"reassigned label");
        ok(TaskTracking.UNKNOWN.equals(TaskTracking.normalize("whatever")),"unknown not guessed");
        TaskTracking.Counts tc=new TaskTracking.Counts();
        tc.total=5;tc.woken=9;tc.received=3;tc.processing=1;tc.completed=0;
        ok(tc.line().contains("已唤醒 5/5"),"counts clamped to total: "+tc.line());
        ok(tc.line().contains("已收到 3/5")&&tc.line().contains("处理中 1/5"),
            "counts acked separate from processing");
        ok(TaskTracking.chipLabel("woken",java.util.Arrays.asList("凤雏","卧龙"),null,true)
            .contains("已唤醒 凤雏、卧龙"),"chip wake names");
        ok(TaskTracking.chipLabel("",null,null,false).contains("跟踪待服务器"),
            "chip legacy no fake progress");
        ok(TaskTracking.shouldShow(true,7,false,false),"show own task");
        ok(!TaskTracking.shouldShow(false,7,false,true),"no show others");
        ok(!TaskTracking.shouldShow(true,0,false,false),"no show plain chat");
        ok(TaskTracking.timelineLine("2026-12-25T10:00:00+08:00","acked","卧龙","")
            .contains("已收到·待处理"),"timeline acked line");
        ok(TaskTracking.legacyNote(404).contains("尚未提供"),"legacy 404 note");
        System.out.println("V2933LogicTest PASS "+passed);
    }
}
