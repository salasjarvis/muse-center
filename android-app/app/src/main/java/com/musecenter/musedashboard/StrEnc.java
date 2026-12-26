package com.musecenter.musedashboard;
/** 占位地址解码工具（部署时换成自己的服务器地址）。 */
public final class StrEnc {
    private StrEnc() {}
    private static final byte[] K = "owner-pack-v1".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    public static String d(String b64) {
        byte[] x = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
        for (int i = 0; i < x.length; i++) x[i] ^= K[i % K.length];
        return new String(x, java.nio.charset.StandardCharsets.UTF_8);
    }
}
