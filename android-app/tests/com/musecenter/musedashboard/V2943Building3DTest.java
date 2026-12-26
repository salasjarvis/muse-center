package com.musecenter.musedashboard;
import java.util.*;
/** v2.9.43 大厦改3D：名牌不遮挡几何 + 短状态。 */
public class V2943Building3DTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        List<BuildingStatus.Seat> seats=BuildingStatus.seats();
        ok(seats.size()==9,"9 seats");
        // 同层相邻工位：名牌最大宽严格小于中心间距，名字不遮挡
        for(int f=0;f<4;f++){
            List<BuildingStatus.Seat> layer=new ArrayList<>();
            for(BuildingStatus.Seat s:seats) if(s.floor==f) layer.add(s);
            layer.sort((x,y)->Float.compare(BuildingStatus.centerFrac(x),BuildingStatus.centerFrac(y)));
            for(int i=1;i<layer.size();i++){
                float gap=BuildingStatus.centerFrac(layer.get(i))-BuildingStatus.centerFrac(layer.get(i-1));
                float half=(BuildingStatus.pillMaxFrac(layer.get(i))+BuildingStatus.pillMaxFrac(layer.get(i-1)))/2f;
                ok(half<gap,"floor"+f+" pill no overlap "+layer.get(i-1).name+"/"+layer.get(i).name
                    +" half="+half+" gap="+gap);
            }
            // 名牌钳制后仍在楼内
            for(BuildingStatus.Seat s:layer){
                float c=BuildingStatus.centerFrac(s), half=BuildingStatus.pillMaxFrac(s)/2f;
                ok(c-half>-0.02f&&c+half<1.02f,"pill inside building "+s.name);
            }
        }
        // 技术组4人间距一致
        float g1=BuildingStatus.centerFrac(seats.get(4))-BuildingStatus.centerFrac(seats.get(3));
        float g2=BuildingStatus.centerFrac(seats.get(6))-BuildingStatus.centerFrac(seats.get(5));
        ok(Math.abs(g1-g2)<0.001f&&g1>0.22f,"tech spacing even "+g1);
        // 短状态两字封顶
        ok("忙碌".equals(BuildingStatus.statusShort(BuildingStatus.BUSY)),"short busy");
        ok("在线".equals(BuildingStatus.statusShort(BuildingStatus.ONLINE)),"short online");
        ok("官方".equals(BuildingStatus.statusShort(BuildingStatus.OFFICIAL)),"short official");
        ok("离线".equals(BuildingStatus.statusShort(BuildingStatus.OFFLINE)),"short offline");
        ok("强离".equals(BuildingStatus.statusShort(BuildingStatus.FORCED)),"short forced");
        ok("等待".equals(BuildingStatus.statusShort(BuildingStatus.UNKNOWN)),"short unknown");
        for(int st=0;st<=5;st++) ok(BuildingStatus.statusShort(st).length()==2,"short len2 "+st);
        // 楼层名/说明齐全（写楼板横带）
        ok(BuildingStatus.FLOOR_TITLES.length==5&&BuildingStatus.FLOOR_SUBS.length==5,"floor labels 5");
        ok("技术组".equals(BuildingStatus.FLOOR_TITLES[2])&&"测试组".equals(BuildingStatus.FLOOR_TITLES[3]),"floor titles");
        // 状态联动不回归
        ok(BuildingStatus.classify(true,false,true,true,false)==BuildingStatus.BUSY,"busy classify");
        int[] st={2,1,2,2,1,4,1,3,4};
        ok(BuildingStatus.summary(st).contains("7 个工位在岗"),"summary duty");
        ok(BuildingStatus.floorGlow(2,st,seats)==2&&BuildingStatus.floorGlow(3,st,seats)==1,"floor glow");
        System.out.println("ALL "+passed+" PASSED");
    }
}
