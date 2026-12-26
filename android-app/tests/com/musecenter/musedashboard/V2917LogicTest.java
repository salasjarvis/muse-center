package com.musecenter.musedashboard;
/** v2.9.17 在线更新逻辑：新版判定/强制/稍后/节流/校验/进度/地址。 */
public class V2917LogicTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        ok(UpdateLogic.hasUpdate(2097,2098),"newer pops");
        ok(!UpdateLogic.hasUpdate(2098,2098),"same no pop");
        ok(!UpdateLogic.hasUpdate(2098,2097),"older no pop");
        ok(!UpdateLogic.hasUpdate(-1,2098),"unknown current no pop");
        ok(UpdateLogic.isForce(true,2097,0),"force flag");
        ok(UpdateLogic.isForce(false,2090,2095),"below min force");
        ok(!UpdateLogic.isForce(false,2097,2095),"above min not force");
        ok(UpdateLogic.snoozed(2098,2098,2000,1000),"snoozed same version");
        ok(!UpdateLogic.snoozed(2099,2098,2000,1000),"newer version ignores snooze");
        ok(!UpdateLogic.snoozed(2098,2098,2000,3000),"snooze expired");
        ok(!UpdateLogic.shouldCheck(1000,2000,6000,false),"throttled");
        ok(UpdateLogic.shouldCheck(1000,8000,6000,false),"interval passed");
        ok(UpdateLogic.shouldCheck(1000,2000,6000,true),"manual bypass");
        ok(UpdateLogic.shouldCheck(0,2000,6000,false),"first check");
        ok(UpdateLogic.sizeOk(100,100)&&!UpdateLogic.sizeOk(100,99)&&!UpdateLogic.sizeOk(0,0),"size check");
        String sha="a".repeat(64);
        ok(UpdateLogic.shaOk(sha,sha.toUpperCase()),"sha case-insensitive");
        ok(!UpdateLogic.shaOk(sha,"b".repeat(64)),"sha mismatch");
        ok(!UpdateLogic.shaOk("zz",sha),"sha bad expected");
        ok(UpdateLogic.percent(50,200)==25&&UpdateLogic.percent(300,200)==100&&UpdateLogic.percent(1,0)==-1,"percent");
        ok(UpdateLogic.formatSize(512626).endsWith("KB")||UpdateLogic.formatSize(512626).endsWith("MB"),"format size");
        ok(UpdateLogic.urlOk("https://x/a.apk")&&UpdateLogic.urlOk("/download/a.apk"),"url ok");
        ok(!UpdateLogic.urlOk("http://x/a.apk")&&!UpdateLogic.urlOk("/download/../x")&&!UpdateLogic.urlOk(null),"url reject");
        System.out.println("V2917 PASS "+passed);
    }
}
