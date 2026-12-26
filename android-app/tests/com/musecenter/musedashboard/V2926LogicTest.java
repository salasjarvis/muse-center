package com.musecenter.musedashboard;
/** v2.9.26：回复头单轨/版本单点/总分工分区优先。 */
public class V2926LogicTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        ok(BuildVersion.CODE>=2107,"version code monotonic");
        String srv="【模式：总分工｜任务：有｜跟踪：是｜任务名：语音】";
        ok(srv.equals(ReplyHeader.displayHeader(srv,"total_division","语音",true,true,42)),
           "server header verbatim no appended id");
        ok(!ReplyHeader.displayHeader("","total_division","语音",true,true,42).contains("任务ID"),
           "field header same format as server");
        ok(ChatMode.PARTITION_TOTAL_DIVISION.equals(ChatMode.explicitPartition("total_division")),
           "total partition explicit");
        ok(!ChatMode.partitionMatches(ChatMode.PARTITION_NORMAL,"total_division"),
           "total not in normal");
        ok(!ChatMode.partitionMatches(ChatMode.PARTITION_TOTAL_DIVISION,"normal"),
           "normal not in total");
        System.out.println("V2926 PASS "+passed);
    }
}
