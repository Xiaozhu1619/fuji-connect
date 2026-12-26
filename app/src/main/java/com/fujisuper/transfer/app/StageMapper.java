package com.fujisuper.transfer.app;

/**
 * Pure-Java UI-only classifier mapping existing status strings to 4 visual stages:
 * 0 = Bluetooth connect, 1 = open camera hotspot, 2 = join camera Wi-Fi, 3 = handshake & read gallery.
 * Must NOT match generic "Wi-Fi" words in Bluetooth search texts such as "并探测相机 Wi-Fi".
 */
public final class StageMapper {
    private StageMapper() {}

    public static int forMessage(String m) {
        if (m == null || m.isEmpty()) return 0;

        // Stage 3: PTP handshake / gallery reading (specific protocol strings).
        if (m.contains("握手") || m.contains("相册") || m.contains("传图端口") || m.contains("确认连接")
                || m.contains("MENU/OK") || m.contains("整理照片") || m.contains("回应握手")
                || m.contains("等相机回应") || m.contains("忙上一次")) {
            return 3;
        }

        // Stage 2: explicit Wi-Fi joining / Wi-Fi-only continuation (NOT mere mention of probing Wi-Fi).
        if (m.contains("正在加入相机 Wi-Fi") || m.contains("正在连接相机 Wi-Fi")
                || m.contains("已加入相机 Wi-Fi") || m.contains("加入相机 Wi-Fi（")
                || m.contains("热点在广播") || m.contains("直接加入") || m.contains("继续连接相机 Wi-Fi")
                || m.contains("通过相机 Wi-Fi 继续") || m.contains("使用当前连接的 Wi-Fi")
                || m.contains("系统连接确认框") || m.contains("没有连上相机 Wi-Fi")) {
            return 2;
        }

        // Stage 1: camera being asked to open its Wi-Fi hotspot via BLE.
        if (m.contains("打开 Wi-Fi") || m.contains("开启 Wi-Fi") || m.contains("唤醒") || m.contains("AP 状态")) {
            return 1;
        }

        // Everything else during an active flow is BLE scanning/pairing/handshake on GATT (stage 0).
        // Includes: "正在查找相机蓝牙，并探测相机 Wi-Fi…", "正在等相机蓝牙信号…", "正在和相机确认身份…" etc.
        return 0;
    }
}
