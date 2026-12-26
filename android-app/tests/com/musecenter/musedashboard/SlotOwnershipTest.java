package com.musecenter.musedashboard;
import java.util.*;
/** 账号槽位串号修复：分配优先未用槽位、复用识别、清除确认判定。 */
public class SlotOwnershipTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    static Set<Integer> set(int...v){Set<Integer> s=new HashSet<>();for(int i:v)s.add(i);return s;}
    public static void main(String[]a){
        // 老板场景：1-6 占用且用过，新增第7个应拿从没用过的7
        ok(SlotOwnership.chooseSlot(set(1,2,3,4,5,6),set(1,2,3,4,5,6))==7,"new 7th gets fresh slot7");
        // 槽位7以前用过又删了、8没用过：优先8，不复用7
        ok(SlotOwnership.chooseSlot(set(1,2,3,4,5,6),set(1,2,3,4,5,6,7))==8,"prefer fresh 8 over reused 7");
        // 只剩复用槽位时才复用最小的
        ok(SlotOwnership.chooseSlot(set(1,2,3,4,5,6,8,9,10),set(1,2,3,4,5,6,7,8,9,10))==7,"reuse only when no fresh");
        // 全满返回0
        ok(SlotOwnership.chooseSlot(set(1,2,3,4,5,6,7,8,9,10),set(1,2,3,4,5,6,7,8,9,10))==0,"full returns 0");
        // 空账本从1开始
        ok(SlotOwnership.chooseSlot(set(),set())==1,"empty starts at 1");
        // 复用识别
        ok(SlotOwnership.isReuse(set(7),7),"slot7 reuse detected");
        ok(!SlotOwnership.isReuse(set(7),8),"slot8 fresh not reuse");
        ok(!SlotOwnership.isReuse(set(7),0),"slot0 invalid");
        // 清除确认：只对标记的那个账号弹
        ok(SlotOwnership.needsClearPrompt(100L,100L),"prompt for pending account");
        ok(!SlotOwnership.needsClearPrompt(100L,200L),"no prompt other account");
        ok(!SlotOwnership.needsClearPrompt(0L,100L),"no prompt when none pending");
        // 归属不一致才算串号风险
        ok(SlotOwnership.ownerMismatch(100L,200L),"owner mismatch");
        ok(!SlotOwnership.ownerMismatch(100L,100L),"owner match ok");
        ok(!SlotOwnership.ownerMismatch(0L,200L),"unknown owner no mismatch");
        System.out.println("SlotOwnershipTest passed="+passed);
    }
}
