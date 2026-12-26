package com.fujisuper.transfer.app;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;

import com.fujisuper.transfer.core.FujiBleProtocol;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * In-app diagnostic ring buffer so a user on another phone can send back the exact BLE/Wi-Fi failure
 * without a computer, USB debugging, or logcat permissions. Pairing keys are never exported in clear.
 */
public final class DiagLog {
    private static final int MAX_LINES = 800;
    private static final Object LOCK = new Object();
    private static final ArrayDeque<String> lines = new ArrayDeque<>();
    private static final Map<String, String> rawLastSig = new HashMap<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private static final LinkedBlockingQueue<String> fileQueue = new LinkedBlockingQueue<>();
    private static File logDir;
    private static File currentFile;
    private static volatile boolean writerStarted = false;

    private DiagLog() {}

    /** Optional disk persistence (last 4 session files kept) like tiaxter DebugLog: survives crashes/restarts. */
    public static synchronized void init(Context ctx) {
        if (writerStarted) return;
        try {
            File d = new File(ctx.getApplicationContext().getFilesDir(), "diag_logs");
            if (!d.exists() && !d.mkdirs()) return;
            File[] old = d.listFiles((dir, name) -> name.startsWith("diag-") && name.endsWith(".txt"));
            if (old != null) {
                java.util.Arrays.sort(old, (a, b) -> a.getName().compareTo(b.getName()));
                for (int i = 0; i < Math.max(0, old.length - 3); i++) {
                    // ignore delete failure
                    boolean ignored = old[i].delete();
                }
            }
            String name = "diag-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".txt";
            logDir = d;
            currentFile = new File(d, name);
            writerStarted = true;
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "fuji-diag-log");
                t.setDaemon(true);
                return t;
            }).scheduleWithFixedDelay(DiagLog::flushToFile, 1, 1, TimeUnit.SECONDS);
            add("APP", "诊断日志文件已创建: " + name);
        } catch (RuntimeException ignored) {
        }
    }

    private static void flushToFile() {
        List<String> batch = new ArrayList<>();
        fileQueue.drainTo(batch);
        if (batch.isEmpty()) return;
        File f = currentFile;
        if (f == null) return;
        try {
            try (OutputStreamWriter w = new OutputStreamWriter(new java.io.FileOutputStream(f, true), StandardCharsets.UTF_8)) {
                for (String s : batch) w.write(s + "\n");
            }
        } catch (Exception ignored) {
        }
    }

    public static void add(String tag, String msg) {
        if (msg == null) msg = "null";
        synchronized (LOCK) {
            String stamp;
            synchronized (FMT) {
                stamp = FMT.format(new Date());
            }
            String line = stamp + " [" + tag + "] " + msg;
            lines.addLast(line);
            while (lines.size() > MAX_LINES) lines.removeFirst();
            fileQueue.offer(line);
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            lines.clear();
        }
        fileQueue.clear();
        add("APP", "屏幕预览已清空（历史文件仍保留）");
    }

    /** Writes header + recent session files into one .txt under cache/share for sharing as a file attachment. */
    public static File exportFile(Context ctx) {
        flushToFile();
        try {
            File dir = new File(ctx.getApplicationContext().getCacheDir(), "share");
            if (!dir.exists() && !dir.mkdirs()) return null;
            File[] olds = dir.listFiles((d, name) -> name.startsWith("fuji-super-log-"));
            if (olds != null) for (File f : olds) {
                boolean ignored = f.delete();
            }
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
            File out = new File(dir, "fuji-super-log-" + stamp + ".txt");
            StringBuilder sb = new StringBuilder();
            sb.append(exportReportHeader(ctx)).append('\n');
            File[] logs = logDir == null ? null : logDir.listFiles((d, name) -> name.startsWith("diag-") && name.endsWith(".txt"));
            if (logs != null && logs.length > 0) {
                java.util.Arrays.sort(logs, (a, b) -> a.getName().compareTo(b.getName()));
                int start = Math.max(0, logs.length - 2);
                for (int i = start; i < logs.length; i++) {
                    sb.append("\n===== ").append(logs[i].getName()).append(" =====\n");
                    try {
                        byte[] b = java.nio.file.Files.readAllBytes(logs[i].toPath());
                        if (b.length > 2 * 1024 * 1024) {
                            sb.append(new String(b, b.length - 2 * 1024 * 1024, 2 * 1024 * 1024, StandardCharsets.UTF_8));
                        } else {
                            sb.append(new String(b, StandardCharsets.UTF_8));
                        }
                    } catch (Exception ignored) {}
                }
            } else {
                List<String> copy;
                synchronized (LOCK) { copy = new ArrayList<>(lines); }
                for (String l : copy) sb.append(l).append('\n');
            }
            try (OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(out), StandardCharsets.UTF_8)) {
                w.write(sb.toString());
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Records a nearby advertiser only when its identifying signature changed since last time.
     * Identical repeated adverts never flood the buffer; moving the camera into pairing mode changes md and IS logged.
     */
    public static void rawDevice(String address, String name, int rssi, byte[] md, List<String> uuids, String verdict) {
        String sig = mdSummary(md) + "|" + uuids + "|" + name;
        synchronized (LOCK) {
            String prev = rawLastSig.get(address);
            if (sig.equals(prev)) return;
            rawLastSig.put(address, sig);
            if (rawLastSig.size() > 300) rawLastSig.clear();
        }
        add("RAW", address + " rssi=" + rssi + " name=[" + name + "] md=" + mdSummary(md)
                + " uuids=" + uuids + " -> " + verdict);
    }

    public static String mdSummary(byte[] md) {
        if (md == null) return "null";
        if (md.length == 0) return "empty";
        int type = md[0] & 0xFF;
        // Type 2 carries the 4-byte pairing key: show type and length, mask key bytes.
        if (type == 2 && md.length >= 5) {
            return "type2/len" + md.length + "(key masked)";
        }
        StringBuilder sb = new StringBuilder("type").append(type).append("/len").append(md.length).append("/hex:");
        for (byte b : md) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        return sb.toString();
    }

    public static String tail(int maxLines) {
        List<String> copy;
        synchronized (LOCK) {
            copy = new ArrayList<>(lines);
        }
        int from = Math.max(0, copy.size() - maxLines);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < copy.size(); i++) sb.append(copy.get(i)).append('\n');
        return sb.length() == 0 ? "（还没有记录到日志。请先点「配对并连接相机」运行一次再回来看。）" : sb.toString();
    }

    public static String exportReport(Context ctx) {
        return exportReportHeader(ctx) + linesText();
    }

    private static String linesText() {
        StringBuilder sb = new StringBuilder();
        List<String> copy;
        synchronized (LOCK) { copy = new ArrayList<>(lines); }
        for (String l : copy) sb.append(l).append('\n');
        return sb.toString();
    }

    private static String exportReportHeader(Context ctx) {
        Context app = ctx.getApplicationContext();
        StringBuilder sb = new StringBuilder();
        sb.append("=== 富士互联 诊断日志 ===\n");
        String ver = "";
        try {
            ver = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        sb.append("App版本: ").append(ver).append('\n');
        sb.append("手机: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("  Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");

        boolean scanOk = true, connOk = true, locOk = true, wifiDevOk = true, fineOk = false;
        if (Build.VERSION.SDK_INT >= 31) {
            scanOk = app.checkSelfPermission("android.permission.BLUETOOTH_SCAN") == PackageManager.PERMISSION_GRANTED;
            connOk = app.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == PackageManager.PERMISSION_GRANTED;
        }
        if (Build.VERSION.SDK_INT >= 33) {
            wifiDevOk = app.checkSelfPermission("android.permission.NEARBY_WIFI_DEVICES") == PackageManager.PERMISSION_GRANTED;
        }
        fineOk = app.checkSelfPermission("android.permission.ACCESS_FINE_LOCATION") == PackageManager.PERMISSION_GRANTED;
        boolean btOn = false;
        try {
            BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
            btOn = ad != null && ad.isEnabled();
        } catch (Exception ignored) {}
        boolean gpsOn = false;
        try {
            LocationManager lm = (LocationManager) app.getSystemService(Context.LOCATION_SERVICE);
            gpsOn = lm != null && lm.isLocationEnabled();
        } catch (Exception ignored) {}

        sb.append("蓝牙开关: ").append(btOn)
                .append(" | 系统定位开关(GPS): ").append(gpsOn)
                .append(" (SCAN带neverForLocation，蓝牙扫描不依赖GPS开关)\n");
        sb.append("权限 SCAN=").append(scanOk).append(" CONNECT=").append(connOk)
                .append(" 精细定位=").append(fineOk).append(" 附近WiFi=").append(wifiDevOk).append('\n');

        try {
            SharedPreferences p = app.getSharedPreferences("app", Context.MODE_PRIVATE);
            String ser = p.getString("ble_pairing", null);
            FujiBleProtocol.Pairing pp = FujiBleProtocol.Pairing.parse(ser);
            if (pp == null) {
                sb.append("本App保存的配对: 无\n");
            } else {
                sb.append("本App保存的配对: red=").append(pp.red).append(" addr=").append(pp.address)
                        .append(" 有4字节key=").append(pp.pairingKey != null).append(" name=").append(pp.name).append('\n');
            }
            sb.append("最近相机SSID: ").append(p.getString("camera_ssid", "")).append('\n');
            sb.append("MTU策略: ").append(Build.VERSION.SDK_INT < 34 ? "requestMtu(185)，5s非致命" : "系统自协商(SDK>=34跳过)")
                    .append(" | 特征定位: 按服务映射优先+全局回退\n");
        } catch (Exception e) {
            sb.append("读取prefs异常: ").append(e).append('\n');
        }
        sb.append("提示: 相机「选择配对目的地=无连接」不会触发配对；首次配对必须停在「配对注册」页面。\n");
        sb.append("----------------------------\n");
        return sb.toString();
    }
}
