package com.musecenter.musedashboard;
/** v2.9.19 总分工隔离/回复头/批准回执逻辑。 */
public class V2919LogicTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        ok(ChatMode.TOTAL_DIVISION.equals(ChatMode.normalize("chief")),"chief alias total");
        ok("总分工模式".equals(ChatMode.label(ChatMode.TOTAL_DIVISION)),"total label");
        ok("total_division".equals(ChatMode.channelForMode(ChatMode.TOTAL_DIVISION)),"total channel isolated");
        ok("total_division".equals(ChatMode.partitionForMode(ChatMode.TOTAL_DIVISION)),"total partition isolated");
        ok(ChatMode.partitionMatches("total_division","total_division"),"total in total");
        ok(!ChatMode.partitionMatches("normal","total_division"),"total not in normal");
        ok(!ChatMode.partitionMatches("discussion","total_division"),"total not in discussion");
        ok(!ChatMode.partitionMatches("total_division","normal"),"normal not in total");
        ok(!ChatMode.partitionMatches("total_division","discuss"),"discuss not in total");
        ok(ChatMode.partitionMatches("normal","normal"),"normal in normal");
        ok("total_division".equals(ChatMode.explicitPartition("chief")),"explicit chief partition");
        String h=ReplyHeader.header("total_division","语音控制",true,true);
        ok("【模式：总分工｜任务：有｜跟踪：是｜任务名：语音控制】".equals(h),"header exact");
        ok(ReplyHeader.hasHeader(h+"\n内容"),"has header");
        ok(h.equals(ReplyHeader.extract(h+"\n内容")),"extract header");
        ok("内容".equals(ReplyHeader.strip(h+"\n内容")),"strip header");
        ok(!ReplyHeader.hasHeader("普通回复"),"no header plain");
        String h2=ReplyHeader.header("normal","",false,false);
        ok(h2.contains("任务：无")&&h2.contains("跟踪：否")&&h2.contains("任务名：无"),"header no task");
        ok("待回馈·是否已收到批准".equals(ReplyHeader.receiptLabel("pending_ack")),"receipt pending label");
        ok("已回馈·已收到批准".equals(ReplyHeader.receiptLabel("acknowledged")),"receipt ack label");
        ok("已回馈·已执行中".equals(ReplyHeader.receiptLabel("executing")),"receipt executing label");
        ok("已回馈·已完成执行".equals(ReplyHeader.receiptLabel("completed")),"receipt completed label");
        ok(ReplyHeader.receiptPending("pending_ack")&&ReplyHeader.receiptPending("executing")
            &&!ReplyHeader.receiptPending("completed"),"receipt pending states");
        ok("acknowledged".equals(ReplyHeader.nextReceiptStage("pending_ack")),"next ack");
        ok("executing".equals(ReplyHeader.nextReceiptStage("acknowledged")),"next executing");
        ok("completed".equals(ReplyHeader.nextReceiptStage("executing")),"next completed");
        ok("".equals(ReplyHeader.nextReceiptStage("completed")),"no next after completed");
        ok("回馈已收到".equals(ReplyHeader.nextReceiptAction("pending_ack")),"action ack");
        System.out.println("V2919 PASS "+passed);
    }
}
