package com.musecenter.musedashboard;
import java.util.*;
/** v2.9.41 分组群成员显示与隔离排序。 */
public class V2941GroupMembersTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        List<String> tech=GroupMembers.fallbackNames("tech","技术组",false);
        ok(tech.equals(Arrays.asList("老板","助理","卧龙","颜良","文丑","子龙","凤雏")),"tech members exact");
        List<String> test=GroupMembers.fallbackNames("test","测试组",false);
        ok(test.equals(Arrays.asList("老板","助理","潘凤","马超","凤雏")),"test members exact");
        ok(GroupMembers.fallbackNames("","",true).size()==9,"general 9 members");
        ok(!tech.contains("潘凤")&&!tech.contains("马超"),"tech isolated from test");
        ok(!test.contains("卧龙")&&!test.contains("颜良"),"test isolated from tech");
        String bar=GroupMembers.barText("技术组",tech,GroupMembers.fallbackRoles("tech","技术组",false),"卧龙");
        ok(bar.contains("技术组 · 7人")&&bar.contains("卧龙（组长）")&&bar.contains("凤雏（监督）"),"tech bar "+bar);
        String bar2=GroupMembers.barText("测试组",test,GroupMembers.fallbackRoles("test","测试组",false),"潘凤");
        ok(bar2.contains("测试组 · 5人")&&bar2.contains("潘凤（组长）")&&bar2.contains("马超"),"test bar "+bar2);
        ok(GroupMembers.canMention("颜良",tech)&&!GroupMembers.canMention("潘凤",tech),"mention isolated tech");
        ok(GroupMembers.canMention("马超",test)&&!GroupMembers.canMention("子龙",test),"mention isolated test");
        ok("子龙·技术组员".equals(MemberTitle.displayName("子龙","","","member")),"zilong title");
        ok("马超·测试验证".equals(MemberTitle.displayName("马超","","","member")),"machao title");
        List<ChatScope.SessionRef> refs=Arrays.asList(
            new ChatScope.SessionRef(20,"项目A","project",false),
            new ChatScope.SessionRef(13,"测试组","group",false,false,"test",2),
            new ChatScope.SessionRef(0,"总聊天","general",true),
            new ChatScope.SessionRef(12,"技术组","group",false,false,"tech",1));
        List<ChatScope.SessionRef> o=ChatScope.orderedForList(refs);
        ok(o.get(0).id==0&&o.get(1).id==12&&o.get(2).id==13&&o.get(3).id==20,"order general tech test project");
        ok(ChatScope.generalSessionId(refs)==0,"group not general");
        System.out.println("ALL "+passed+" PASSED");
    }
}
