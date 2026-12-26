package com.musecenter.musedashboard;
import android.app.*;
import android.content.*;
import android.os.Build;

public class ResetReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx,Intent intent){
        String name=intent.getStringExtra("name");
        if(name==null)name="Muse 账号";
        NotificationManager nm=(NotificationManager)ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if(nm==null)return;
        if(Build.VERSION.SDK_INT>=26){
            NotificationChannel ch=new NotificationChannel("reset","额度重置提醒",NotificationManager.IMPORTANCE_DEFAULT);
            nm.createNotificationChannel(ch);
        }
        Intent open=new Intent(ctx,MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi=PendingIntent.getActivity(ctx,0,open,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b=Build.VERSION.SDK_INT>=26
            ?new Notification.Builder(ctx,"reset"):new Notification.Builder(ctx);
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
         .setContentTitle("额度已重置")
         .setContentText("「"+name+"」到了重置时间，可以更新卡片额度了")
         .setContentIntent(pi).setAutoCancel(true);
        try{nm.notify((int)(System.currentTimeMillis()%100000),b.build());}catch(Exception ignored){}
    }
}
