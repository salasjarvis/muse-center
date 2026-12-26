package com.musecenter.musedashboard;
import java.util.regex.*;
/** 额度统一口径：总额=周额度+赠送额度；已用=周额度×已用%；剩余=总额-已用；百分比=已用÷总额。单位亿词元。 */
final class QuotaMath {
    private QuotaMath(){}
    static double totalYi(double weeklyYi,double giftYi){return Math.max(0,weeklyYi)+Math.max(0,giftYi);}
    static double usedYi(int usedPct,double weeklyYi){return Math.max(0,weeklyYi)*Math.max(0,Math.min(100,usedPct))/100.0;}
    static double remainingYi(int usedPct,double weeklyYi,double giftYi){
        return Math.max(0,totalYi(weeklyYi,giftYi)-usedYi(usedPct,weeklyYi));}
    static double pct(int usedPct,double weeklyYi,double giftYi){
        double t=totalYi(weeklyYi,giftYi); if(t<=0)return usedPct;
        return usedYi(usedPct,weeklyYi)/t*100.0;}
    static String num(double v){
        if(v==Math.floor(v))return String.valueOf((long)v);
        if(v>=100)return String.valueOf(Math.round(v));
        if(v>=10)return String.valueOf(Math.round(v*10)/10.0);
        return String.valueOf(Math.round(v*100)/100.0);}
    /** 统一显示：已用具体数/总额（百分比）· 剩具体数。周额度未知时不编造总额，明示赠送剩余。 */
    static String line(int usedPct,double weeklyYi,double giftYi){
        if(usedPct<0)return giftYi>0?("剩赠送 "+num(giftYi)+"亿词元"):"额度待读取";
        if(weeklyYi>0){
            return "已用 "+num(usedYi(usedPct,weeklyYi))+"亿/总 "+num(totalYi(weeklyYi,giftYi))
                +"亿词元（"+num(pct(usedPct,weeklyYi,giftYi))+"%）· 剩 "
                +num(remainingYi(usedPct,weeklyYi,giftYi))+"亿";
        }
        // 百分比口径是总额（周+赠送）；周额度具体数未知时不拿周百分比冒充总额百分比
        String s="总额待读周额度";
        if(giftYi>0)s+=" · 剩赠送 "+num(giftYi)+"亿词元";
        return s;
    }
    /** 从页面/标签文字解析周额度具体数（亿）。只认周额度/每周/weekly 上下文，不猜。 */
    static double parseWeeklyYi(String text){
        if(text==null)return 0;
        Matcher m=Pattern.compile("(?i)(周额度|每周额度|每周|weekly[^\\d]{0,20}?(quota|limit|allowance)?)[^\\d]{0,30}?(\\d+(?:\\.\\d+)?)\\s*(亿|billion|million|万|B)?").matcher(text);
        while(m.find()){
            double v=Double.parseDouble(m.group(3)); String u=m.group(4);
            double yi=toYi(v,u);
            if(yi>0&&yi<100000)return yi;
        }
        // "X亿/周" 形式
        m=Pattern.compile("(\\d+(?:\\.\\d+)?)\\s*亿\\s*/\\s*周").matcher(text);
        if(m.find())return Double.parseDouble(m.group(1));
        return 0;
    }
    static double toYi(double v,String unit){
        if(unit==null)return v>=1000000?v/100000000.0:0; // 裸小数字单位不明，不猜
        String u=unit.toLowerCase(java.util.Locale.ROOT);
        if(u.equals("亿"))return v;
        if(u.equals("billion")||u.equals("b"))return v*10;
        if(u.equals("million"))return v/100.0;
        if(u.equals("万"))return v/10000.0;
        return 0;
    }
}
