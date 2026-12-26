package com.musecenter.musedashboard;
import java.util.*;
/** v2.9.16 主聊天/网页/手机同步待拍板：结构化boss_pending合成、已处理不重复。 */
public class V2916LogicTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    static Map<String,Object> map(Object...kv){Map<String,Object>m=new HashMap<>();for(int i=0;i+1<kv.length;i+=2)m.put(String.valueOf(kv[i]),kv[i+1]);return m;}
    public static void main(String[]a){
        ApprovalStatus pending=ApprovalStatus.fromMap(map("key","rpt-main-1","status","pending",
            "current_level","老板","assistant_submitted",true,"boss_pending",true,
            "title","补齐封装","body","x","assistant_judgment","可执行；建议批准"),"");
        ok(pending!=null&&pending.isBossPending(),"main-chat item boss_pending");
        ok(ReportCenter.DECISION.equals(ReportCenter.effectiveBucketFor(
            ReportCenter.DECISION,"",false,true)),"pending in decision bucket");
        ApprovalStatus done=ApprovalStatus.fromMap(map("key","rpt-main-1","status","completed",
            "current_level","","assistant_submitted",true,"boss_pending",false,
            "completed",true,"approver_name","老板"),"");
        ok(done!=null&&done.isDecided(),"boss approved decided");
        ok(!ReportCenter.DECISION.equals(ReportCenter.effectiveBucketFor(
            ReportCenter.DECISION,"approved",false,true)),"decided leaves decision bucket");
        ApprovalStatus rejected=ApprovalStatus.fromMap(map("key","rpt-main-2","status","rejected",
            "assistant_submitted",true,"boss_pending",false),"");
        ok(rejected!=null&&rejected.isDecided(),"boss rejected decided");
        // 下层不合成老板卡口径：assistant_submitted=false 且 boss_pending=false
        ApprovalStatus lower=ApprovalStatus.fromMap(map("key","message:1","status","pending",
            "current_level","卧龙","assistant_submitted",false,"boss_pending",false),"");
        ok(lower!=null&&!lower.isBossPending(),"lower not boss pending");
        String body="【助理已批准提交老板】【重大事项】补齐封装\n【助理判断】可执行；原因：x；风险：y；建议批准。\nkey=rpt-main-1";
        ok(ReportCenter.isBossPendingItem("助理",body,true,true,"老板"),"synthesized card eligible");
        ok(ReportCenter.showAssistantJudgment(ReportCenter.DECISION,"助理",body),"judgment shown decision");
        System.out.println("V2916 PASS "+passed);
    }
}
