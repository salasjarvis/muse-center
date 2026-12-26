package com.musecenter.musedashboard;
import java.util.Set;
/**
 * 账号槽位归属纯逻辑（v2.9.21 串号修复）。
 * 根因：旧版 freeSlot 只看当前卡片，删卡不清除槽位 WebView 数据，
 * 新账号复用旧槽位就继承旧登录和聊天记录。账本记录每个槽位
 * 历史归属，分配优先从没用过的槽位，复用必须先确认清除。
 */
public final class SlotOwnership {
    private SlotOwnership(){}
    /** 分配槽位：先选没被卡占用且从没用过的；没有才复用旧槽位；全满返回 0。 */
    public static int chooseSlot(Set<Integer> occupied, Set<Integer> everUsed){
        for(int i=1;i<=10;i++) if(!occupied.contains(i)&&!everUsed.contains(i)) return i;
        for(int i=1;i<=10;i++) if(!occupied.contains(i)) return i;
        return 0;
    }
    /** 该槽位是否以前被别的账号用过（复用=可能残留旧登录）。 */
    public static boolean isReuse(Set<Integer> everUsed,int slot){
        return slot>=1&&slot<=10&&everUsed.contains(slot);
    }
    /** 打开账号页前是否必须弹确认：有待清除标记且正是这个账号。 */
    public static boolean needsClearPrompt(long pendingClearFor,long accountId){
        return pendingClearFor>0&&accountId>0&&pendingClearFor==accountId;
    }
    /** 账本归属与当前账号不一致且归属已知=串号风险，打开前也要确认。 */
    public static boolean ownerMismatch(long ownerId,long accountId){
        return ownerId>0&&accountId>0&&ownerId!=accountId;
    }
}
