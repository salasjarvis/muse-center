package com.musecenter.musedashboard;
import android.content.*;
import org.json.*;
import java.text.SimpleDateFormat;
import java.util.*;

// 每日额度统计：每天自动以当天首次读数为基准清零当天增量，之后每次读数累积增量。
// used 为周期已用百分比，extra 为额外额度余额（亿）。周期重置导致 used 变小时，
// 按新周期已用值计入当天（重置时刻不明，这是可核对的下限口径，界面已注明）。
public class QuotaStore {
    static SharedPreferences prefs(Context c){return c.getSharedPreferences("dashboard",Context.MODE_PRIVATE);}
    static String dayKey(long t){return new SimpleDateFormat("yyyy-MM-dd",Locale.CHINA).format(new Date(t));}
    static JSONObject root(Context c){
        try{return new JSONObject(prefs(c).getString("quota_daily_v1","{}"));}catch(Exception e){return new JSONObject();}
    }
    static void save(Context c,JSONObject r){prefs(c).edit().putString("quota_daily_v1",r.toString()).apply();}
    static JSONObject dayObj(JSONObject r,String day)throws Exception{
        JSONObject h=r.optJSONObject("history"); if(h==null){h=new JSONObject();r.put("history",h);}
        JSONObject d=h.optJSONObject(day); if(d==null){d=new JSONObject();h.put(day,d);}
        return d;
    }
    // baselineOnly=true 只建当天基准不累积（打开额度页时用已知值建基准）
    public static synchronized void record(Context c,long id,String name,int used,double extra,boolean baselineOnly){
        if(id<=0)return;
        try{
            JSONObject r=root(c); String today=dayKey(System.currentTimeMillis());
            JSONObject d=dayObj(r,today); String k=String.valueOf(id);
            JSONObject e=d.optJSONObject(k);
            if(e==null){
                // 首次读数只建基准，增量记0，绝不把历史用量算进今天
                e=new JSONObject(); e.put("name",name==null?"":name);
                e.put("baseUsed",used); e.put("lastUsed",used); e.put("usedToday",0.0);
                e.put("baseExtra",extra); e.put("lastExtra",extra); e.put("extraUsedToday",0.0);
                e.put("provisional",baselineOnly); // 用旧值建的临时基准，首次真实读数重建
                e.put("ts",System.currentTimeMillis()); d.put(k,e);
            }else if(!baselineOnly&&e.optBoolean("provisional",false)){
                // 临时基准作废：首次真实读数重新建基准，增量0（修首日78百分点误算）
                if(name!=null&&!name.isEmpty())e.put("name",name);
                e.put("baseUsed",used); e.put("lastUsed",used); e.put("usedToday",0.0);
                e.put("baseExtra",extra); e.put("lastExtra",extra); e.put("extraUsedToday",0.0);
                e.put("provisional",false); e.put("ts",System.currentTimeMillis());
            }else if(!baselineOnly){
                if(name!=null&&!name.isEmpty())e.put("name",name);
                int lastUsed=e.optInt("lastUsed",-1);
                if(used>=0){
                    double add=0;
                    if(lastUsed<0)add=0;
                    else if(used>lastUsed)add=used-lastUsed;
                    else add=0; // 下降只保留高水位，抖动回升不重复累加
                    e.put("usedToday",e.optDouble("usedToday",0)+add);
                    if(lastUsed<0||used>lastUsed)e.put("lastUsed",used);
                }
                double lastExtra=e.optDouble("lastExtra",-1);
                if(extra>=0){
                    if(lastExtra>=0&&extra<lastExtra)
                        e.put("extraUsedToday",e.optDouble("extraUsedToday",0)+(lastExtra-extra));
                    if(lastExtra<0||extra<lastExtra)e.put("lastExtra",extra);
                }
                e.put("ts",System.currentTimeMillis());
            }
            // 只保留近 90 天
            JSONObject h=r.optJSONObject("history");
            if(h!=null){List<String> old=new ArrayList<>();
                Iterator<String> it=h.keys(); String cutoff=dayKey(System.currentTimeMillis()-90L*86400000L);
                while(it.hasNext()){String dk=it.next(); if(dk.compareTo(cutoff)<0)old.add(dk);}
                for(String dk:old)h.remove(dk);}
            save(c,r);
        }catch(Exception ignored){}
    }
    public static JSONObject todayEntry(Context c,long id){
        try{JSONObject r=root(c);JSONObject h=r.optJSONObject("history");if(h==null)return null;
            JSONObject d=h.optJSONObject(dayKey(System.currentTimeMillis()));if(d==null)return null;
            return d.optJSONObject(String.valueOf(id));}catch(Exception e){return null;}
    }
    // 近 days 天每天汇总：[日期, usedToday合计(百分点), extraUsedToday合计(亿)]
    public static List<Object[]> totals(Context c,int days){
        List<Object[]> out=new ArrayList<>();
        JSONObject h=root(c).optJSONObject("history");
        for(int i=days-1;i>=0;i--){
            String dk=dayKey(System.currentTimeMillis()-i*86400000L);
            double u=0,x=0;
            JSONObject d=h==null?null:h.optJSONObject(dk);
            if(d!=null){Iterator<String> it=d.keys();
                while(it.hasNext()){JSONObject e=d.optJSONObject(it.next());if(e==null)continue;
                    u+=e.optDouble("usedToday",0);x+=e.optDouble("extraUsedToday",0);}}
            out.add(new Object[]{dk,u,x});
        }
        return out;
    }
    // 重置今日统计：清掉今天全部增量与基准，下次真实读数重新建基准（增量0）
    // 清零全部每日统计（错误数据一键清掉，下次真实读数重新建基准）
    public static synchronized void resetAll(Context c){
        try{prefs(c).edit().remove("quota_daily_v1").apply();}catch(Exception ignored){}
    }
    public static synchronized void resetToday(Context c){
        try{JSONObject r=root(c);JSONObject h=r.optJSONObject("history");
            if(h!=null)h.remove(dayKey(System.currentTimeMillis()));
            save(c,r);}catch(Exception ignored){}
    }
}
