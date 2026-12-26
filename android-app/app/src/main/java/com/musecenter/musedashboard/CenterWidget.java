package com.musecenter.musedashboard;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;
/** 桌面小部件：点开 Muse中心，显示版本与待处理提示（数据来自本机缓存）。 */
public class CenterWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context ctx, AppWidgetManager mgr, int[] ids) {
        for (int id : ids) {
            RemoteViews v = new RemoteViews(ctx.getPackageName(), R.layout.widget_center);
            String pending = ctx.getSharedPreferences("widget", Context.MODE_PRIVATE).getString("pending", "");
            v.setTextViewText(R.id.widget_title, "Muse中心 v" + BuildVersion.NAME);
            v.setTextViewText(R.id.widget_sub, pending.isEmpty() ? "点开查看任务群" : pending);
            Intent i = new Intent(ctx, MainActivity.class);
            PendingIntent pi = PendingIntent.getActivity(ctx, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            v.setOnClickPendingIntent(R.id.widget_root, pi);
            mgr.updateAppWidget(id, v);
        }
    }
}
