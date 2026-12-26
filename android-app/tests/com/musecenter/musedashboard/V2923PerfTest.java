package com.musecenter.musedashboard;
import java.util.*;
/** v2.9.23 滑动流畅优化纯逻辑：轮询分频/节流/限窗/隐藏页不渲染/列表对齐/更新双清单。 */
public class V2923PerfTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        // 轮询分频错峰（tick 每秒+1）
        ok(PerfLogic.messagesDue("chat",1)&&PerfLogic.messagesDue("chat",2),"chat messages every tick");
        ok(PerfLogic.messagesDue("discuss",5),"discuss messages every tick");
        ok(PerfLogic.messagesDue("center",3)&&!PerfLogic.messagesDue("center",4)
            &&PerfLogic.messagesDue("center",6),"center messages every 3 ticks");
        ok(PerfLogic.membersDue(5)&&!PerfLogic.membersDue(3),"members every 5 ticks");
        ok(PerfLogic.sessionsDue("chatSessions",1)&&PerfLogic.sessionsDue("chatSessions",3)
            &&!PerfLogic.sessionsDue("chatSessions",2),"sessions page every 2 ticks offset");
        ok(PerfLogic.sessionsDue("center",9)&&!PerfLogic.sessionsDue("center",3),"sessions elsewhere 8 ticks");
        ok(PerfLogic.splitsDue("split",2)&&PerfLogic.splitsDue("report",6)
            &&!PerfLogic.splitsDue("center",6)&&PerfLogic.splitsDue("center",10),"splits 4/8 ticks");
        ok(PerfLogic.overviewDue("center",11)&&PerfLogic.overviewDue("report",19),"overview center/report");
        ok(!PerfLogic.overviewDue("members",3)&&!PerfLogic.overviewDue("files",7),"overview skipped hidden pages");
        ok(PerfLogic.freeChatDue("chat",15)&&!PerfLogic.freeChatDue("center",15)
            &&PerfLogic.freeChatDue("center",30),"freechat 15/30 ticks");
        // 错峰：同一 tick 不同时触发全部重活（tick=2: members+splits; tick=3: sessions+overview）
        ok(!(PerfLogic.membersDue(3)&&PerfLogic.splitsDue("split",3)),"stagger tick3");
        // 汇报拉取节流8秒，手动强制绕过，首次直通
        ok(!PerfLogic.shouldFetchReports(7000,1000,false),"reports throttled under 8s");
        ok(PerfLogic.shouldFetchReports(9000,1000,false),"reports due at 8s");
        ok(PerfLogic.shouldFetchReports(1100,1000,true),"reports manual force");
        ok(PerfLogic.shouldFetchReports(100,0,false),"reports first fetch");
        ok(PerfLogic.STRUCTURED_MIN_MS==10000,"structured 10s");
        ok(PerfLogic.quadPollMs(true)==250&&PerfLogic.quadPollMs(false)==1000,"quad poll adaptive");
        // 状态条/连接文字节流
        ok(PerfLogic.bossStatusDue("chat",3000,1000)&&!PerfLogic.bossStatusDue("chat",2000,1000)
            &&!PerfLogic.bossStatusDue("center",99999,0),"boss status throttle+page");
        ok(PerfLogic.connectionTextDue(1000,999,true)&&!PerfLogic.connectionTextDue(2000,1000,false)
            &&PerfLogic.connectionTextDue(6000,1000,false),"connection text throttle");
        // 隐藏页不渲染
        ok(PerfLogic.shouldRenderNow("report","report"),"visible renders");
        ok(!PerfLogic.shouldRenderNow("center","report"),"hidden defers");
        ok(PerfLogic.shouldRenderNow("discuss","chat","discuss"),"multi visible");
        ok(!PerfLogic.shouldRenderNow(null,"chat"),"null section defers");
        // 限窗边界
        ok(PerfLogic.windowStart(500,120)==380,"chat window start");
        ok(PerfLogic.windowStart(50,120)==0&&PerfLogic.windowStart(0,120)==0,"window under/empty");
        ok(PerfLogic.windowEnd(500,60)==60&&PerfLogic.windowEnd(30,60)==30
            &&PerfLogic.windowEnd(0,60)==0,"report window end");
        ok(PerfLogic.CHAT_WINDOW==120&&PerfLogic.REPORT_WINDOW==60&&PerfLogic.FILE_WINDOW==40,"window sizes");
        // 签名哈希
        int h1=PerfLogic.mix(PerfLogic.mix(7,"abc"),true);
        ok(h1==PerfLogic.mix(PerfLogic.mix(7,"abc"),true),"mix stable");
        ok(h1!=PerfLogic.mix(PerfLogic.mix(7,"abd"),true),"mix sensitive");
        ok(PerfLogic.mix(7,(String)null)==PerfLogic.mix(7,(String)null),"mix null safe");
        ok(PerfLogic.mix(7,1000L)!=PerfLogic.mix(7,1001L),"mix long sensitive");
        ok(PerfLogic.navSig(true,3,true,"x")==PerfLogic.navSig(true,3,true,"x"),"nav sig stable");
        ok(PerfLogic.navSig(true,3,true,"x")!=PerfLogic.navSig(true,4,true,"x"),"nav badge changes sig");
        ok(PerfLogic.navSig(true,0,true,"x")!=PerfLogic.navSig(false,0,true,"x"),"nav selected changes sig");
        // 列表对齐：中间删/顶部插只动1次（旧算法后续全部remove+add）
        List<String> cur=new ArrayList<>(Arrays.asList("a","b","c","d","e","f","g","h"));
        int[] ops=new int[1];
        List<String> des=new ArrayList<>(Arrays.asList("a","c","d","e","f","g","h"));
        ok(PerfLogic.reconcileSim(cur,des,ops).equals(des)&&ops[0]==1,"reconcile middle delete 1 op");
        des=new ArrayList<>(Arrays.asList("x","a","b","c","d","e","f","g","h"));
        ok(PerfLogic.reconcileSim(cur,des,ops).equals(des)&&ops[0]==1,"reconcile top insert 1 op");
        des=new ArrayList<>(Arrays.asList("a","b","c","d","e","f","g","h","i"));
        ok(PerfLogic.reconcileSim(cur,des,ops).equals(des)&&ops[0]==1,"reconcile append 1 op");
        ok(PerfLogic.reconcileSim(cur,cur,ops).equals(cur)&&ops[0]==0,"reconcile identical 0 ops");
        des=new ArrayList<>(Arrays.asList("h","a","b","c","d","e","f","g"));
        ok(PerfLogic.reconcileSim(cur,des,ops).equals(des)&&ops[0]==1,"reconcile move to top 1 op");
        ok(PerfLogic.reconcileSim(cur,new ArrayList<String>(),ops).isEmpty()&&ops[0]==8,"reconcile clear");
        ok(PerfLogic.reconcileSim(new ArrayList<String>(),cur,ops).equals(cur)&&ops[0]==8,"reconcile build");
        // 更新双清单 v2
        ok(UpdateLogic.pickHigherCode(2103,2104)==2104,"update picks higher");
        ok(UpdateLogic.hasUpdate(2000,2104),"very old version can upgrade");
        ok(!UpdateLogic.hasUpdate(2104,2104),"same version no update");
        ok(UpdateLogic.entryUsable(2104,"https://example.com/a.apk"),"entry usable");
        ok(!UpdateLogic.entryUsable(2104,""),"entry empty url unusable");
        ok(!UpdateLogic.entryUsable(0,"https://example.com/a.apk"),"entry bad code unusable");
        ok(UpdateLogic.canPublish(2104,2103),"publish higher ok");
        ok(!UpdateLogic.canPublish(2103,2103)&&!UpdateLogic.canPublish(2102,2103),"publish same/lower rejected");
        ok(UpdateLogic.manifestsAgree(2104,2104,2104),"manifests agree");
        ok(!UpdateLogic.manifestsAgree(2104,2103,2104),"manifests disagree fallback stale");
        ok(!UpdateLogic.manifestsAgree(2103,2104,2104),"manifests disagree pc stale");
        String sha64="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        ok(UpdateLogic.shaOk(sha64.toUpperCase(),sha64)&&!UpdateLogic.shaOk(sha64,"abc"),"sha check");
        ok(UpdateLogic.sizeOk(100,100)&&!UpdateLogic.sizeOk(100,99),"size check");
        // 版本单点源：界面/UA/manifest 同源（build 脚本解析 BuildVersion 注入并校验 dex）
        ok(BuildVersion.CODE>=2107,"build version single source");
        ok(BuildVersion.LABEL.equals("v"+BuildVersion.NAME),"label from name");
        ok(BuildVersion.ua("MuseCenter").equals("MuseCenter/"+BuildVersion.NAME),"ua from name");
        ok(ChatMode.panelMeta("x").startsWith(BuildVersion.LABEL+" ·"),"panel meta uses label");
        System.out.println("V2923 PASS "+passed);
    }
}
