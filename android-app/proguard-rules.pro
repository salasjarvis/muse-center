# Muse中心 R8 全量混淆（shared-packer 流水线，2026-12-25 加壳版接入）
-optimizationpasses 5
-allowaccessmodification
-repackageclasses ''
-mergeinterfacesaggressively
-overloadaggressively
-dontpreverify
-dontwarn **
-keepattributes RuntimeVisibleAnnotations,Signature
-assumenosideeffects class android.util.Log { public static *** d(...); public static *** v(...); public static *** i(...); public static *** w(...); public static *** e(...); }
# Manifest 组件类名必须保留（系统按名实例化，含多进程槽位 Activity/Service）
-keep public class * extends android.app.Activity { public <init>(); }
-keep public class * extends android.app.Service { public <init>(); }
-keep public class * extends android.content.BroadcastReceiver { public <init>(); }
-keep public class * extends android.content.ContentProvider { public <init>(); }
-keep public class * extends android.app.Application { public <init>(); }
# sherpa-onnx JNI：native 方法与回调类名/字段不可混淆
-keep class com.k2fsa.sherpa.onnx.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
-keepclassmembers class * { @android.webkit.JavascriptInterface <methods>; }
-keepclassmembers enum * { public static **[] values(); public static ** valueOf(java.lang.String); }

# 槽位 Activity/Service 的进程隔离入口方法不可混淆改名（suffix/quotaMode/slot），
# 防 R8 改名不一致导致槽位页打不开/串号；组件名本身已由上面的 keep 保留
-keepclassmembers public class * extends com.musecenter.musedashboard.BrowserActivity {
    java.lang.String suffix(); boolean quotaMode();
}
-keepclassmembers public class * extends com.musecenter.musedashboard.NativeSlotService {
    int slot();
}
-keep class com.musecenter.musedashboard.OpenGuard { *; }

# androidx.webkit 胶水层按类名反射 + support_lib_boundary 接口由 WebView APK 实现，
# 类名/成员改名会导致 ApiFeature 静态初始化 ExceptionInInitializerError，账号页打不开
-keep class androidx.webkit.** { *; }
-keep interface org.chromium.support_lib_boundary.** { *; }
-keep class org.chromium.support_lib_boundary.** { *; }
