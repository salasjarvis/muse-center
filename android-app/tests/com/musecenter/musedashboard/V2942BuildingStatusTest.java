package com.musecenter.musedashboard;
import java.util.*;
/** v2.9.42 Muse大厦动态状态图：楼层工位与状态联动逻辑。 */
public class V2942BuildingStatusTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        List<BuildingStatus.Seat> seats=BuildingStatus.seats();
        ok(seats.size()==9,"9 seats");
        // 楼层分布：管理2 项目1 技术4 测试2，技术/测试不串层
        int[] perFloor=new int[4];
        for(BuildingStatus.Seat s:seats)perFloor[s.floor]++;
        ok(perFloor[0]==2&&perFloor[1]==1&&perFloor[2]==4&&perFloor[3]==2,"floor distribution 2/1/4/2");
        ok("boss".equals(BuildingStatus.seatKey("Owner","admin","")),"boss by admin role");
        ok("assistant".equals(BuildingStatus.seatKey("Jarvis","member","")),"assistant Jarvis");
        ok("assistant".equals(BuildingStatus.seatKey("助理","member","")),"assistant name");
        ok("fengchu".equals(BuildingStatus.seatKey("凤雏","member","")),"fengchu seat");
        ok("wolong".equals(BuildingStatus.seatKey("卧龙","member","")),"wolong seat");
        ok("panfeng".equals(BuildingStatus.seatKey("潘凤","member","")),"panfeng seat");
        ok(BuildingStatus.seatKey("路人","member","")==null,"extra member not forced into floor");
        // 状态分类优先级
        ok(BuildingStatus.classify(false,false,true,true,false)==BuildingStatus.UNKNOWN,"no data unknown");
        ok(BuildingStatus.classify(true,true,true,true,false)==BuildingStatus.FORCED,"forced highest");
        ok(BuildingStatus.classify(true,false,true,true,false)==BuildingStatus.BUSY,"busy");
        ok(BuildingStatus.classify(true,false,false,true,true)==BuildingStatus.OFFICIAL,"official");
        ok(BuildingStatus.classify(true,false,false,true,false)==BuildingStatus.ONLINE,"online");
        ok(BuildingStatus.classify(true,false,false,false,false)==BuildingStatus.OFFLINE,"offline");
        ok(BuildingStatus.onDuty(BuildingStatus.BUSY)&&BuildingStatus.onDuty(BuildingStatus.OFFICIAL)
            &&!BuildingStatus.onDuty(BuildingStatus.OFFLINE),"onDuty");
        // 汇总与楼层灯光
        int[] st={BuildingStatus.ONLINE,BuildingStatus.BUSY,BuildingStatus.ONLINE,
            BuildingStatus.BUSY,BuildingStatus.ONLINE,BuildingStatus.OFFLINE,
            BuildingStatus.ONLINE,BuildingStatus.OFFICIAL,BuildingStatus.OFFLINE};
        String sum=BuildingStatus.summary(st);
        ok(sum.contains("7 个工位在岗")&&sum.contains("忙碌 2")&&sum.contains("离线 2"),"summary "+sum);
        ok(BuildingStatus.floorGlow(0,st,seats)==2,"management warm glow busy");
        ok(BuildingStatus.floorGlow(2,st,seats)==2,"tech warm glow busy");
        ok(BuildingStatus.floorGlow(3,st,seats)==1,"test glow online");
        int[] allOff=new int[9];Arrays.fill(allOff,BuildingStatus.OFFLINE);
        ok(BuildingStatus.floorGlow(2,allOff,seats)==0,"all offline dark");
        int[] unknown=new int[9];Arrays.fill(unknown,BuildingStatus.UNKNOWN);
        ok(BuildingStatus.summary(unknown).contains("等待"),"unknown summary waits");
        System.out.println("ALL "+passed+" PASSED");
    }
}
