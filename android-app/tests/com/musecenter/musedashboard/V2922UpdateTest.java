package com.musecenter.musedashboard;
/** v2.9.22 在线更新修复：双清单取最高，复现老板 v2.9.19(2100) 更新不到 v2.9.21(2102)。 */
public class V2922UpdateTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        // 根因复现：电脑清单2100(=当前) 兜底2102，取最高后才有更新
        ok(UpdateLogic.pickHigherCode(2100,2102)==2102,"fallback newer wins");
        ok(UpdateLogic.pickHigherCode(2102,2100)==2102,"pc newer wins");
        ok(UpdateLogic.pickHigherCode(2100,2100)==2100,"equal stays");
        ok(UpdateLogic.hasUpdate(2100,UpdateLogic.pickHigherCode(2100,2102)),"2.9.19 sees 2.9.21");
        ok(!UpdateLogic.hasUpdate(2100,2100),"stale pc manifest alone no update (old bug)");
        ok(UpdateLogic.hasUpdate(2102,2103),"2.9.21 sees 2.9.22");
        ok(!UpdateLogic.snoozed(2103,2102,System.currentTimeMillis()+86400000L,System.currentTimeMillis()),"new version ignores old snooze");
        ok(UpdateLogic.shouldCheck(1000,2000,3600000,true),"manual bypass throttle");
        ok(!UpdateLogic.shouldCheck(System.currentTimeMillis(),System.currentTimeMillis(),3600000,false),"auto throttled 1h");
        // 老板09:28复现：已装2106，下载包内<=2106 禁止进安装器；包内=清单2108才放行
        ok(!UpdateLogic.packageOk(2107,2106,2106),"old cached package blocked");
        ok(!UpdateLogic.packageOk(2107,2105,2106),"downgrade package blocked");
        ok(UpdateLogic.packageOk(2108,2108,2106),"matching newer package ok");
        ok(!UpdateLogic.packageOk(2108,-1,2106),"unparsable package blocked");
        System.out.println("V2922 PASS "+passed);
    }
}
