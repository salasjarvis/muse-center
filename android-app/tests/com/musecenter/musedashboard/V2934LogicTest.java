package com.musecenter.musedashboard;
/** v2.9.34：新回复格式【消息状态】+空一行+【消息内容】解析不重复堆叠。 */
public class V2934LogicTest {
    static int passed=0;
    static void ok(boolean c,String n){if(!c)throw new AssertionError("FAIL "+n);passed++;System.out.println("ok - "+n);}
    public static void main(String[]a){
        ok(BuildVersion.NAME.equals("2.9.34")&&BuildVersion.CODE==2115,"version 2.9.34/2115");
        String body="【消息状态】\n"
            +"模式：总分工｜任务ID：12｜任务名：整改汇报｜跟踪：是｜消息ID：345｜mention_id：67｜"
            +"状态：处理中｜负责人：卧龙｜唤醒名单：凤雏、卧龙｜merged关闭数：2｜时间：2026-12-25 10:30:00\n"
            +"\n【消息内容】\n已开始整改，预计十分钟。";
        MessageStatusFormat.Parsed p=MessageStatusFormat.parse(body);
        ok(p.hasStatus,"parse has status");
        ok("已开始整改，预计十分钟。".equals(p.content),"content separated: "+p.content);
        ok(!p.content.contains("消息状态")&&!p.content.contains("mention_id"),
            "content no status duplication");
        String line=p.statusLine();
        ok(line.startsWith("【消息状态】"),"status line heading");
        ok(line.contains("模式：总分工"),"line mode");
        ok(line.contains("任务：#12 整改汇报"),"line task id+name merged: "+line);
        ok(line.contains("跟踪：是"),"line tracking");
        ok(line.contains("消息ID：345"),"line message id");
        ok(line.contains("mention_id：67"),"line mention id");
        ok(line.contains("状态：处理中"),"line status");
        ok(line.contains("负责人：卧龙"),"line owner");
        ok(line.contains("唤醒名单：凤雏、卧龙"),"line wake names");
        ok(line.contains("merged关闭数：2"),"line merged closed");
        ok(line.contains("时间：2026-12-25 10:30:00"),"line time");
        ok(line.indexOf("模式")<line.indexOf("任务")&&line.indexOf("任务")<line.indexOf("跟踪")
            &&line.indexOf("状态")<line.indexOf("负责人"),"line field order");
        // 每字段一行写法也认
        MessageStatusFormat.Parsed lines=MessageStatusFormat.parse(
            "【消息状态】\n模式：普通\n状态：已回复\n负责人：颜良\n\n【消息内容】\n收到，已处理。");
        ok(lines.hasStatus&&"已回复".equals(lines.get("status")),"line-per-field parse");
        ok("收到，已处理。".equals(lines.content),"line-per-field content");
        // 内联状态区
        MessageStatusFormat.Parsed inline=MessageStatusFormat.parse(
            "【消息状态：模式：讨论｜状态：已唤醒】\n\n【消息内容】\n开始讨论");
        ok(inline.hasStatus&&"讨论".equals(inline.get("mode")),"inline status parse");
        ok("开始讨论".equals(inline.content),"inline content");
        // 无内容标记：空行后是正文
        MessageStatusFormat.Parsed noMark=MessageStatusFormat.parse(
            "【消息状态】\n模式：普通｜状态：已发送\n\n正文在这里");
        ok("正文在这里".equals(noMark.content),"no content marker fallback");
        // 旧回复头解析成状态区，正文去头不重复
        MessageStatusFormat.Parsed old=MessageStatusFormat.parse(
            "【模式：普通｜任务：有｜跟踪：是｜任务名：旧任务】\n旧正文");
        ok(old.hasStatus&&old.statusLine().contains("任务：旧任务"),"old header unified: "+old.statusLine());
        ok("旧正文".equals(old.content),"old header content stripped");
        // 普通聊天不吃、不编造状态区
        MessageStatusFormat.Parsed plain=MessageStatusFormat.parse("大家好，今天进度正常");
        ok(!plain.hasStatus&&"大家好，今天进度正常".equals(plain.content),"plain chat untouched");
        // 只有内容标记去标记
        MessageStatusFormat.Parsed only=MessageStatusFormat.parse("【消息内容】\n只有正文");
        ok(!only.hasStatus&&"只有正文".equals(only.content),"only content heading");
        // 缺字段不编造 + JSON 补缺不覆盖正文状态区
        MessageStatusFormat.Parsed sparse=MessageStatusFormat.parse(
            "【消息状态】\n状态：已收到\n\n【消息内容】\n收到");
        ok(!sparse.statusLine().contains("负责人"),"missing field not fabricated");
        sparse.putIfAbsent("owner","文丑");
        sparse.putIfAbsent("status","已完成");
        ok(sparse.statusLine().contains("负责人：文丑"),"fill missing from row fields");
        ok(sparse.statusLine().contains("状态：已收到"),"body status wins over fill");
        // acked 状态文案仍区分已收到≠已处理（与跟踪口径一致）
        ok("已收到·待处理".equals(TaskTracking.label(
            MessageStatusFormat.parse("【消息状态】\n状态：acked\n\n【消息内容】\nx").get("status"))),
            "acked in status zone not handled");
        System.out.println("V2934LogicTest PASS "+passed);
    }
}
