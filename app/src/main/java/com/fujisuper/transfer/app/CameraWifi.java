package com.fujisuper.transfer.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.PatternMatcher;
import android.util.Log;

import com.fujisuper.transfer.core.SocketOpener;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Joins the camera's Wi-Fi access point or reuses the Wi-Fi the phone is already on.
 *
 * Verified on HarmonyOS with X-H2: camera APs are hidden SSIDs (setIsHiddenSsid(true) is required), open when
 * the camera reports an empty passphrase, and do not take a BSSID in WifiNetworkSpecifier. Sockets are created
 * from network.getSocketFactory() (never manual bindSocket).
 */
public final class CameraWifi {
    private static final String TAG = "FujiWifi";

    private static void logD(String msg) { android.util.Log.d(TAG, msg); DiagLog.add("WIFI", msg); }
    private static void logI(String msg) { android.util.Log.i(TAG, msg); DiagLog.add("WIFI", msg); }
    private static void logW(String msg) { android.util.Log.w(TAG, msg); DiagLog.add("WIFI", msg); }

    public interface Callback {
        void onNetwork(Network network, String ssid);

        void onError(String message);
    }

    private final Context ctx;
    private final ConnectivityManager cm;
    private volatile ConnectivityManager.NetworkCallback requestedCallback;
    private Network requestedNetwork;
    private Network processBoundNetwork;
    private String activeRequestSsid;
    private final List<Callback> sharedCallbacks = new ArrayList<>();
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable pendingTimeoutRunnable;

    public CameraWifi(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        this.cm = (ConnectivityManager) this.ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
    }

    private void cancelConnectTimeout() {
        clearWatchdogs();
        if (pendingTimeoutRunnable != null) {
            handler.removeCallbacks(pendingTimeoutRunnable);
            pendingTimeoutRunnable = null;
        }
    }

    /**
     * Called when an already-connected Wi-Fi network (found by polling) is chosen instead of onAvailable.
     * Cancels our timeout timer and keeps the NetworkCallback registered (never unregisters a live request,
     * because Android drops the Wi-Fi connection on timeout or unregister).
     */
    public void keepCurrentNetworkRequestAlive() {
        cancelConnectTimeout();
        final ConnectivityManager.NetworkCallback cb = requestedCallback;
        if (cb != null) {
            // Mark its internal 'done' flag via a harmless onAvailable? No: just keep timeout cancelled.
            // Any late onUnavailable is guarded in MainActivity's handled flag, and own timeout is cancelled so it won't fire.
        }
    }

    public void release() {
        cancelConnectTimeout();
        sharedCallbacks.clear();
        activeRequestSsid = null;
        processBoundNetwork = null;
        try {
            cm.bindProcessToNetwork(null);
        } catch (RuntimeException ignored) {
        }
        ConnectivityManager.NetworkCallback cb = requestedCallback;
        requestedCallback = null;
        requestedNetwork = null;
        if (cb != null) {
            try {
                cm.unregisterNetworkCallback(cb);
            } catch (RuntimeException ignored) {
            }
        }
    }

    public String currentSsid() {
        try {
            WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return null;
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return null;
            String s = strip(info.getSSID());
            if (s.isEmpty() || "<unknown ssid>".equalsIgnoreCase(s)) return null;
            return s;
        } catch (RuntimeException e) {
            return null;
        }
    }

    public void connect(String ssid, String password, Callback cb) {
        connect(ssid, password, "", cb);
    }

    private static String normalizeBssid(String s) {
        if (s == null) return "";
        String t = s.replace('-', ':').trim().toUpperCase(Locale.ROOT);
        return t.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}") ? t : "";
    }

    /** Persists SSID->BSSID of the camera AP so WifiNetworkSpecifier can carry BSSID on future runs. */
    public void cacheCameraBssid(String ssid, String bssid) {
        String valid = normalizeBssid(bssid);
        if (ssid == null || ssid.isEmpty() || valid.isEmpty()) return;
        ctx.getSharedPreferences("wifi_bssid_cache", Context.MODE_PRIVATE).edit()
                .putString("ssid", ssid).putString("bssid", valid).apply();
        logD("cached camera bssid " + valid + " for ssid=" + ssid);
    }

    private String cachedBssidFor(String ssid) {
        if (ssid == null || ssid.isEmpty()) return "";
        android.content.SharedPreferences sp = ctx.getSharedPreferences("wifi_bssid_cache", Context.MODE_PRIVATE);
        String savedSsid = sp.getString("ssid", "");
        String savedBssid = sp.getString("bssid", "");
        if (ssid.equals(savedSsid)) return normalizeBssid(savedBssid);
        return "";
    }

    /** Saves BSSID of the currently connected Wi-Fi if its SSID matches ssid (e.g. learned after auto-join). */
    public void cacheCurrentWifiBssidIfMatch(String ssid) {
        try {
            WifiManager wm = (WifiManager) ctx.getSystemService(Context.WIFI_SERVICE);
            WifiInfo info = wm == null ? null : wm.getConnectionInfo();
            if (info == null) return;
            String cur = strip(info.getSSID());
            if (ssid != null && (ssid.equals(cur) || (ssid.isEmpty() && cur.startsWith("FUJIFILM")))) {
                cacheCameraBssid(cur.isEmpty() ? ssid : cur, info.getBSSID());
            }
        } catch (RuntimeException ignored) {
        }
    }

    public void unbindProcessOnly() {
        processBoundNetwork = null;
        try {
            cm.bindProcessToNetwork(null);
        } catch (RuntimeException ignored) {
        }
    }

    public void connect(String ssid, String password, String bssid, Callback cb) {
        connectInternal(ssid, password, bssid, false, cb);
    }

    private void connectInternal(String ssid, String password, String bssidArg, boolean patternMode, Callback cb) {
        // Clean up a PREVIOUS finished request only when starting a fresh connect() call from outside;
        // never release/unregister mid-flight from onUnavailable or timeouts (that kills in-progress Wi-Fi joins!).
        final String wanted = ssid == null ? "" : ssid.trim();
        // Coalesce: if we already have a live requestNetwork going for this exact SSID, just add a listener.
        if (!wanted.isEmpty() && requestedCallback != null && wanted.equals(activeRequestSsid)) {
            sharedCallbacks.add(cb);
            logD("coalescing extra connect() listener onto in-flight request ssid=" + wanted + " count=" + sharedCallbacks.size());
            return;
        }
        release();
        activeRequestSsid = wanted;
        sharedCallbacks.add(cb);
        final String pass = password == null ? "" : password.trim();
        List<Network> wifi = wifiNetworks();
        if (!patternMode && wanted.isEmpty()) {
            Network cam = findCameraNetwork(null);
            Network pick = cam != null ? cam : (!wifi.isEmpty() ? wifi.get(0) : null);
            if (pick == null) {
                cb.onError("手机当前没有连接 Wi-Fi。请在系统 Wi-Fi 设置里连接相机热点，或填写相机 Wi-Fi 名称和密码。");
                return;
            }
            requestedNetwork = pick;
            String s = ssidOf(pick);
            cb.onNetwork(pick, s != null ? s : (currentSsid() != null ? currentSsid() : ""));
            return;
        }
        // Already on the requested network (by SSID or camera IP)?
        Network existing = findNetwork(wanted);
        if (existing != null) {
            requestedNetwork = existing;
            cb.onNetwork(existing, wanted);
            return;
        }
        String cur = currentSsid();
        if (cur != null && cur.equals(wanted) && !wifi.isEmpty()) {
            requestedNetwork = wifi.get(0);
            cb.onNetwork(wifi.get(0), wanted);
            return;
        }
        if (!pass.isEmpty() && (pass.length() < 8 || pass.length() > 63)) {
            cb.onError("相机 Wi-Fi 密码格式不正确（WPA2 通常为 8–63 位）。相机热点若是开放网络请留空密码。");
            return;
        }

        final boolean usePattern = patternMode;
        String rb = normalizeBssid(bssidArg);
        if (rb.isEmpty()) rb = cachedBssidFor(wanted);
        final String resolvedBssid = rb;

        WifiNetworkSpecifier.Builder sb = new WifiNetworkSpecifier.Builder();
        if (usePattern) {
            sb.setSsidPattern(new PatternMatcher("FUJIFILM", PatternMatcher.PATTERN_PREFIX));
        } else {
            sb.setSsid(wanted).setIsHiddenSsid(true);
            // Include BSSID when known: Android's mUserApprovedAccessPointMap entries are keyed by SSID+BSSID,
            // and hidden SSIDs have empty SSIDs in scan results so BSSID is what lets the system auto-match the whitelist.
            if (!resolvedBssid.isEmpty()) {
                try {
                    sb.setBssid(android.net.MacAddress.fromString(resolvedBssid));
                } catch (RuntimeException e) {
                    logW("setBssid rejected: " + e);
                }
            }
        }
        if (!usePattern && !pass.isEmpty()) sb.setWpa2Passphrase(pass);

        NetworkRequest req;
        try {
            req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .setNetworkSpecifier(sb.build())
                    .build();
        } catch (RuntimeException e) {
            cb.onError("无法请求连接相机 Wi-Fi：" + e.getMessage() + "。请到系统 Wi-Fi 设置手动连接相机热点。");
            return;
        }
        issueRequestWithWatchdog(wanted, resolvedBssid, usePattern, req, 0, cb);
    }

    /**
     * Issues one requestNetwork with the exact NetworkRequest `req`. If after 10 s it has not produced
     * onAvailable and phone has no camera IP yet, re-issues the IDENTICAL request (up to 2 nudges) to bypass
     * HarmonyOS WifiNetworkFactory's 53 s first-connect stall (which drops its first connect right after adding
     * the ephemeral config, then connects in ~1 s on retry).
     */
    private void issueRequestWithWatchdog(final String wanted, final String resolvedBssid, final boolean usePattern,
                                          final NetworkRequest req, final int attempt, final Callback cb) {
        final int timeoutSec = usePattern ? 90 : 60;
        final boolean[] doneFlag = {false};
        final ConnectivityManager.NetworkCallback ncb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                if (requestedCallback != this || doneFlag[0]) return;
                doneFlag[0] = true;
                cancelConnectTimeout();
                requestedNetwork = network;
                cacheCurrentWifiBssidIfMatch(wanted);
                logD("onAvailable ssid=" + wanted + " attempt=" + attempt + " net=" + network);
                for (Callback c : new ArrayList<>(sharedCallbacks)) {
                    try { c.onNetwork(network, wanted); } catch (RuntimeException ignored) {}
                }
            }

            @Override
            public void onUnavailable() {
                if (requestedCallback != this) return;
                if (doneFlag[0]) {
                    logD("ignoring late onUnavailable after network is in use");
                    return;
                }
                logD("system onUnavailable (keeping request alive) ssid=" + wanted + " attempt=" + attempt);
                for (Callback c : new ArrayList<>(sharedCallbacks)) {
                    try { c.onError("系统还在尝试连接相机 Wi-Fi「" + wanted + "」。App 会继续自动重试与监听，连上后相册自动打开。"); } catch (RuntimeException ignored) {}
                }
            }

            @Override
            public void onLost(Network network) {
                logI("network onLost net=" + network + " done=" + doneFlag[0]);
            }
        };
        requestedCallback = ncb;
        Runnable timeoutRunnable = new Runnable() {
            @Override
            public void run() {
                if (pendingTimeoutRunnable != this) return;
                pendingTimeoutRunnable = null;
                logD("soft timeout notice (request kept alive) pattern=" + usePattern);
                if (requestedCallback == ncb && !doneFlag[0]) {
                    for (Callback c : new ArrayList<>(sharedCallbacks)) {
                        try { c.onError("加入相机 Wi-Fi 耗时较长。若弹出系统 Wi-Fi 确认框请点「连接」；连上后相册会自动打开，无需重复操作。"); } catch (RuntimeException ignored) {}
                    }
                }
            }
        };
        pendingTimeoutRunnable = timeoutRunnable;
        handler.postDelayed(timeoutRunnable, timeoutSec * 1000L);
        logD("requestNetwork(no sys timeout) ssid=" + wanted + " bssid=" + resolvedBssid + " attempt=" + attempt
                + " softTimeout=" + timeoutSec + "s");
        try {
            cm.requestNetwork(req, ncb, handler);
        } catch (RuntimeException e) {
            cancelConnectTimeout();
            requestedCallback = null;
            cb.onError("无法请求连接 Wi-Fi：" + e.getMessage() + "。请到系统 Wi-Fi 设置手动连接相机热点。");
            return;
        }

        if (attempt < 2) {
            Runnable watchdog = new Runnable() {
                @Override
                public void run() {
                    if (doneFlag[0] || pendingTimeoutRunnable == null || requestedCallback != ncb) return;
                    // Did phone already join camera Wi-Fi via system auto-join? Complete immediately!
                    Network joined = findNetwork(wanted);
                    if (joined == null) joined = findCameraNetwork(wanted);
                    if (joined != null && hasCameraIp(joined)) {
                        logI("watchdog sees camera network already joined with IP -> completing onAvailable");
                        ncb.onAvailable(joined);
                        return;
                    }
                    // Never interrupt a join that has already started requesting an IP via LinkProperties check on SSID match:
                    Network bySsid = findNetwork(wanted);
                    if (bySsid != null) {
                        logI("watchdog sees Wi-Fi already associated to wanted SSID (obtaining IP); not interrupting");
                        handler.postDelayed(this, 5000); // re-check once more in 5 s without tearing down
                        return;
                    }
                    logW("watchdog: request #" + (attempt + 1) + " stuck >10s -> re-issuing IDENTICAL request to unstick WifiNetworkFactory");
                    try {
                        cm.unregisterNetworkCallback(ncb);
                    } catch (RuntimeException ignored) {
                    }
                    if (pendingTimeoutRunnable != null) {
                        handler.removeCallbacks(pendingTimeoutRunnable);
                        pendingTimeoutRunnable = null;
                    }
                    issueRequestWithWatchdog(wanted, resolvedBssid, usePattern, req, attempt + 1, cb);
                }
            };
            handler.postDelayed(watchdog, 10000);
            // Track in a field-independent way: remove watchdog when cancelled via keepCurrentNetworkRequestAlive/release
            watchdogs.add(watchdog);
        }
    }

    private final java.util.List<Runnable> watchdogs = new ArrayList<>();

    private void clearWatchdogs() {
        for (Runnable w : watchdogs) handler.removeCallbacks(w);
        watchdogs.clear();
    }

    public Network findNetwork(String ssid) {
        if (ssid == null || ssid.isEmpty()) return null;
        List<Network> all = wifiNetworks();
        for (Network n : all) {
            String s = ssidOf(n);
            if (ssid.equals(s)) return n;
        }
        String cur = currentSsid();
        if (ssid.equals(cur) && !all.isEmpty()) return all.get(0);
        return null;
    }

    /**
     * Finds the Wi-Fi network that holds a camera-subnet IPv4 address (192.168.0.x, exactly like reference s6.f()),
     * falling back to SSID prefix FUJIFILM* when expectedSsid is empty or SSID strings are unavailable.
     */
    public Network findCameraNetwork(String expectedSsid) {
        List<Network> all = wifiNetworks();
        if (all.isEmpty()) return null;
        if (expectedSsid != null && !expectedSsid.isEmpty()) {
            Network bySsid = findNetwork(expectedSsid);
            if (bySsid != null && hasCameraIp(bySsid)) return bySsid;
        }
        Network fallback = null;
        for (Network n : all) {
            String s = ssidOf(n);
            if (expectedSsid != null && !expectedSsid.isEmpty() && expectedSsid.equals(s) && hasCameraIp(n)) {
                return n;
            }
            if (hasCameraIp(n)) {
                if (s != null && s.toUpperCase(Locale.ROOT).startsWith("FUJIFILM")) return n;
                if (fallback == null) fallback = n;
            }
        }
        return fallback;
    }

    public boolean hasCameraIp(Network n) {
        try {
            LinkProperties lp = cm.getLinkProperties(n);
            if (lp == null) return false;
            for (LinkAddress la : lp.getLinkAddresses()) {
                InetAddress addr = la.getAddress();
                if (addr instanceof Inet4Address) {
                    String host = addr.getHostAddress();
                    if (host != null && host.startsWith("192.168.0.")) return true;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    public Network firstWifiNetwork() {
        List<Network> all = wifiNetworks();
        return all.isEmpty() ? null : all.get(0);
    }

    /**
     * Binds the app process to the camera Wi-Fi network and creates plain sockets on it. Works for networks
     * owned by requestNetwork AND networks the user joined manually in system Wi-Fi (with CHANGE_NETWORK_STATE).
     */
    public synchronized void bindProcessTo(Network network) {
        if (network == null) return;
        processBoundNetwork = network;
        try {
            boolean ok = cm.bindProcessToNetwork(network);
            logI("bindProcessToNetwork net=" + network + " ok=" + ok);
        } catch (RuntimeException e) {
            logW("bindProcessToNetwork failed: " + e);
        }
    }

    public SocketOpener opener(final Network network) {
        bindProcessTo(network);
        return new SocketOpener() {
            @Override
            public Socket open() throws IOException {
                if (network != null) {
                    // Primary: exactly what the verified reference client uses (network.getSocketFactory().createSocket()).
                    try {
                        Socket s = network.getSocketFactory().createSocket();
                        logI("socket via network.getSocketFactory() ok for net=" + network);
                        return s;
                    } catch (Exception e) {
                        logW("network.getSocketFactory() failed for net=" + network + ": " + e + ", fallback bindSocket");
                    }
                    Socket s = new Socket();
                    try {
                        network.bindSocket(s);
                    } catch (Exception e) {
                        logW("fallback network.bindSocket also failed: " + e);
                    }
                    return s;
                }
                return new Socket();
            }
        };
    }

    private List<Network> wifiNetworks() {
        List<Network> out = new ArrayList<>();
        try {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities nc = cm.getNetworkCapabilities(n);
                if (nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) out.add(n);
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    private String ssidOf(Network n) {
        try {
            NetworkCapabilities nc = cm.getNetworkCapabilities(n);
            if (nc == null) return null;
            String s = null;
            Object info = nc.getTransportInfo();
            if (info instanceof WifiInfo) s = ((WifiInfo) info).getSSID();
            if (s == null) {
                Network active = cm.getActiveNetwork();
                if (active != null && active.equals(n)) s = currentSsid();
            }
            if (s == null) return null;
            s = strip(s);
            return s.isEmpty() || "<unknown ssid>".equalsIgnoreCase(s) ? null : s;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String strip(String s) {
        if (s == null) return "";
        s = s.trim();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) s = s.substring(1, s.length() - 1);
        return s;
    }
}
