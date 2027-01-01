package com.fujixfer.app;

public final class LogKindTest {
    public static void main(String[] args) {
        check("  缩略图 DSCF0001.JPG 读取失败，耗时 52 ms", LogKind.CAMERA, true);
        check("BLE 已连接", LogKind.CAMERA, false);
        check("应用进入前台", LogKind.APP, false);
        check("查看器：关闭动画失败", LogKind.APP, true);
        check("相机网络可用 (onAvailable)", LogKind.WIFI, false);
        check("手机已断开相机网络 (onLost)", LogKind.WIFI, true);
        check("Wi-Fi 连接失败", LogKind.WIFI, true);
        check("USB bulk-in 传输超时", LogKind.CAMERA, true);
        System.out.println("8 diagnostic log checks passed");
    }

    private static void check(String text, LogKind kind, boolean error) {
        if (LogKind.Companion.guess(text) != kind || LogKind.Companion.looksLikeError(text) != error)
            throw new AssertionError(text);
    }
}
