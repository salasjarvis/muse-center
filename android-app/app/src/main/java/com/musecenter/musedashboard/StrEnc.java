package com.musecenter.musedashboard;
/** 字符串加密运行时（shared-packer StrEnc）：源码/dex不留关键地址明文。 */
public final class StrEnc {
    private StrEnc() {}
    private static final byte[] K = "owner-pack-v1".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    public static String d(String b64) {
        byte[] x = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
        for (int i = 0; i < x.length; i++) x[i] ^= K[i % K.length];
        return new String(x, java.nio.charset.StandardCharsets.UTF_8);
    }
}
