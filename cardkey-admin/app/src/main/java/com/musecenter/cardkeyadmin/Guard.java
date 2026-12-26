package com.musecenter.cardkeyadmin;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Debug;
import android.os.Process;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.util.Locale;
/** Runtime hardening: signature, debugger and injection checks. */
public final class Guard {
    private static WeakReference<Context> ref;
    private static volatile boolean watching;
    private Guard() {}
    public static String s(int seed, int... data) {
        char[] out = new char[data.length];
        int x = seed;
        for (int i = 0; i < data.length; i++) {
            x = x * 1103515245 + 12345 + i * 97;
            int k = ((x >> 16) ^ (x >> 7) ^ seed ^ (i * 31)) & 0xff;
            out[i] = (char) (data[i] ^ k);
        }
        return new String(out);
    }
    public static void check(Context ctx) {
        if (ctx != null) ref = new WeakReference<>(ctx.getApplicationContext());
        Context c = ctx != null ? ctx : (ref == null ? null : ref.get());
        if (bad(c)) kill();
        watch();
    }
    private static boolean bad(Context c) {
        try {
            if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) return true;
            if (c != null && (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) return true;
            if (c != null && !signatureOk(c)) return true;
            if (tracer() != 0) return true;
            if (injected()) return true;
        } catch (Throwable ignored) {}
        return false;
    }
    private static boolean signatureOk(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(),
                    PackageManager.GET_SIGNING_CERTIFICATES);
            Signature[] sigs = pi.signingInfo == null ? null : pi.signingInfo.getApkContentsSigners();
            if (sigs == null || sigs.length != 1) return false;
            byte[] d = MessageDigest.getInstance(Guard.s(324508650,206,143,167,137,1,97,55)).digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Guard.s(324508651,5,88,221,193), b));
            String expected = Guard.s(324508652,125,41,231,214,127,1,255,99,115,75,118,167,235,198,134,22,99,189,36,125,33,230,124,152,224,36,112,36,73,94,229,35,158,0,157,226,38,195,192,222,83,169,202,129,134,183,31,138,130,100,67,78,28,194,96,161,136,195,207,26,186,231,205,151);
            return MessageDigest.isEqual(sb.toString().getBytes(Guard.s(324508653,49,13,149,105,54)),
                    expected.toLowerCase(Locale.US).getBytes(Guard.s(324508654,110,255,137,98,66)));
        } catch (Throwable e) { return false; }
    }
    private static int tracer() {
        try (BufferedReader r = new BufferedReader(new FileReader(Guard.s(324508660,140,51,218,31,216,238,7,155,135,217,81,87,1,147,141,202,42)))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.startsWith(Guard.s(324508661,138,222,200,26,142,46,150,114,182,219)))
                    return Integer.parseInt(line.substring(10).trim());
            }
        } catch (Throwable ignored) {}
        return 0;
    }
    private static boolean injected() {
        String[] marks = {Guard.s(324508670,46,114,97,97,47), Guard.s(324508671,12,113,80,103,184,166), Guard.s(324508672,138,236,173,221,120,82),
                Guard.s(324508673,55,113,167,122,33,208), Guard.s(324508674,97,15,176,104,1,250,24,58,186)};
        try (BufferedReader r = new BufferedReader(new FileReader(Guard.s(324508675,11,34,169,109,5,114,27,6,213,44,216,212,10,12,171)))) {
            String line;
            while ((line = r.readLine()) != null) {
                String low = line.toLowerCase(Locale.US);
                for (String m : marks) if (low.contains(m)) return true;
            }
        } catch (Throwable ignored) {}
        try {
            File[] tasks = new File(Guard.s(324508676,110,191,213,101,61,216,35,97,250,204,244,125,135,150,217)).listFiles();
            if (tasks != null) for (File t : tasks) {
                try (BufferedReader r = new BufferedReader(new FileReader(new File(t, Guard.s(324508677,155,136,253,97))))) {
                    String name = r.readLine();
                    if (name != null) {
                        String low = name.toLowerCase(Locale.US);
                        for (String m : marks) if (low.contains(m)) return true;
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        try {
            Class.forName(Guard.s(324508678,252,108,189,68,81,190,205,248,45,151,100,147,232,141,155,111,148,75,130,43,86,121,148,248,176,220,139,49,57,185,207,63,237,136,240));
            return true;
        } catch (Throwable ignored) {}
        return false;
    }
    private static void watch() {
        if (watching) return;
        watching = true;
        Thread t = new Thread(() -> {
            while (true) {
                try { Thread.sleep(3000); } catch (Throwable ignored) {}
                Context c = ref == null ? null : ref.get();
                if (bad(c)) kill();
            }
        });
        t.setDaemon(true);
        t.start();
    }
    private static void kill() {
        try { Process.killProcess(Process.myPid()); } catch (Throwable ignored) {}
        System.exit(0);
    }
}
