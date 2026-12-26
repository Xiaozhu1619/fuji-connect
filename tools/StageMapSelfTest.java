package com.fujisuper.transfer.app;

public final class StageMapSelfTest {
    public static void main(String[] args) {
        Object[][] cases = {
            {"正在查找相机蓝牙，并探测相机 Wi-Fi…", 0},
            {"正在查找已配对的相机蓝牙…（无需进配对界面）", 0},
            {"正在等相机蓝牙信号…（已等待 18 秒，剩约 18 秒。相机放在拍摄界面、蓝牙开启即可，无需进配对页）", 0},
            {"正在查找相机蓝牙…（首次配对请让相机停在「配对注册」界面；已等待 12 秒，剩 78 秒）", 0},
            {"找到「X-T5」但不在配对注册状态。", 0},
            {"找到相机，正在连接蓝牙…", 0},
            {"正在和相机确认身份…", 0},
            {"正在重试连接相机蓝牙（第 2/3 次）…", 0},
            {"重连暂未成功：连接超时（自动继续重试）", 0},
            {"正在让相机打开 Wi-Fi…", 1},
            {"正在加入相机 Wi-Fi（FUJIFILM-X-H2-1234）…\n若弹出系统连接确认框，请点击「连接」。", 2},
            {"发现相机 Wi-Fi 热点在广播，正在直接加入相机 Wi-Fi…", 2},
            {"正在连接相机 Wi-Fi…", 2},
            {"蓝牙暂未响应，正在通过相机 Wi-Fi 继续连接…", 2},
            {"已连接相机 Wi-Fi，正在打开相册…", 3},
            {"已加入相机 Wi-Fi，正在打开相册…", 3},
            {"正在打开相册…", 3},
            {"正在与相机握手…", 3},
            {"已连上相机传图端口，正在等相机回应…", 3},
            {"相机还在忙上一次的连接（可能被其它 App 占用），正在等它…", 3},
            {"请在相机上按 MENU/OK 键，允许这台手机连接", 3},
            {"相机正在整理照片，照片多时要等一会儿…", 3}
        };
        int pass = 0;
        for (Object[] c : cases) {
            int got = StageMapper.forMessage((String) c[0]);
            int want = (Integer) c[1];
            if (got == want) pass++;
            else System.out.println("FAIL: \"" + c[0] + "\" -> " + got + " expected " + want);
        }
        System.out.println("StageMapSelfTest passed " + pass + "/" + cases.length);
        if (pass != cases.length) System.exit(1);
    }
}
