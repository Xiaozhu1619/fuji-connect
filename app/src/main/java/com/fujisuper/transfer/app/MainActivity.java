package com.fujisuper.transfer.app;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.ColorDrawable;
import android.net.Network;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.fujisuper.transfer.R;
import com.fujisuper.transfer.core.FujiBleProtocol;
import com.fujisuper.transfer.core.FujiClient;
import com.fujisuper.transfer.core.FujiTcpLink;
import com.fujisuper.transfer.core.ObjectInfo;
import com.fujisuper.transfer.core.SocketOpener;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Single screen activity: connection sheet, photo library with selection and download progress, and the entry
 * to live view. Built programmatically on framework views only.
 */
public final class MainActivity extends Activity implements GalleryRepo.Listener, DownloadManager.Listener {
    private static final int REQ_PERM = 501;

    private FrameLayout root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private SharedPreferences prefs;
    private boolean connecting;
    private boolean showingGallery;
    private View homeView;
    private View galleryView;

    // home
    private EditText ssidInput;
    private EditText pwdInput;
    private TextView connectBtn;
    private TextView currentBtn;
    private TextView statusText;
    private String homeError = "";
    private LinearLayout homeMainBox;
    private LinearLayout connBox;
    private FrameLayout connectPage;
    private LinearLayout homeLinksRow;
    private TextView homeRePairBtn;
    private TextView homeDisconnectLink;
    private View conflictBox;
    private LinearLayout errorBox;
    private ImageView heroCamImage;
    private TextView homeModelAboveLabel;
    private TextView homePillLabel;
    private View homePillDot;
    private TextView homeTitleLabel;
    private TextView homeSubLabel;
    private LinearLayout firstStepsRow;
    private LinkIconMorphView linkIconView;
    private TextView connStageTitle;
    private TextView connStageDetail;
    private final View[] segBars = new View[4];
    private final TextView[] segLabels = new TextView[4];
    private int lastStage = -1;
    private int firstStage;
    private String lastConnectionMessage = "";
    private static final String[] STAGE_TITLES = {"正在连接蓝牙", "正在唤醒热点", "正在加入相机网络", "正在读取相册"};
    private static final String[] STAGE_LABELS = {"蓝牙", "热点", "Wi-Fi", "相册"};
    private Runnable pendingPermissionAction;

    // Bluetooth pairing / one-tap connect
    private BleConnectController bleCtl;
    private FujiBleProtocol.Pairing paired;
    private boolean bleBusy;
    private boolean homeManual;
    private String lastCameraSsid = "";
    private String autoWifiAttempted;
    private Runnable activeWifiWatcher;
    private volatile FujiClient pendingClient;
    private final Object flowLock = new Object();
    private int flowSeq;
    private boolean flowActive;
    private int activeBleFlow = -1;
    private int ptpClaimedFlow = -1;

    private boolean claimPtp(int gen) {
        synchronized (flowLock) {
            if (!flowActive || flowSeq != gen || ptpClaimedFlow == gen) return false;
            ptpClaimedFlow = gen;
            return true;
        }
    }

    private void releasePtpClaim(int gen) {
        synchronized (flowLock) {
            if (ptpClaimedFlow == gen) ptpClaimedFlow = -1;
        }
    }
    private final List<TextView> linkButtons = new ArrayList<>();

    private int beginFlow() {
        synchronized (flowLock) {
            if (flowActive) return -1;
            flowActive = true;
            flowSeq++;
            bleBusy = true;
            connecting = true;
            return flowSeq;
        }
    }

    private boolean isFlowActive(int gen) {
        synchronized (flowLock) {
            return flowActive && flowSeq == gen;
        }
    }

    private void endFlow(int gen) {
        synchronized (flowLock) {
            if (flowSeq == gen) {
                flowActive = false;
                bleBusy = false;
                connecting = false;
            }
        }
    }

    private void invalidateFlow() {
        synchronized (flowLock) {
            flowSeq++;
            flowActive = false;
            bleBusy = false;
            connecting = false;
            activeBleFlow = -1;
        }
        if (activeWifiWatcher != null) {
            main.removeCallbacks(activeWifiWatcher);
            activeWifiWatcher = null;
        }
        final FujiClient pc = pendingClient;
        pendingClient = null;
        if (pc != null) {
            new Thread(pc::abortAndClose, "cancel-pending-ptp").start();
        }
    }
    private final BleConnectController.Listener bleListener = new BleConnectController.Listener() {
        @Override
        public void onBleStatus(String message) {
            if (!busy() || showingGallery || homeView == null || isFinishing()) return;
            setStatus(message, false);
        }

        @Override
        public void onBlePaired(FujiBleProtocol.Pairing pairing) {
            paired = pairing;
            prefs.edit().putString("ble_pairing", pairing.serialize()).apply();
        }

        @Override
        public void onBleChoose(String title, final List<BleCentral.Found> options, final BleConnectController.ChoiceCallback callback) {
            if (isFinishing() || showingGallery || bleCtl == null || !busy()) {
                if (bleCtl != null) bleCtl.cancel();
                return;
            }
            CharSequence[] labels = new CharSequence[options.size()];
            for (int i = 0; i < options.size(); i++) labels[i] = options.get(i).label();
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle(title)
                    .setItems(labels, (d, which) -> callback.onChoice(options.get(which)))
                    .setNegativeButton("取消", (d, w) -> bleCtl.cancel())
                    .setOnCancelListener(d -> bleCtl.cancel())
                    .show();
        }

        @Override
        public void onBleWifiReady(final FujiBleProtocol.WifiCredentials cred) {
            final int gen = activeBleFlow;
            if (!isFlowActive(gen) || isFinishing() || showingGallery) return;
            saveCameraSsid(cred.ssid);
            autoWifiAttempted = cred.ssid; // don't let wifiWatch auto-restart PTP if this attempt fails
            setStatus("正在加入相机 Wi-Fi（" + cred.ssid + "）…\n若弹出系统连接确认框，请点击「连接」。", false);
            final AtomicBoolean handled = new AtomicBoolean(false);

            final Runnable watcher = new Runnable() {
                int tries = 0;

                @Override
                public void run() {
                    if (handled.get() || !isFlowActive(gen)) return;
                    Network n = findJoinedCameraNetwork(cred.ssid);
                    if (n != null) {
                        if (handled.compareAndSet(false, true)) {
                            activeWifiWatcher = null;
                            SessionHolder.wifi.keepCurrentNetworkRequestAlive();
                            setStatus("正在打开相册…", false);
                            io.execute(() -> connectClient(n, cred.ssid, gen));
                        }
                        return;
                    }
                    if (++tries > 250) { // ~150 s: never cancel while the system Wi-Fi picker dialog is still open
                        if (handled.compareAndSet(false, true)) {
                            failFlow(gen, "没有连上相机 Wi-Fi「" + cred.ssid + "」。可到系统 Wi-Fi 设置手动连上该热点，连上后 App 会自动打开相册。");
                        }
                        return;
                    }
                    main.postDelayed(this, 600);
                }
            };
            activeWifiWatcher = watcher;
            main.postDelayed(watcher, 800);

            SessionHolder.wifi.connect(cred.ssid, cred.passphrase, cred.bssid, new CameraWifi.Callback() {
                @Override
                public void onNetwork(Network network, String usedSsid) {
                    main.post(() -> {
                        if (!isFlowActive(gen)) return;
                        if (handled.compareAndSet(false, true)) {
                            if (activeWifiWatcher == watcher) activeWifiWatcher = null;
                            main.removeCallbacks(watcher);
                            setStatus("正在打开相册…", false);
                            io.execute(() -> connectClient(network, usedSsid, gen));
                        }
                    });
                }

                @Override
                public void onError(String message) {
                    // Non-fatal: keep the requestNetwork callback and the watcher alive so auto-join or late approval
                    // can still finish without tearing anything down.
                    main.post(() -> {
                        if (!isFlowActive(gen) || handled.get()) return;
                        setStatus(message, false);
                    });
                }
            });
        }

        @Override
        public void onBleFailed(String message) {
            if (!busy()) return;
            DiagLog.add("UI", "onBleFailed: " + message);
            // If camera Wi-Fi is already available (e.g. Wi-Fi Direct path or manual join), keep connecting over Wi-Fi.
            if (findJoinedCameraNetwork(lastCameraSsid) != null) {
                setStatus("蓝牙暂未响应，正在通过相机 Wi-Fi 继续连接…", false);
                return;
            }
            String m = message;
            if (m != null && !m.contains("诊断日志")) {
                m = m + "\n\n轻点右上角的「诊断日志」可查看详细记录。";
            }
            failFlow(activeBleFlow, m);
        }
    };

    /** Finds the already-joined camera hotspot by SSID + 192.168.0.x address (works even when SSID string is hidden). */
    private Network findJoinedCameraNetwork(String expectedSsid) {
        CameraWifi w = SessionHolder.wifi;
        if (w == null) return null;
        String cur = w.currentSsid();
        boolean ssidMatches = cur != null && (cur.equals(expectedSsid)
                || cur.toUpperCase(Locale.ROOT).startsWith("FUJIFILM")
                || (!lastCameraSsid.isEmpty() && cur.equals(lastCameraSsid)));
        Network bySsid = w.findNetwork(expectedSsid);
        if (bySsid != null && w.hasCameraIp(bySsid)) return bySsid;
        if (ssidMatches) {
            Network first = w.firstWifiNetwork();
            // SSID matches camera hotspot: only return it once DHCP gave 192.168.0.x (avoid EPERM/not-ready)
            for (Network cand : new Network[]{first}) {
                if (cand != null && w.hasCameraIp(cand)) return cand;
            }
        }
        if (cur == null && !lastCameraSsid.isEmpty()) {
            Network cam = w.findCameraNetwork(lastCameraSsid);
            if (cam != null && w.hasCameraIp(cam)) return cam;
        }
        return null;
    }

    // gallery
    private final LinkedHashSet<Long> selected = new LinkedHashSet<>();
    private boolean selecting;
    private TextView selectModeBtn;
    private int lastSavedCount;
    private final List<Long> displayHandles = new ArrayList<>();
    private TextView headerConnected;
    private TextView headerCount;
    private TextView emptyText;
    private View cardFilterBar;
    private TextView[] cardFilterTabs;
    private volatile int cardFilterReloadSeq;
    private GridView grid;
    private GalleryAdapter adapter;
    private LinearLayout selectionBar;
    private TextView selectionText;
    private TextView selectAllBtn;
    private TextView downloadBtn;
    private LinearLayout progressBox;
    private TextView progressTitle;
    private TextView progressPct;
    private TextView progressSub;
    private TextView progressCancel;
    private ProgressLineView progressLine;
    private boolean wasDownloading;

    // ------------------------------------------------------------------ activity lifecycle

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SessionHolder.init(this);
        DownloadManager.get().init(this);
        DiagLog.init(this);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        paired = FujiBleProtocol.Pairing.parse(prefs.getString("ble_pairing", null));
        lastCameraSsid = prefs.getString("camera_ssid", "");
        FujiTcpLink.trace = msg -> {
            Log.d("FujiPtp", msg);
            DiagLog.add("PTP", msg);
        };
        bleCtl = new BleConnectController(this, bleListener);
        root = new FrameLayout(this);
        Ui.syncPalette(this);
        root.setBackgroundColor(Ui.PAPER);
        if (Build.VERSION.SDK_INT >= 30) {
            // Must be set BEFORE setContentView so the content frame gets full height (otherwise the bottom
            // tab bar is pushed below the visible content area and clipped).
            getWindow().setDecorFitsSystemWindows(false);
        }
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                // Never OR ime() into bottom padding: some HarmonyOS builds report non-zero ime bottom when hidden,
                // which pushes the bottom tab bar off screen. Bottom tracks only the navigation bar.
                top = insets.getInsets(WindowInsets.Type.statusBars()).top;
                bottom = insets.getInsets(WindowInsets.Type.navigationBars()).bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(0, top, 0, bottom);
            return insets;
        });
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::handleAppBack);
        }
        setupWindow();
        root.requestApplyInsets();
        if (!DownloadManager.get().isActive()) DownloadManager.get().reset();
        if (SessionHolder.client != null && SessionHolder.client.state() == FujiClient.State.GALLERY
                && SessionHolder.repo != null) {
            wasDownloading = DownloadManager.get().isActive();
            showGallery(SessionHolder.client);
            return;
        }
        FujiClient stale = SessionHolder.client;
        SessionHolder.client = null;
        if (stale != null) io.execute(stale::abortAndClose);
        buildHome(null);
    }

    private void setupWindow() {
        Ui.syncPalette(this);
        final boolean night = Ui.isNight(this);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController insetsController = getWindow().getInsetsController();
            if (insetsController != null) {
                insetsController.setSystemBarsAppearance(night ? 0 : 24, 24);
            }
        } else {
            int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE;
            if (!night) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(flags);
        }
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Ui.PAPER);
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        Ui.syncPalette(this);
        root.setBackgroundColor(Ui.PAPER);
        setupWindow();
        connectPage = null;
        if (showingGallery && SessionHolder.client != null) {
            showGallery(SessionHolder.client);
        } else if (busy()) {
            int stage = lastStage;
            int start = firstStage;
            showConnectPage();
            firstStage = start;
            if (stage >= 0) displayStage(stage, lastConnectionMessage);
        } else {
            String err = busy() ? null : (homeError == null || homeError.isEmpty() ? null : homeError);
            buildHome(err);
        }
    }

    private int dp(float value) {
        return Ui.dp(this, value);
    }

    private boolean busy() {
        synchronized (flowLock) {
            return flowActive || bleBusy || connecting;
        }
    }

    private void buildHome(String error) {
        showingGallery = false;
        selecting = false;
        selected.clear();
        adapter = null;
        cardFilterBar = null;
        cardFilterTabs = null;
        homeError = error == null ? "" : error;
        Ui.syncPalette(this);
        root.setBackgroundColor(Ui.PAPER);
        connectPage = null;
        homeView = createHomeView();
        galleryView = null;
        nativeSwitchRoot(homeView);
        if (error != null && !error.isEmpty()) {
            setStatus(error, true);
        } else {
            setStatus("", false);
        }
    }

    /** Framework-native page transition (android.transition.TransitionManager + Fade), respects system animation scale. */
    private void nativeSwitchRoot(View content) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (root.getChildCount() == 0 || (Build.VERSION.SDK_INT >= 26 && !android.animation.ValueAnimator.areAnimatorsEnabled())) {
            root.removeAllViews();
            root.addView(content, lp);
            return;
        }
        android.transition.TransitionSet set = new android.transition.TransitionSet();
        set.addTransition(new android.transition.Fade(android.transition.Fade.OUT));
        set.addTransition(new android.transition.Fade(android.transition.Fade.IN));
        android.transition.TransitionManager.beginDelayedTransition(root, set);
        root.removeAllViews();
        root.addView(content, lp);
    }

    private View createHomeView() {
        return homeManual ? createManualHomeView() : createBleHomeView();
    }

    /** Top bar with generous 富士互联 wordmark and quiet guide / diagnostic icon buttons. */
    private View homeTopBar(final boolean manualMode) {
        LinearLayout bar = Ui.row(this);
        bar.setPadding(dp(20), dp(8), dp(14), dp(4));
        if (manualMode) {
            ImageView back = Ui.iconButton(this, R.drawable.ui_ic_back, Ui.INK, false);
            back.setContentDescription("返回蓝牙连接");
            back.setOnClickListener(v -> {
                if (busy()) return;
                homeManual = false;
                buildHome(null);
            });
            bar.addView(back, Ui.lpMargins(dp(42), dp(42), -6, 0, 4, 0));
        }
        TextView brand = Ui.text(this, "富士互联", manualMode ? 17 : 20, Ui.INK, Ui.BOLD);
        brand.setLetterSpacing(0.04f);
        bar.addView(brand, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, manualMode ? 0 : 0, 0, 0, 0));
        View spring = new View(this);
        bar.addView(spring, new LinearLayout.LayoutParams(0, 1, 1f));

        ImageView guide = Ui.iconButton(this, R.drawable.ui_ic_help, Ui.MUTED, false);
        guide.setContentDescription(manualMode ? "手动连接步骤" : "配对步骤与常见问题");
        guide.setOnClickListener(v -> { if (manualMode) showManualGuide(); else showBleGuide(); });
        bar.addView(guide, new LinearLayout.LayoutParams(dp(42), dp(42)));

        // Diagnostic button intentionally NOT in linkButtons: stays clickable WHILE connecting.
        ImageView diag = Ui.iconButton(this, R.drawable.ui_ic_log, Ui.INK, false);
        diag.setContentDescription("诊断日志");
        diag.setOnClickListener(v -> showDiagDialog());
        bar.addView(diag, Ui.lpMargins(dp(42), dp(42), dp(2), 0, 0, 0));
        return bar;
    }

    private View chipStep(String num, String label) {
        LinearLayout box = Ui.row(this);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(10), dp(7), dp(12), dp(7));
        box.setBackground(Ui.bg(Ui.PAPER_DIM, 10, this));
        TextView n = Ui.text(this, num, 11, Ui.INK, Ui.BOLD);
        box.addView(n);
        TextView l = Ui.text(this, label, 11.5f, Ui.MUTED, Ui.MEDIUM);
        box.addView(l, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(5), 0, 0, 0));
        return box;
    }

    private LinearLayout buildConnBox() {
        LinearLayout box = Ui.column(this);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        int heightDp = getResources().getConfiguration().screenHeightDp;
        boolean compact = heightDp < 690;
        linkIconView = new LinkIconMorphView(this);
        // Give the waves room to dissipate without enlarging the symbol or narrowing the text.
        int fieldHeight = dp(Math.min(336f, heightDp * .41f));
        box.addView(linkIconView, new LinearLayout.LayoutParams(-1, fieldHeight));

        connStageTitle = Ui.text(this, STAGE_TITLES[0], 24, Ui.INK, Ui.BOLD);
        connStageTitle.setGravity(Gravity.CENTER);
        connStageTitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(connStageTitle, Ui.lpMargins(-1, -2, dp(16), dp(compact ? 4 : 8), dp(16), 0));
        connStageDetail = Ui.text(this, "", 14, Ui.MUTED, Ui.REGULAR);
        connStageDetail.setGravity(Gravity.CENTER_HORIZONTAL);
        connStageDetail.setLineSpacing(dp(4), 1f);
        connStageDetail.setMinLines(2);
        connStageDetail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        box.addView(connStageDetail, Ui.lpMargins(-1, -2, dp(20), dp(10), dp(20), 0));

        LinearLayout steps = Ui.row(this);
        for (int i = 0; i < STAGE_LABELS.length; i++) {
            LinearLayout step = Ui.column(this);
            step.setGravity(Gravity.CENTER_HORIZONTAL);
            step.setPadding(dp(4), 0, dp(4), 0);
            segBars[i] = new View(this);
            step.addView(segBars[i], new LinearLayout.LayoutParams(-1, dp(4)));
            segLabels[i] = Ui.text(this, STAGE_LABELS[i], 12, Ui.MUTED, Ui.MEDIUM);
            segLabels[i].setGravity(Gravity.CENTER);
            step.addView(segLabels[i], Ui.lpMargins(-1, -2, 0, dp(9), 0, 0));
            steps.addView(step, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        box.addView(steps, Ui.lpMargins(-1, -2, dp(16), dp(compact ? 16 : 30), dp(16), 0));
        paintSteps(0);
        return box;
    }

    private void paintSteps(int stage) {
        int accent = LinkIconMorphView.tint(stage, Ui.isNight(this));
        for (int i = 0; i < segBars.length; i++) {
            View bar = segBars[i];
            ((View) bar.getParent()).setVisibility(i < firstStage ? View.GONE : View.VISIBLE);
            bar.animate().cancel();
            bar.setBackground(Ui.bg(i < stage ? Ui.ACCENT : i == stage ? accent : Ui.RING_TRACK, 4, this));
            bar.setScaleX(1f);
            if (i == stage && bar.isLaidOut() && ValueAnimator.areAnimatorsEnabled()) {
                bar.setPivotX(0);
                bar.setScaleX(.12f);
                bar.animate().scaleX(1f).setDuration(380).start();
            }
            segLabels[i].setTextColor(i == stage ? accent : Ui.MUTED);
            segLabels[i].setTypeface(i == stage ? Ui.BOLD : Ui.REGULAR);
            segLabels[i].setContentDescription(STAGE_LABELS[i]
                    + (i < stage ? "，已完成" : i == stage ? "，进行中" : "，等待中"));
        }
    }

    /** Keep prompts that require action, shorten the routine protocol messages. */
    private String connectionHint(int stage, String raw) {
        if (raw.contains("请在相机上按")) return "请在相机上按 MENU/OK，允许手机连接";
        if (raw.contains("MENU/OK")) return "请查看相机屏幕，如有确认提示，请按 MENU/OK";
        if (raw.contains("耗时较长") || raw.contains("系统还在尝试")) {
            return "仍在等待手机加入网络。看到 Wi-Fi 提示时，请轻点「连接」";
        }
        if (raw.contains("重试") || raw.contains("没有连上") || raw.contains("无法")
                || raw.contains("失败") || raw.contains("暂未") || raw.contains("未回应")
                || raw.contains("忙") || raw.contains("整理照片") || raw.contains("配对码")) return raw;
        if (raw.contains("不在配对") || raw.contains("首次配对")) {
            return "请在相机上打开「配对注册」并停留在该页面";
        }
        if (stage == 0) {
            if (raw.contains("确认身份")) return "如出现配对码，请核对两端的数字并确认";
            if (raw.contains("找到相机")) return "已找到相机，正在建立蓝牙连接";
            return paired == null ? "请在相机上打开「配对注册」" : "请开启相机蓝牙，停留在拍摄界面";
        }
        if (stage == 1) return "相机正在开启 Wi-Fi，请保持开机";
        if (stage == 2) return "如果系统询问是否加入网络，请轻点「连接」";
        if (raw.contains("握手") || raw.contains("传图端口") || raw.contains("确认连接")) {
            return "如相机提示允许连接，请按 MENU/OK";
        }
        return "正在整理存储卡中的照片和视频";
    }

    private void stylePrimaryButton(TextView btn, boolean enabled) {
        if (btn == null) return;
        btn.setEnabled(enabled);
        if (enabled) {
            btn.setAlpha(1f);
            btn.setTextColor(Ui.BTN_FG);
            btn.setBackground(Ui.ripple(Ui.bg(Ui.BTN_BG, 28, this), Ui.isNight(this) ? 0x33000000 : 0x44FFFFFF));
        } else {
            btn.setAlpha(1f);
            btn.setTextColor(Ui.MUTED);
            btn.setBackground(Ui.ripple(Ui.bg(Ui.PAPER_DIM, 28, this), 0x22888888));
        }
    }

    private TextView makePrimaryButton(String label, View.OnClickListener l) {
        connectBtn = Ui.text(this, label, 16, Ui.BTN_FG, Ui.MEDIUM);
        connectBtn.setGravity(Gravity.CENTER);
        connectBtn.setLetterSpacing(0.06f);
        stylePrimaryButton(connectBtn, true);
        connectBtn.setOnClickListener(l);
        return connectBtn;
    }

    private View makeErrorAndConflictNotices() {
        LinearLayout stack = Ui.column(this);

        String others = otherFujiAppsInstalled();
        if (others != null && !others.isEmpty()) {
            TextView c = Ui.text(this, "检测到已安装 " + others + "。相机同一时间只能连接一个 App，使用前请先彻底退出它们。", 11.5f, Ui.MUTED, Ui.MEDIUM);
            c.setLineSpacing(dp(3), 1f);
            c.setPadding(dp(14), dp(11), dp(14), dp(11));
            c.setBackground(Ui.bg(Ui.PAPER_DIM, 14, this));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(dp(24), 0, dp(24), dp(8));
            stack.addView(c, lp);
            conflictBox = c;
        } else {
            conflictBox = null;
        }

        errorBox = Ui.column(this);
        errorBox.setPadding(dp(14), dp(11), dp(14), dp(11));
        errorBox.setBackground(Ui.bg(Ui.CARD, 16, this));
        statusText = Ui.text(this, "", 12.5f, Ui.DANGER, Ui.REGULAR);
        statusText.setLineSpacing(dp(4), 1f);
        errorBox.addView(statusText, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        errorBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.setMargins(dp(24), 0, dp(24), dp(8));
        stack.addView(errorBox, elp);
        return stack;
    }

    /** Default home: one-tap Bluetooth pairing / reconnection. */
    private View createBleHomeView() {
        ssidInput = null;
        pwdInput = null;
        currentBtn = null;
        linkButtons.clear();
        lastStage = -1;

        LinearLayout page = Ui.column(this);
        page.setBackgroundColor(Ui.PAPER);
        page.addView(homeTopBar(false), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView homeScroll = new ScrollView(this);
        homeScroll.setFillViewport(true);
        homeScroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = Ui.column(this);
        body.setGravity(Gravity.CENTER);
        homeScroll.addView(body, new FrameLayout.LayoutParams(-1, -2));
        page.addView(homeScroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Hero / idle home content
        homeMainBox = Ui.column(this);
        homeMainBox.setGravity(Gravity.CENTER_HORIZONTAL);
        int side = dp(28);
        homeMainBox.setPadding(side, dp(6), side, dp(16));

        homeModelAboveLabel = Ui.text(this, "", 26, Ui.INK, Ui.BOLD);
        homeModelAboveLabel.setGravity(Gravity.CENTER);
        homeModelAboveLabel.setLetterSpacing(0.03f);
        homeMainBox.addView(homeModelAboveLabel, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, dp(10)));

        heroCamImage = new ImageView(this);
        heroCamImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        heroCamImage.setContentDescription("相机产品图");
        android.graphics.drawable.GradientDrawable light = new android.graphics.drawable.GradientDrawable();
        light.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
        light.setGradientRadius(dp(150));
        light.setColors(Ui.isNight(this) ? new int[]{0x424D7B89, 0x004D7B89}
                : new int[]{0x2669B1AE, 0x0069B1AE});
        heroCamImage.setBackground(light);
        homeMainBox.addView(heroCamImage, new LinearLayout.LayoutParams(-1,
                dp(getResources().getConfiguration().screenHeightDp < 690 ? 160 : 218)));

        LinearLayout pill = Ui.row(this);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(13), dp(7), dp(14), dp(7));
        pill.setBackground(Ui.bgStroke(Ui.CARD, Ui.LINE, .7f, 999, this));
        homePillDot = new View(this);
        homePillDot.setBackground(Ui.bg(Ui.ACCENT, 100, this));
        pill.addView(homePillDot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        homePillLabel = Ui.text(this, "", 12, Ui.INK, Ui.MEDIUM);
        pill.addView(homePillLabel, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(7), 0, 0, 0));
        homeMainBox.addView(pill, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(16), 0, 0));

        homeTitleLabel = Ui.text(this, "", 23, Ui.INK, Ui.BOLD);
        homeTitleLabel.setGravity(Gravity.CENTER);
        homeTitleLabel.setLetterSpacing(-0.01f);
        homeMainBox.addView(homeTitleLabel, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(14), 0, 0));

        homeSubLabel = Ui.text(this, "", 13.5f, Ui.MUTED, Ui.REGULAR);
        homeSubLabel.setGravity(Gravity.CENTER);
        homeSubLabel.setLineSpacing(dp(4), 1f);
        homeMainBox.addView(homeSubLabel, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(10), 0, 0));

        firstStepsRow = Ui.row(this);
        firstStepsRow.setGravity(Gravity.CENTER);
        firstStepsRow.addView(chipStep("1", "相机进入配对"));
        TextView arr = Ui.text(this, "→", 12, Ui.FAINT, Ui.REGULAR);
        firstStepsRow.addView(arr, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(8), 0, dp(8), 0));
        firstStepsRow.addView(chipStep("2", "点击连接相机"));
        homeMainBox.addView(firstStepsRow, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(18), 0, 0));

        body.addView(homeMainBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));


        // Notices + bottom dock (no free/no-activation footer line)
        body.addView(makeErrorAndConflictNotices(), new LinearLayout.LayoutParams(-1, -2));

        LinearLayout dock = Ui.column(this);
        dock.setPadding(dp(24), dp(4), dp(24), dp(22));

        homeLinksRow = Ui.row(this);
        homeLinksRow.setGravity(Gravity.CENTER);
        final FujiBleProtocol.Pairing p = paired;

        homeDisconnectLink = Ui.textButton(this, "断开连接", 13, Ui.DANGER, Ui.MEDIUM);
        homeDisconnectLink.setOnClickListener(v -> {
            if (busy()) return;
            doDisconnectToHome(null);
        });
        homeDisconnectLink.setVisibility(hasActiveCameraSession() ? View.VISIBLE : View.GONE);
        homeLinksRow.addView(homeDisconnectLink);

        if (p != null) {
            TextView rep = Ui.textButton(this, "重新配对", 13, Ui.MUTED, Ui.MEDIUM);
            rep.setOnClickListener(v -> onOneTapClicked(true));
            homeRePairBtn = rep;
            rep.setVisibility(hasActiveCameraSession() ? View.GONE : View.VISIBLE);
            homeLinksRow.addView(rep);
            linkButtons.add(rep);
        }
        TextView manual = Ui.textButton(this, "手动连接 Wi-Fi", 13, Ui.MUTED, Ui.MEDIUM);
        manual.setOnClickListener(v -> {
            if (busy()) return;
            homeManual = true;
            buildHome(null);
        });
        homeLinksRow.addView(manual);
        linkButtons.add(manual);
        homeLinksRow.setVisibility(busy() ? View.GONE : View.VISIBLE);
        dock.addView(homeLinksRow, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, dp(6)));

        makePrimaryButton("连接相机", v -> onBlePrimaryClicked(p == null));
        dock.addView(connectBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        page.addView(dock, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        refreshHomeHero();
        applyHomeBusyVisuals(busy(), false, "");
        return page;
    }

    /** Resolve official product cutout for the connected / paired model (read-only UI lookup). */
    private int resolveHomeModelImage() {
        String clientCam = SessionHolder.client != null ? SessionHolder.client.cameraName() : "";
        String pairedName = paired != null ? paired.displayName() : "";
        String wifiNow = cameraWifiSsidNow();
        return CameraImages.resolveDrawable(clientCam, pairedName, wifiNow, lastCameraSsid);
    }

    private void refreshHomeHero() {
        if (heroCamImage == null || homeMainBox == null) return;
        String camWifi = cameraWifiSsidNow();
        int img = resolveHomeModelImage();
        Object prev = heroCamImage.getTag();
        if (!(prev instanceof Integer) || ((Integer) prev).intValue() != img) {
            heroCamImage.setImageResource(img);
            heroCamImage.setTag(img);
        }
        String modelName = CameraImages.resolveDisplayName(
                SessionHolder.client != null ? SessionHolder.client.cameraName() : "",
                paired != null ? paired.displayName() : "",
                camWifi, lastCameraSsid);
        if (homeModelAboveLabel != null) {
            homeModelAboveLabel.setText(modelName != null ? modelName : "FUJIFILM 相机");
        }
        boolean activeSession = hasActiveCameraSession();
        if (activeSession) {
            homePillLabel.setText("相机已连接");
            homePillDot.setBackground(Ui.bg(Ui.ACCENT, 100, this));
            homeTitleLabel.setText("相册已就绪");
            homeSubLabel.setText("连接仍在保持，随时可以继续浏览和下载。");
            firstStepsRow.setVisibility(View.GONE);
        } else if (paired != null) {
            homePillLabel.setText("已配对");
            homePillDot.setBackground(Ui.bg(Ui.ACCENT, 100, this));
            homeTitleLabel.setText("连接你的相机");
            homeSubLabel.setText("打开相机蓝牙，停留在拍摄界面。\n连接后即可浏览原图或实时取景。");
            firstStepsRow.setVisibility(View.GONE);
        } else {
            homePillLabel.setText("尚未配对");
            homePillDot.setBackground(Ui.bg(Ui.MUTED, 100, this));
            homeTitleLabel.setText("首次连接");
            homeSubLabel.setText("在相机菜单中打开「配对注册」或「配对」，\n保持这个界面直到配对完成。");
            firstStepsRow.setVisibility(View.VISIBLE);
        }
        updateHomeSessionLinks(activeSession);
    }

    /** True only when an actual camera PTP session is alive in this app (never fooled by residual system Wi-Fi SSID). */
    private boolean hasActiveCameraSession() {
        FujiClient c = SessionHolder.client;
        return c != null && c.state() == FujiClient.State.GALLERY && c.isConnected();
    }

    private void updateHomeSessionLinks(boolean activeSession) {
        if (homeDisconnectLink != null) homeDisconnectLink.setVisibility(activeSession && !busy() ? View.VISIBLE : View.GONE);
        if (homeRePairBtn != null) homeRePairBtn.setVisibility(activeSession ? View.GONE : View.VISIBLE);
    }

    /** Fallback home: join the camera Wi-Fi manually (fields or current network). */
    private View createManualHomeView() {
        linkButtons.clear();
        lastStage = -1;

        LinearLayout page = Ui.column(this);
        page.setBackgroundColor(Ui.PAPER);
        page.addView(homeTopBar(true), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout body = Ui.column(this);
        body.setGravity(Gravity.CENTER);
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        homeMainBox = Ui.column(this);
        homeMainBox.setPadding(dp(24), dp(10), dp(24), dp(10));
        TextView title = Ui.text(this, "手动连接 Wi-Fi", 26, Ui.INK, Ui.BOLD);
        title.setLetterSpacing(-0.01f);
        homeMainBox.addView(title);
        TextView sub = Ui.text(this, "相机已经打开 Wi-Fi 热点时，在这里填名称和密码直接连接。", 13, Ui.MUTED, Ui.REGULAR);
        sub.setLineSpacing(dp(4), 1f);
        homeMainBox.addView(sub, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(8), 0, 0));

        LinearLayout card = Ui.column(this);
        card.setBackground(Ui.bg(Ui.CARD, 22, this));
        card.setPadding(dp(20), dp(18), dp(20), dp(20));
        ssidInput = addField(card, "相机 Wi-Fi 名称", "例如 FUJIFILM-X-T5-1234", prefs.getString("ssid", ""), false);
        card.addView(Ui.space(this, 14));
        pwdInput = addField(card, "相机 Wi-Fi 密码", "相机屏幕上显示的密码（开放网络可留空）", prefs.getString("pwd", ""), false);
        pwdInput.setImeOptions(EditorInfo.IME_ACTION_DONE);
        pwdInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                hideKeyboard();
                onConnectClicked(false);
                return true;
            }
            return false;
        });
        makePrimaryButton("连接相机", v -> onConnectClicked(false));
        card.addView(connectBtn, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, dp(54), 0, dp(20), 0, 0));

        currentBtn = Ui.text(this, "使用手机当前连接的 Wi-Fi", 14, Ui.INK, Ui.MEDIUM);
        currentBtn.setGravity(Gravity.CENTER);
        currentBtn.setBackground(Ui.ripple(Ui.bg(Color.TRANSPARENT, 14, this), 0x1F888888));
        currentBtn.setOnClickListener(v -> onConnectClicked(true));
        card.addView(currentBtn, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, dp(46), 0, dp(6), 0, 0));
        homeMainBox.addView(card, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(18), 0, 0));

        LinearLayout how = Ui.row(this);
        how.setGravity(Gravity.CENTER);
        TextView back = Ui.textButton(this, "返回蓝牙连接", 13, Ui.MUTED, Ui.MEDIUM);
        back.setOnClickListener(v -> {
            if (busy()) return;
            homeManual = false;
            buildHome(null);
        });
        linkButtons.add(back);
        how.addView(back);
        TextView guide = Ui.textButton(this, "手动连接步骤", 13, Ui.INK, Ui.MEDIUM);
        guide.setOnClickListener(v -> showManualGuide());
        how.addView(guide);
        homeMainBox.addView(how, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(10), 0, 0));

        body.addView(homeMainBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));


        page.addView(makeErrorAndConflictNotices(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        page.addView(Ui.space(this, 14), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        applyHomeBusyVisuals(busy(), false, "");
        return page;
    }

    private EditText addField(LinearLayout parent, String label, String hint, String value, boolean password) {
        TextView l = Ui.text(this, label, 12, Ui.MUTED, Ui.MEDIUM);
        parent.addView(l);
        final EditText input = new EditText(this);
        input.setText(value);
        input.setHint(hint);
        input.setHintTextColor(Ui.FAINT);
        input.setTextColor(Ui.INK);
        input.setTextSize(16);
        input.setTypeface(Ui.MEDIUM);
        input.setSingleLine(true);
        input.setBackground(Ui.bgStroke(Ui.PAPER, Ui.LINE, 1f, 12, this));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        parent.addView(input, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(8), 0, 0));
        input.setOnFocusChangeListener((v, hasFocus) -> {
            input.setBackground(Ui.bgStroke(hasFocus ? Ui.CARD : Ui.PAPER, hasFocus ? Ui.INK : Ui.LINE, hasFocus ? 1.5f : 1f, 12, this));
        });
        return input;
    }

    /** Pure UI stage classification from existing status strings; never affects flow decisions. */
    private int stageForMessage(String m) {
        return StageMapper.forMessage(m);
    }

    private void showConnectPage() {
        lastStage = -1;
        firstStage = 0;
        FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(Ui.PAPER);
        LinearLayout page = Ui.column(this);
        page.addView(homeTopBar(false), new LinearLayout.LayoutParams(-1, -2));
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout center = Ui.column(this);
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        center.setPadding(dp(10), dp(12), dp(10), dp(12));
        // Keep the icon near the upper third. On short screens the spacers collapse before scrolling.
        center.addView(new View(this), new LinearLayout.LayoutParams(1, 0, .32f));
        connBox = buildConnBox();
        center.addView(connBox, new LinearLayout.LayoutParams(-1, -2));
        center.addView(new View(this), new LinearLayout.LayoutParams(1, 0, .68f));
        scroll.addView(center, new FrameLayout.LayoutParams(-1, -2));
        page.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));

        TextView cancel = Ui.textButton(this, "取消连接", 15, Ui.INK, Ui.MEDIUM);
        cancel.setBackground(Ui.ripple(Ui.bgStroke(Ui.CARD, Ui.LINE, 1, 26, this), 0x20808080));
        cancel.setOnClickListener(v -> cancelConnection());
        page.addView(cancel, Ui.lpMargins(-1, dp(52), dp(24), dp(12), dp(24), dp(22)));
        wrap.addView(page, new FrameLayout.LayoutParams(-1, -1));
        connectPage = wrap;
        nativeSwitchRoot(wrap);
    }

    private void cancelConnection() {
        if (!busy() || showingGallery) return;
        invalidateFlow();
        if (bleCtl != null) bleCtl.close();
        String ssid = cameraWifiSsidNow();
        if (ssid != null) autoWifiAttempted = ssid;
        if (SessionHolder.wifi != null) SessionHolder.wifi.release();
        buildHome(null);
    }

    private void applyHomeBusyVisuals(boolean b, boolean error, String text) {
        if (showingGallery) return; // gallery is already open; never touch home/connect views underneath
        if (b) {
            boolean isNew = connectPage == null || connectPage.getParent() != root;
            if (isNew) showConnectPage();
        } else {
            if (connectPage != null) {
                connectPage = null;
                nativeSwitchRoot(homeView);
            }
            refreshHomeHero();
        }

        if (errorBox != null && statusText != null) {
            if (text != null && !text.isEmpty() && (!b || error)) {
                errorBox.setVisibility(View.VISIBLE);
                statusText.setTextColor(error ? Ui.DANGER : Ui.MUTED);
                fadeText(statusText, text);
            } else {
                errorBox.setVisibility(View.GONE);
            }
        }

        if (b && text != null && !text.isEmpty() && connBox != null) {
            int mapped = stageForMessage(text);
            // A parallel BLE scan can still post after Wi-Fi has won.
            if (mapped < lastStage && text.contains("正在查找")) return;
            if (lastStage < 0 && mapped >= 2) firstStage = 2;
            displayStage(Math.max(lastStage, mapped), text);
        }
    }

    private void displayStage(int stage, String text) {
        lastConnectionMessage = text;
        if (stage != lastStage) {
            lastStage = stage;
            fadeText(connStageTitle, STAGE_TITLES[stage]);
            linkIconView.setStage(stage);
            paintSteps(stage);
        }
        boolean action = text.contains("MENU/OK") || text.contains("不在配对") || text.contains("配对码");
        connStageDetail.setTextColor(action ? Ui.INK : Ui.MUTED);
        connStageDetail.setTypeface(action ? Ui.MEDIUM : Ui.REGULAR);
        fadeText(connStageDetail, connectionHint(stage, text));
    }

    private void fadeText(final TextView v, final CharSequence s) {
        if (v == null) return;
        final String str = s == null ? "" : s.toString();
        if (str.equals(v.getTag())) return;
        v.setTag(str);
        v.animate().cancel();
        if (!v.isLaidOut() || !ValueAnimator.areAnimatorsEnabled() || v.getText().length() == 0
                || v.getText().toString().equals(str)) {
            v.setText(str);
            v.setAlpha(1f);
            v.setTranslationY(0f);
            return;
        }
        v.animate().alpha(0f).translationY(-dp(4)).setDuration(110).withEndAction(() -> {
            if (!str.equals(v.getTag())) return;
            v.setText(str);
            v.setAlpha(0f);
            v.setTranslationY(dp(5));
            v.animate().alpha(1f).translationY(0f).setDuration(230).start();
        }).start();
    }

    private void setStatus(String text, boolean error) {
        if (statusText == null) return;
        final boolean b = busy();
        if (b && !error) homeError = ""; else if (error && text != null) homeError = text;
        applyHomeBusyVisuals(b, error, text == null ? "" : text);

        if (connectBtn != null) {
            stylePrimaryButton(connectBtn, !b);
            if (b) connectBtn.setText("正在连接…");
            else if (homeManual) connectBtn.setText("连接相机");
            else if (hasActiveCameraSession()) connectBtn.setText("打开相册");
            else connectBtn.setText("连接相机");
        }
        if (currentBtn != null) {
            currentBtn.setEnabled(!b);
            currentBtn.setAlpha(b ? 0.4f : 1f);
        }
        for (TextView t : linkButtons) {
            t.setEnabled(!b);
            t.setAlpha(b ? 0.4f : 1f);
        }
    }

    private void showBleGuide() {
        String msg = "首次配对（只需一次）\n\n"
                + "1  彻底退出官方 XApp、富士快传（避免抢占密钥）；打开手机蓝牙。确认相机「飞行模式」为关、「Bluetooth 开/关」为开。\n\n"
                + "2  相机进入「网络 / USB 设置 → 蓝牙 / 智能手机设置 → 配对」（X-T5 4.00 等旧固件菜单名叫「配对注册」），停在这个界面。\n"
                + "   · 注意：「选择配对目的地」里选「无连接」是“不连接直接退出”，不是清除配对！真正删除旧手机要用「删除配对注册」。\n\n"
                + "3  回到这里点「重新配对 / 配对并连接相机」。多数机型（如 X-H2 05.20、X-T5 4.00）直接核对密钥、不弹系统 6 位配对框；若弹了系统配对确认框，点确认即可。\n\n"
                + "4  配对成功后密钥会保存在手机里，以后不需要再进配对页。\n\n"
                + "以后每次连接（和 XApp 一样不用碰配对页）\n\n"
                + "· 让相机停留在普通拍摄界面（不在菜单/回放/上一段无线连接页）。\n"
                + "· 确认相机菜单「Bluetooth 连接 / 蓝牙连接」为「开」。\n"
                + "· 打开 App 点「一键连接相机」，App 会自动搜索并唤醒相机（最长自动等待 60 秒，期间不用操作相机）。\n\n"
                + "仍然连不上？\n\n"
                + "· 检查官方 XApp、富士快传是否在后台连着相机，彻底划掉它们。\n"
                + "· 如果最近用其它 App 重新配对过相机（密钥被轮换），才需要回配对页点一次「重新配对」。\n\n"
                + "还不行？\n点首页下方「诊断日志」→「复制日志」或「分享 .txt 文件」，把记录发回即可看到卡在哪一步。";
        new AlertDialog.Builder(this).setTitle("配对步骤").setMessage(msg).setPositiveButton("知道了", null).show();
    }

    // ------------------------------------------------------------------ diagnostic log dialog (copy / share .txt)

    private void showDiagDialog() {
        LinearLayout box = Ui.column(this);
        box.setPadding(dp(18), dp(8), dp(18), dp(4));

        TextView hint = Ui.text(this, "记录手机权限、扫描到的相机广播与蓝牙每一步结果（已自动隐藏配对密钥）。可发给开发者远程定位。", 12, Ui.MUTED, Ui.REGULAR);
        hint.setLineSpacing(dp(2), 1f);
        box.addView(hint, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final android.widget.ScrollView sv = new android.widget.ScrollView(this);
        final TextView preview = Ui.text(this, DiagLog.tail(120), 11, Ui.INK, Ui.REGULAR);
        preview.setTypeface(android.graphics.Typeface.MONOSPACE);
        preview.setTextIsSelectable(true);
        preview.setLineSpacing(dp(2), 1f);
        sv.addView(preview, new android.widget.ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320));
        svLp.setMargins(0, dp(10), 0, dp(10));
        box.addView(sv, svLp);

        LinearLayout row = Ui.row(this);
        TextView copyB = Ui.textButton(this, "复制日志", 13, Ui.INK, Ui.MEDIUM);
        copyB.setPadding(0, dp(8), dp(16), dp(8));
        row.addView(copyB);
        TextView shareB = Ui.textButton(this, "分享 .txt 文件", 13, Ui.INK, Ui.MEDIUM);
        shareB.setPadding(0, dp(8), dp(16), dp(8));
        row.addView(shareB);
        TextView refreshB = Ui.textButton(this, "刷新", 13, Ui.MUTED, Ui.MEDIUM);
        refreshB.setPadding(0, dp(8), dp(4), dp(8));
        row.addView(refreshB);
        box.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        refreshB.setOnClickListener(v -> {
            preview.setText(DiagLog.tail(120));
            sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
        });
        copyB.setOnClickListener(v -> {
            String report = DiagLog.exportReport(this);
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText("fuji-super-diag", report));
            Toast.makeText(this, "已复制完整日志，直接粘贴到微信发送即可", Toast.LENGTH_LONG).show();
        });
        shareB.setOnClickListener(v -> {
            Toast.makeText(this, "正在生成日志文件…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                final java.io.File f = DiagLog.exportFile(this);
                main.post(() -> {
                    if (f == null) {
                        Toast.makeText(this, "生成日志文件失败，可改用「复制日志」", Toast.LENGTH_LONG).show();
                        return;
                    }
                    try {
                        android.net.Uri uri = DiagLogProvider.uriFor(f);
                        Intent send = new Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .putExtra(Intent.EXTRA_SUBJECT, "富士互联 诊断日志")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        send.setClipData(android.content.ClipData.newRawUri(f.getName(), uri));
                        startActivity(Intent.createChooser(send, "发送诊断日志到微信"));
                    } catch (Exception e) {
                        Toast.makeText(this, "调起分享失败，可改用「复制日志」", Toast.LENGTH_LONG).show();
                    }
                });
            }, "diag-export").start();
        });

        new AlertDialog.Builder(this)
                .setTitle("连接诊断日志")
                .setView(box)
                .setNegativeButton("关闭", null)
                .setCancelable(true)
                .show();
    }

    private void showManualGuide() {
        String msg = "1  相机进入「网络 / USB 设置 → 无线通信」，打开 Wi-Fi。\n\n"
                + "2  手机在系统 Wi-Fi 里连接相机热点（名称通常以 FUJIFILM 开头），密码显示在相机屏幕上。\n\n"
                + "3  回到这里，点「使用手机当前连接的 Wi-Fi」；也可以直接填名称和密码，让 App 帮你连。\n\n"
                + "4  部分相机在第一次连接时会在屏幕上询问是否允许连接，请按相机上的「确认」。";
        new AlertDialog.Builder(this).setTitle("手动连接").setMessage(msg).setPositiveButton("知道了", null).show();
    }

    private String otherFujiAppsInstalled() {
        String[][] pkgs = {
            {"com.fujifilm.xapp", "官方 XApp"},
            {"app.fujitransfer", "富士快传"},
            {"com.fujistylelead.oc", "FujiStyle"}
        };
        StringBuilder sb = new StringBuilder();
        for (String[] p : pkgs) {
            if (p[0].equals(getPackageName())) continue;
            try {
                getPackageManager().getPackageInfo(p[0], 0);
                if (sb.length() > 0) sb.append("、");
                sb.append(p[1]);
            } catch (Exception ignored) {
            }
        }
        return sb.toString();
    }

    private void hideKeyboard() {
        View v = getCurrentFocus();
        if (v != null) {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            v.clearFocus();
        }
    }

    // ------------------------------------------------------------------ direct Wi-Fi / watching for manual joins

    private String pairSuffix(FujiBleProtocol.Pairing p) {
        return p == null ? "" : " · " + p.displayName();
    }

    /** SSID when the phone is currently on a camera hotspot (FUJIFILM-… or the last camera SSID we saw). */
    private String cameraWifiSsidNow() {
        CameraWifi w = SessionHolder.wifi;
        if (w == null) return null;
        String cur = w.currentSsid();
        if (cur != null && !cur.isEmpty()) {
            if (cur.toUpperCase(Locale.ROOT).startsWith("FUJIFILM")) return cur;
            if (!lastCameraSsid.isEmpty() && cur.equals(lastCameraSsid)) return cur;
            return null; // known non-camera Wi-Fi (e.g. home router) -> never auto-connect
        }
        // SSID string unavailable (hidden SSID on HarmonyOS): only treat as camera Wi-Fi if it has 192.168.0.x
        // AND we recently connected to a camera hotspot.
        if (!lastCameraSsid.isEmpty() && w.findCameraNetwork(lastCameraSsid) != null) return lastCameraSsid;
        return null;
    }

    private void saveCameraSsid(String ssid) {
        if (ssid == null || ssid.isEmpty()) return;
        lastCameraSsid = ssid;
        prefs.edit().putString("camera_ssid", ssid).apply();
    }

    private void onBlePrimaryClicked(boolean forcePair) {
        if (busy()) return;
        hideKeyboard();
        if (hasActiveCameraSession()) {
            showGallery(SessionHolder.client); // existing live session: straight back to gallery, zero reconnect
            return;
        }
        final String camSsid = cameraWifiSsidNow();
        if (camSsid != null) {
            autoWifiAttempted = camSsid;
            saveCameraSsid(camSsid);
            pendingPermissionAction = () -> startDirectWifiConnect(camSsid);
            requestNeededPermissions();
            return;
        }
        pendingPermissionAction = () -> startBle(forcePair);
        requestNeededPermissions();
    }

    private void startDirectWifiConnect(final String ssid) {
        final int gen = beginFlow();
        if (gen < 0) return;
        autoWifiAttempted = ssid;
        setStatus("已连接相机 Wi-Fi，正在打开相册…", false);
        io.execute(() -> {
            Network n = findJoinedCameraNetwork(ssid);
            if (n == null) n = SessionHolder.wifi.findNetwork(ssid);
            if (n == null) {
                main.post(() -> failFlow(gen, "没有找到可用的相机 Wi-Fi 网络。请在系统 Wi-Fi 设置里连接相机热点后再试。"));
                return;
            }
            connectClient(n, ssid, gen);
        });
    }

    private final Runnable wifiWatch = new Runnable() {
        @Override
        public void run() {
            if (isFinishing()) return;
            if (!showingGallery && !homeManual && !busy() && !hasActiveCameraSession()) {
                String s = cameraWifiSsidNow();
                if (s != null && !s.equals(autoWifiAttempted)) {
                    autoWifiAttempted = s;
                    saveCameraSsid(s);
                    startDirectWifiConnect(s);
                }
            }
            // Keep home connection status strictly live: refresh text/pill/button every tick from real session state
            if (!showingGallery && !busy() && homeView != null && !isFinishing()) {
                refreshHomeHero();
                if (connectBtn != null && !busy() && !homeManual) {
                    connectBtn.setText(hasActiveCameraSession() ? "打开相册" : "连接相机");
                }
            }
            main.postDelayed(this, 1000);
        }
    };

    // ------------------------------------------------------------------ one-tap Bluetooth flow

    private void onOneTapClicked(boolean forcePair) {
        if (busy()) return;
        hideKeyboard();
        pendingPermissionAction = () -> startBle(forcePair);
        requestNeededPermissions();
    }

    private void startBle(boolean forcePair) {
        Log.i("FlowLog", "startBle forcePair=" + forcePair);
        if (bleCtl == null) return;
        final int gen = beginFlow();
        if (gen < 0) return;
        activeBleFlow = gen;
        setStatus(forcePair ? "正在查找相机蓝牙…" : "正在查找相机蓝牙，并探测相机 Wi-Fi…", false);
        bleCtl.start(paired, forcePair);
        if (!forcePair && paired != null) {
            startWifiDirectAssist(gen);
        }
    }

    /**
     * Parallel Wi-Fi Direct path: if the camera is already sitting on its Wi-Fi waiting screen, its AP is on air
     * even though legacy BLE does not advertise. Detect it via scan (BSSID preferred, works with hidden SSID)
     * and join the Wi-Fi directly using the whitelist-approved WifiNetworkSpecifier, then run PTP.
     * Uses a shared requestNetwork (coalesced with the BLE path) and claimPtp() so only one PTP session starts.
     */
    private void startWifiDirectAssist(final int gen) {
        final String targetSsid = lastCameraSsid != null && !lastCameraSsid.isEmpty()
                ? lastCameraSsid : prefs.getString("camera_ssid", "");
        if (targetSsid == null || targetSsid.isEmpty()) return;
        Thread t = new Thread(() -> {
            try {
                // Already on camera Wi-Fi with IP? Existing watcher/direct handler covers it.
                if (findJoinedCameraNetwork(targetSsid) != null) return;
                android.content.SharedPreferences bc = getSharedPreferences("wifi_bssid_cache", MODE_PRIVATE);
                String bssid = targetSsid.equals(bc.getString("ssid", "")) ? bc.getString("bssid", "") : "";

                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm == null) return;
                try { wm.startScan(); } catch (Exception ignored) {}
                Thread.sleep(2200);
                if (!isFlowActive(gen)) return;
                boolean apOnAir = false;
                try {
                    java.util.List<android.net.wifi.ScanResult> results = wm.getScanResults();
                    if (results != null) {
                        for (android.net.wifi.ScanResult r : results) {
                            String rb = r.BSSID == null ? "" : r.BSSID.toUpperCase(Locale.ROOT);
                            String rs = r.SSID == null ? "" : r.SSID.replace("\"", "");
                            if (!bssid.isEmpty() && bssid.equalsIgnoreCase(rb)) { apOnAir = true; break; }
                            if (!rs.isEmpty() && rs.equals(targetSsid)) { apOnAir = true; break; }
                        }
                    }
                } catch (Exception e) {
                    Log.w("FlowLog", "wifi scan results read failed: " + e);
                }
                Log.i("FlowLog", "Wi-Fi direct assist scan apOnAir=" + apOnAir + " targetSsid=" + targetSsid + " bssid=" + bssid);
                if (!apOnAir || !isFlowActive(gen)) return;

                final String pass = targetSsid.equals(prefs.getString("ssid", "")) ? prefs.getString("pwd", "") : "";
                final String useBssid = bssid;
                main.post(() -> {
                    if (!isFlowActive(gen) || showingGallery) return;
                    setStatus("发现相机 Wi-Fi 热点在广播，正在直接加入相机 Wi-Fi…", false);
                    SessionHolder.wifi.connect(targetSsid, pass, useBssid, new CameraWifi.Callback() {
                        @Override
                        public void onNetwork(Network network, String usedSsid) {
                            main.post(() -> {
                                if (!isFlowActive(gen) || isFinishing() || showingGallery) return;
                                setStatus("已加入相机 Wi-Fi，正在打开相册…", false);
                                io.execute(() -> connectClient(network, targetSsid, gen));
                            });
                        }

                        @Override
                        public void onError(String message) {
                            main.post(() -> {
                                if (!isFlowActive(gen) || handledDirectDone()) return;
                            });
                        }
                    });
                });
            } catch (Exception e) {
                Log.w("FlowLog", "wifi direct assist error: " + e);
            }
        }, "wifi-direct-assist");
        t.setDaemon(true);
        t.start();
    }

    private boolean handledDirectDone() {
        return showingGallery || !busy();
    }

    private void failBle(String message) {
        failFlow(-1, message);
    }

    private void failFlow(int gen, String message) {
        Log.i("FlowLog", "failFlow gen=" + gen + " msg=" + message);
        main.post(() -> {
            synchronized (flowLock) {
                if (gen >= 0 && flowSeq != gen) return;
            }
            invalidateFlow();
            if (bleCtl != null) bleCtl.close();
            // Unbind process routing only; never unregister Wi-Fi request here or a Wi-Fi join in progress gets torn down.
            if (SessionHolder.wifi != null) SessionHolder.wifi.unbindProcessOnly();
            if (isFinishing() || showingGallery) return;
            buildHome(message == null || "已取消。".equals(message) ? null : message);
        });
    }

    // ------------------------------------------------------------------ manual Wi-Fi flow

    private void onConnectClicked(boolean useCurrent) {
        if (busy()) return;
        hideKeyboard();
        String ssid;
        String pwd;
        if (useCurrent) {
            ssid = "";
            pwd = "";
        } else {
            if (ssidInput == null || pwdInput == null) return;
            ssid = ssidInput.getText().toString().trim();
            pwd = pwdInput.getText().toString().trim();
            if (ssid.isEmpty()) {
                setStatus("请填写相机 Wi-Fi 名称，或点下面「使用手机当前连接的 Wi-Fi」。", true);
                return;
            }
        }
        prefs.edit().putString("ssid", useCurrent ? prefs.getString("ssid", "") : ssid)
                .putString("pwd", useCurrent ? prefs.getString("pwd", "") : pwd).apply();
        pendingPermissionAction = () -> doConnect(ssid, pwd);
        requestNeededPermissions();
    }

    private void requestNeededPermissions() {
        List<String> need = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission("android.permission.BLUETOOTH_SCAN") != PackageManager.PERMISSION_GRANTED) {
                need.add("android.permission.BLUETOOTH_SCAN");
            }
            if (checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED) {
                need.add("android.permission.BLUETOOTH_CONNECT");
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.NEAREST_WIFI_DEVICES") != PackageManager.PERMISSION_GRANTED) {
                need.add("android.permission.NEAREST_WIFI_DEVICES");
            }
        } else if (Build.VERSION.SDK_INT <= 32) {
            // Like tiaxter nearPermissions(): on Android 12/12L request fine location for Wi-Fi getScanResults(),
            // but never gate BLE on it (BLUETOOTH_SCAN asserts neverForLocation). On Android 13+ never request it.
            if (Build.VERSION.SDK_INT >= 23
                    && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                need.add(Manifest.permission.ACCESS_FINE_LOCATION);
            }
        }
        // Notification permission is deliberately NOT bundled into the connection permission prompt: denying
        // notifications must never block pairing or add another dialog during first pairing.
        if (!need.isEmpty()) {
            requestPermissions(need.toArray(new String[0]), REQ_PERM);
        } else {
            runPending();
        }
    }

    private void runPending() {
        Runnable r = pendingPermissionAction;
        pendingPermissionAction = null;
        if (r != null) r.run();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERM) {
            boolean ok = true;
            if (Build.VERSION.SDK_INT >= 31) {
                if (checkSelfPermission("android.permission.BLUETOOTH_SCAN") != PackageManager.PERMISSION_GRANTED
                        || checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED) {
                    ok = false;
                }
            }
            if (Build.VERSION.SDK_INT < 31
                    && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && Build.VERSION.SDK_INT >= 23) {
                ok = false;
            }
            if (!ok) {
                pendingPermissionAction = null;
                invalidateFlow();
                String msg = Build.VERSION.SDK_INT >= 31
                        ? "缺少蓝牙「附近的设备」权限，无法搜索和连接相机蓝牙。请重新点击连接并在系统弹窗里点「允许」；若已勾选不再询问，请到系统「设置 → 应用 → 富士互联 → 权限」中手动开启。"
                        : "缺少位置/附近设备权限，系统要求授予该权限才能查找相机 Wi-Fi 与蓝牙。请重新点击连接并允许权限。";
                DiagLog.add("PERM", "permission result NOT granted enough: " + msg);
                if (!showingGallery) buildHome(msg);
                return;
            }
            runPending();
        }
    }

    private void doConnect(String ssid, String pwd) {
        final int gen = beginFlow();
        if (gen < 0) return;
        setStatus("正在连接相机 Wi-Fi…", false);
        SessionHolder.wifi.connect(ssid, pwd, new CameraWifi.Callback() {
            @Override
            public void onNetwork(Network network, String usedSsid) {
                main.post(() -> {
                    if (!isFlowActive(gen) || isFinishing()) return;
                    setStatus("正在与相机握手…", false);
                    io.execute(() -> connectClient(network, usedSsid, gen));
                });
            }

            @Override
            public void onError(String message) {
                main.post(() -> {
                    if (!isFlowActive(gen)) return;
                    endFlow(gen);
                    setStatus(message, true);
                });
            }
        });
    }

    private void connectClient(Network network, String usedSsid, int gen) {
        if (!claimPtp(gen)) {
            Log.i("FlowLog", "connectClient skipped (PTP already claimed for gen=" + gen + ")");
            return;
        }
        Log.i("FlowLog", "connectClient enter gen=" + gen + " ssid=" + usedSsid + " net=" + network);
        try {
            // Never leave an earlier client socket open: one phone app -> one camera PTP session.
            FujiClient old = SessionHolder.client;
            if (old != null) {
                SessionHolder.client = null;
                old.abortAndClose();
            }
            Network targetNet = network;
            if (usedSsid != null && usedSsid.toUpperCase(Locale.ROOT).startsWith("FUJIFILM")) {
                // DHCP on the camera hotspot can take a couple of seconds after SSID joins; wait for 192.168.0.x.
                for (int i = 0; i < 8 && isFlowActive(gen) && !SessionHolder.wifi.hasCameraIp(targetNet); i++) {
                    try {
                        Thread.sleep(400);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    Network re = findJoinedCameraNetwork(usedSsid);
                    if (re != null) targetNet = re;
                    else {
                        Network byName = SessionHolder.wifi.findNetwork(usedSsid);
                        if (byName != null) targetNet = byName;
                    }
                }
            }
            if (!isFlowActive(gen)) return;
            SessionHolder.wifi.bindProcessTo(targetNet);
            SocketOpener opener = SessionHolder.wifi.opener(targetNet);
            FujiClient.Options o = new FujiClient.Options();
            o.clientName = "Fuji Transfer"; // exact PTP friendly name used by XApp / reference client
            o.handshakeTimeoutMs = 20000;
            o.tcpConnectAttempts = 20;
            o.busyHandshakeRetries = 29;
            final FujiClient c = new FujiClient(opener, o);
            pendingClient = c;
            c.connect(message -> main.post(() -> {
                if (isFlowActive(gen) && !showingGallery && !isFinishing() && statusText != null) {
                    setStatus(message, false);
                }
            }));
            if (!isFlowActive(gen)) {
                c.abortAndClose();
                releasePtpClaim(gen);
                return;
            }
            pendingClient = null;
            main.post(() -> {
                if (!isFlowActive(gen) || isFinishing()) {
                    c.abortAndClose();
                    return;
                }
                endFlow(gen);
                onConnected(c, usedSsid);
            });
        } catch (IOException | RuntimeException e) {
            Log.w("FujiPtp", "PTP connect failed: " + e.getMessage(), e);
            pendingClient = null;
            releasePtpClaim(gen); // allow another parallel path / later BLE retry to attempt PTP
            // Do NOT close bleCtl here: the parallel BLE path may still be in progress.
            main.post(() -> {
                if (!isFlowActive(gen)) return;
                if (bleCtl != null && bleCtl.isBusy() && isFlowActive(gen)) {
                    setStatus("Wi-Fi 直连暂未就绪，蓝牙唤醒路径仍在继续…", false);
                    return;
                }
                endFlow(gen);
                if (!showingGallery && !isFinishing()) buildHome(friendlyConnectError(e));
            });
        }
    }

    private String friendlyConnectError(Exception e) {
        String m = e.getMessage() == null ? "" : e.getMessage();
        if (m.contains("忙于上一次的连接") || m.contains("一直忙")) {
            return m + "\n提示：手机中安装的官方 XApp、富士快传若曾在后台运行，请先在系统「最近任务」里彻底划掉它们。";
        }
        if (m.contains("相机拒绝了连接")) {
            return m;
        }
        if (m.contains("传图端口") || m.contains("连不上相机")) {
            return m + "\n请确认手机确实连在相机的 Wi-Fi（192.168.0.x）上，且官方 XApp 等其它 App 未在后台连接相机。";
        }
        if (m.contains("Read timed out") || m.contains("超时")) {
            return "相机没有回应连接请求。通常是相机仍被另一个 App 或上一次会话占用：请彻底退出 XApp / 富士快传，并在相机菜单里关闭再重新开启 Wi-Fi（或重启相机），然后再点连接。";
        }
        return "连接失败：" + (m.isEmpty() ? "请重试" : m);
    }

    private void onConnected(FujiClient c, String ssid) {
        SessionHolder.wifi.keepCurrentNetworkRequestAlive();
        if (bleCtl != null) bleCtl.cancelPendingIfNoGatt();
        if (isFinishing()) {
            c.abortAndClose();
            SessionHolder.wifi.release();
            if (bleCtl != null) bleCtl.close();
            return;
        }
        connecting = false;
        bleBusy = false;
        autoWifiAttempted = null;
        if (ssid != null && !ssid.isEmpty()) saveCameraSsid(ssid);
        SessionHolder.wifi.cacheCurrentWifiBssidIfMatch(ssid == null ? "" : ssid);
        SessionHolder.client = c;
        SessionHolder.cameraSsid = ssid == null ? "" : ssid;
        if (SessionHolder.repo != null) SessionHolder.repo.close();
        GalleryRepo repo = new GalleryRepo(this, c);
        repo.setListener(this);
        SessionHolder.repo = repo;
        repo.setHandles(c.handles());
        // Open gallery immediately in the same frame (showingGallery=true before any watcher tick) using native transition.
        showGallery(c);
    }

    // ------------------------------------------------------------------ gallery

    private void showGallery(final FujiClient c) {
        showingGallery = true;
        wasDownloading = DownloadManager.get().isActive();
        View v = buildGalleryView(c);
        connectPage = null;
        homeView = null;
        galleryView = v;
        nativeSwitchRoot(v);
        updateHeader();
        updateBars();
    }

    private View buildGalleryView(final FujiClient c) {
        LinearLayout page = Ui.column(this);
        page.setBackgroundColor(Ui.PAPER);

        LinearLayout header = Ui.column(this);
        int hs = dp(20);
        header.setPadding(hs, dp(12), hs, dp(12));

        LinearLayout topRow = Ui.row(this);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new DotView(this, Ui.ACCENT);
        topRow.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        headerConnected = Ui.text(this, (c.cameraName().isEmpty() ? "相机" : c.cameraName()) + " 已连接", 12.5f, Ui.MUTED, Ui.MEDIUM);
        topRow.addView(headerConnected, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(8), 0, 0, 0));
        View spring = new View(this);
        topRow.addView(spring, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView disconnect = Ui.textButton(this, "断开", 13, Ui.MUTED, Ui.MEDIUM);
        disconnect.setOnClickListener(v -> onDisconnectClicked());
        topRow.addView(disconnect);
        header.addView(topRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout titleRow = Ui.row(this);
        TextView title = Ui.text(this, "相册", 32, Ui.INK, Ui.BLACK);
        title.setLetterSpacing(-0.02f);
        titleRow.addView(title);
        View sp = new View(this);
        headerCount = Ui.text(this, "", 13, Ui.MUTED, Ui.MEDIUM);
        headerCount.setSingleLine(true);
        titleRow.addView(headerCount, Ui.lpMargins(-2, -2, dp(10), 0, 0, 0));
        titleRow.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        selectModeBtn = Ui.textButton(this, "选择", 14, Ui.INK, Ui.MEDIUM);
        selectModeBtn.setBackground(Ui.ripple(Ui.bg(Ui.PAPER_DIM, 22, this), 0x22888888));
        selectModeBtn.setOnClickListener(v -> {
            if (DownloadManager.get().isActive()) return;
            selecting = !selecting;
            selected.clear();
            adapter.notifyDataSetChanged();
            updateBars();
        });
        titleRow.addView(selectModeBtn, new LinearLayout.LayoutParams(dp(76), dp(42)));
        header.addView(titleRow, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(8), 0, 0));

        page.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Dual-slot segmented selector (Material 3 segmented pill, hidden on single-slot bodies)
        LinearLayout seg = Ui.row(this);
        seg.setBackground(Ui.bg(Ui.PAPER_DIM, 21, this));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));
        final int[] filterIds = {0, 1, 2};
        final String[] filterNames = {"全部", "卡槽 1", "卡槽 2"};
        cardFilterTabs = new TextView[3];
        for (int i = 0; i < 3; i++) {
            final int f = filterIds[i];
            TextView tab = Ui.text(this, filterNames[i], 13, Ui.MUTED, Ui.MEDIUM);
            tab.setGravity(Gravity.CENTER);
            tab.setBackground(Ui.ripple(Ui.bg(Color.TRANSPARENT, 18, this), 0x14888888));
            tab.setOnClickListener(v -> onCardFilterSelected(f));
            cardFilterTabs[i] = tab;
            seg.addView(tab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        cardFilterBar = seg;
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        segLp.leftMargin = dp(20); segLp.rightMargin = dp(20); segLp.bottomMargin = dp(8);
        page.addView(seg, segLp);
        paintCardFilterBar(c);

        FrameLayout body = new FrameLayout(this);
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        grid = new GridView(this);
        grid.setNumColumns(3);
        grid.setHorizontalSpacing(dp(5));
        grid.setVerticalSpacing(dp(5));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setSelector(new ColorDrawable(Color.TRANSPARENT));
        grid.setVerticalScrollBarEnabled(false);
        grid.setBackgroundColor(Ui.PAPER);
        grid.setClipToPadding(false);
        grid.setPadding(dp(12), dp(2), dp(12), dp(16));
        body.addView(grid, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        emptyText = Ui.text(this, "相机存储卡里还没有照片", 14, Ui.MUTED, Ui.REGULAR);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setVisibility(View.GONE);
        body.addView(emptyText, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        int darkBar = Color.parseColor("#1C1D21");
        selectionBar = Ui.row(this);
        selectionBar.setBackground(Ui.bgStroke(darkBar, 0x33FFFFFF, .7f, 32, this));
        selectionBar.setElevation(dp(5));
        selectionBar.setPadding(dp(17), dp(8), dp(8), dp(8));
        selectionBar.setVisibility(View.GONE);
        selectionBar.setMinimumHeight(dp(58));
        selectionText = Ui.text(this, "已选 0 张", 14, Color.WHITE, Ui.MEDIUM);
        selectionText.setSingleLine();
        selectionText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        selectionBar.addView(selectionText, new LinearLayout.LayoutParams(0, -2, 1f));
        selectAllBtn = Ui.textButton(this, "全选", 13, Color.WHITE, Ui.MEDIUM);
        selectAllBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
        selectAllBtn.setMinimumHeight(dp(44));
        selectAllBtn.setOnClickListener(v -> toggleSelectAll());
        selectionBar.addView(selectAllBtn);
        downloadBtn = Ui.text(this, "下载原图", 13, Color.parseColor("#1A1B1D"), Ui.BOLD);
        downloadBtn.setGravity(Gravity.CENTER);
        downloadBtn.setPadding(dp(13), dp(8), dp(15), dp(8));
        downloadBtn.setMinimumHeight(dp(44));
        android.graphics.drawable.Drawable arrow = getDrawable(R.drawable.ui_ic_download).mutate();
        arrow.setBounds(0, 0, dp(18), dp(18));
        downloadBtn.setCompoundDrawables(arrow, null, null, null);
        downloadBtn.setCompoundDrawablePadding(dp(4));
        downloadBtn.setBackground(Ui.ripple(Ui.bg(Color.WHITE, 100, this), 0x33000000));
        downloadBtn.setOnClickListener(v -> startDownload());
        selectionBar.addView(downloadBtn, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(8), 0, 0, 0));
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        slp.leftMargin = dp(14); slp.rightMargin = dp(14); slp.bottomMargin = dp(14);
        body.addView(selectionBar, slp);

        progressBox = Ui.column(this);
        progressBox.setBackground(Ui.bgStroke(darkBar, 0x33FFFFFF, .7f, 24, this));
        progressBox.setElevation(dp(5));
        progressBox.setPadding(dp(18), dp(15), dp(14), dp(14));
        LinearLayout pr1 = Ui.row(this);
        progressTitle = Ui.text(this, "", 14, Color.WHITE, Ui.MEDIUM);
        progressTitle.setSingleLine(true);
        progressTitle.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        pr1.addView(progressTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        progressPct = Ui.text(this, "0%", 14, Color.WHITE, Ui.BOLD);
        pr1.addView(progressPct, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(10), 0, 0, 0));
        progressBox.addView(pr1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        progressLine = new ProgressLineView(this);
        progressBox.addView(progressLine, Ui.lpMargins(ViewGroup.LayoutParams.MATCH_PARENT, dp(4), 0, dp(11), 0, 0));
        LinearLayout pr2 = Ui.row(this);
        progressSub = Ui.text(this, "", 12, Color.parseColor("#BDBEC6"), Ui.REGULAR);
        progressSub.setSingleLine(true);
        progressSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pr2.addView(progressSub, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        progressCancel = Ui.textButton(this, "取消", 13, Color.WHITE, Ui.MEDIUM);
        progressCancel.setPadding(dp(12), dp(6), dp(4), dp(6));
        progressCancel.setOnClickListener(v -> DownloadManager.get().cancel());
        pr2.addView(progressCancel, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(8), 0, 0, 0));
        progressBox.addView(pr2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        progressBox.setVisibility(View.GONE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        plp.leftMargin = dp(14); plp.rightMargin = dp(14); plp.bottomMargin = dp(14);
        body.addView(progressBox, plp);

        // Material 3 style bottom navigation bar with explicit height (never clipped)
        LinearLayout tabs = Ui.row(this);
        tabs.setBackgroundColor(Ui.PAPER);
        LinearLayout tabPhotos = buildTab("相册", true);
        LinearLayout tabLive = buildTab("实时图传", false);
        tabPhotos.setOnClickListener(v -> grid.smoothScrollToPosition(0));
        tabLive.setOnClickListener(v -> onLiveTab());
        tabs.addView(tabPhotos, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        tabs.addView(tabLive, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        page.addView(tabs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));

        displayHandles.clear();
        if (SessionHolder.client != null) displayHandles.addAll(SessionHolder.client.handles());
        adapter = new GalleryAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((parent, view, position, id) -> {
            long handle = adapter.getItem(position);
            if (!selecting) {
                openPhotoViewer(position);
                return;
            }
            if (!selected.remove(handle)) selected.add(handle);
            if (selected.isEmpty()) selecting = false;
            adapter.notifyDataSetChanged();
            updateBars();
        });
        grid.setOnItemLongClickListener((parent, view, position, id) -> {
            if (DownloadManager.get().isActive()) return true;
            long handle = adapter.getItem(position);
            view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
            if (!selected.remove(handle)) selected.add(handle);
            selecting = !selected.isEmpty();
            adapter.notifyDataSetChanged();
            updateBars();
            return true;
        });
        if (displayHandles.isEmpty()) {
            emptyText.setVisibility(View.VISIBLE);
            grid.setVisibility(View.GONE);
        } else {
            emptyText.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
        }
        return page;
    }

    private LinearLayout buildTab(String label, boolean active) {
        LinearLayout box = Ui.column(this);
        box.setGravity(Gravity.CENTER);
        box.setBackground(Ui.ripple(Ui.bg(Color.TRANSPARENT, 12, this), 0x14888888));
        int color = active ? Ui.INK : Ui.MUTED;

        LinearLayout pill = Ui.row(this);
        pill.setGravity(Gravity.CENTER);
        if (active) pill.setBackground(Ui.bg(Ui.PAPER_DIM, 14, this));
        ImageView ic = new ImageView(this);
        ic.setImageResource("实时图传".equals(label) ? R.drawable.ui_ic_live : R.drawable.ui_ic_photos);
        ic.setColorFilter(color);
        pill.addView(ic, new LinearLayout.LayoutParams(dp(20), dp(20)));
        box.addView(pill, new LinearLayout.LayoutParams(dp(52), dp(28)));

        TextView t = Ui.text(this, label, 11.5f, color, active ? Ui.MEDIUM : Ui.REGULAR);
        t.setGravity(Gravity.CENTER);
        box.addView(t, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(4), 0, 0));
        return box;
    }

    private void paintCardFilterBar(FujiClient c) {
        if (cardFilterBar == null || cardFilterTabs == null) return;
        boolean dual = c != null && c.slotCount() == 2;
        cardFilterBar.setVisibility(dual ? View.VISIBLE : View.GONE);
        if (!dual) return;
        int cur = c.cardFilter();
        for (int i = 0; i < cardFilterTabs.length; i++) {
            TextView t = cardFilterTabs[i];
            if (t == null) continue;
            boolean on = i == cur;
            t.setBackground(Ui.ripple(Ui.bg(on ? Ui.CARD : Color.TRANSPARENT, 18, this), 0x14888888));
            t.setTextColor(on ? Ui.INK : Ui.MUTED);
            t.setTypeface(on ? Ui.BOLD : Ui.MEDIUM);
        }
    }

    private void onCardFilterSelected(int filter) {
        if (DownloadManager.get().isActive()) return;
        final FujiClient c = SessionHolder.client;
        if (c == null || c.slotCount() != 2 || c.state() != FujiClient.State.GALLERY) return;
        final int target = (filter == 1 || filter == 2) ? filter : 0;
        final boolean changed = c.cardFilter() != target;
        if (changed) {
            c.setCardFilter(target);
            List<Long> cached = c.handles();
            displayHandles.clear();
            displayHandles.addAll(cached);
            selected.clear();
            selecting = false;
            GalleryRepo repo = SessionHolder.repo;
            if (repo != null) {
                repo.setHandles(cached);
                repo.setPaused(DownloadManager.get().isActive());
            }
            if (grid != null) grid.setSelection(0);
            if (adapter != null) adapter.notifyDataSetChanged();
            paintCardFilterBar(c);
            updateHeader();
            updateBars();
        }
        // Original K() re-reads R() from the camera on every filter change instead of trusting a stale first cache.
        final int seq = ++cardFilterReloadSeq;
        io.execute(() -> {
            if (seq != cardFilterReloadSeq || DownloadManager.get().isActive()) return;
            List<Long> fresh;
            try {
                fresh = c.refreshHandlesForFilter(target);
            } catch (Exception e) {
                return;
            }
            main.post(() -> {
                if (seq != cardFilterReloadSeq || !showingGallery || SessionHolder.client != c
                        || c.state() != FujiClient.State.GALLERY || c.cardFilter() != target) return;
                if (fresh.equals(displayHandles)) {
                    updateHeader();
                    return;
                }
                displayHandles.clear();
                displayHandles.addAll(fresh);
                selected.retainAll(fresh);
                if (fresh.isEmpty()) selecting = false;
                GalleryRepo repo = SessionHolder.repo;
                if (repo != null) {
                    repo.setHandles(fresh);
                    repo.setPaused(DownloadManager.get().isActive());
                }
                if (adapter != null) adapter.notifyDataSetChanged();
                updateHeader();
                updateBars();
            });
        });
    }

    private void updateHeader() {
        if (headerCount == null) return;
        int n = displayHandles.size();
        headerCount.setText(n == 0 ? "暂无照片" : "共 " + n + " 张");
        if (emptyText != null) {
            FujiClient c = SessionHolder.client;
            String msg = "相机存储卡里还没有照片";
            if (c != null && c.slotCount() == 2) {
                msg = c.cardFilter() == 1 ? "卡槽 1 里还没有照片"
                        : c.cardFilter() == 2 ? "卡槽 2 里还没有照片" : "两张存储卡里都还没有照片";
            }
            emptyText.setText(msg);
        }
        if (emptyText != null && grid != null) {
            boolean empty = n == 0;
            emptyText.setVisibility(empty ? View.VISIBLE : View.GONE);
            grid.setVisibility(empty ? View.GONE : View.VISIBLE);
        }
    }

    private void toggleSelectAll() {
        if (adapter == null) return;
        if (selected.size() >= displayHandles.size()) {
            selected.clear();
            selecting = false;
        } else {
            selected.addAll(displayHandles);
        }
        adapter.notifyDataSetChanged();
        updateBars();
    }

    private void startDownload() {
        if (selected.isEmpty()) return;
        List<Long> list = new ArrayList<>(selected);
        if (!DownloadManager.get().start(list)) return;
        wasDownloading = true;
        lastSavedCount = 0;
        cardFilterReloadSeq++;
        selecting = false;
        selected.clear();
        if (adapter != null) adapter.notifyDataSetChanged();
        updateBars();
    }

    private void updateBars() {
        if (selectionBar == null) return;
        DownloadManager.State s = DownloadManager.get().snapshot();
        adapterSetPaused(s.active);
        selectModeBtn.setVisibility(s.active || displayHandles.isEmpty() ? View.GONE : View.VISIBLE);
        selectModeBtn.setText(selecting ? "取消" : "选择");
        boolean picking = selecting && !s.active;
        if (cardFilterTabs != null) {
            for (TextView tab : cardFilterTabs) tab.setEnabled(!s.active);
        }
        int bottom = dp(s.active ? 126 : picking ? 90 : 16);
        if (grid.getPaddingBottom() != bottom) {
            grid.setPadding(grid.getPaddingLeft(), grid.getPaddingTop(), grid.getPaddingRight(), bottom);
        }
        showBar(selectionBar, picking);
        showBar(progressBox, s.active);
        if (s.active) {
            progressCancel.setEnabled(!s.cancelling);
            progressCancel.setAlpha(s.cancelling ? .55f : 1f);
            progressCancel.setText(s.cancelling ? "取消中" : "取消");
            String count = Math.min(s.done + 1, s.total) + " / " + s.total;
            progressTitle.setText(count + "   " + (s.currentName.isEmpty() ? s.phase : s.currentName));
            float fraction = s.fraction();
            progressPct.setText(s.totalBytes == 0 && s.done == 0 ? "" : Math.round(100 * fraction) + "%");
            if (s.cancelling) progressSub.setText("正在结束当前操作…");
            else if (s.totalBytes == 0) progressSub.setText("已保存 " + s.succeeded + " 项");
            else if (s.bytes == s.totalBytes || s.bytes == 0) progressSub.setText(s.phase);
            else progressSub.setText(human(s.bytes) + " / " + human(s.totalBytes));
            progressLine.setProgress(fraction);
        } else if (picking) {
            selectionText.setText(selected.isEmpty() ? "选择照片" : "已选 " + selected.size() + " 项");
            selectAllBtn.setText(selected.size() >= displayHandles.size() ? "取消全选" : "全选");
            downloadBtn.setEnabled(!selected.isEmpty());
            downloadBtn.setAlpha(selected.isEmpty() ? .52f : 1f);
        }
    }

    private void showBar(View bar, boolean visible) {
        if ((bar.getVisibility() == View.VISIBLE) == visible) return;
        bar.animate().cancel();
        bar.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible && ValueAnimator.areAnimatorsEnabled()) {
            bar.setTranslationY(dp(12));
            bar.setAlpha(0f);
            bar.animate().alpha(1f).translationY(0).setDuration(210).start();
        } else {
            bar.setTranslationY(0);
            bar.setAlpha(1);
        }
    }

    private void adapterSetPaused(boolean paused) {
        GalleryRepo repo = SessionHolder.repo;
        if (repo != null) repo.setPaused(paused);
    }

    private static String human(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024L * 1024) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.ROOT, "%.2f GB", bytes / 1073741824.0);
    }

    private void onLiveTab() {
        if (DownloadManager.get().isActive()) {
            Toast.makeText(this, "正在传输照片，请等传输结束或取消后再进入实时图传", Toast.LENGTH_SHORT).show();
            return;
        }
        FujiClient c = SessionHolder.client;
        if (c == null || c.state() != FujiClient.State.GALLERY) {
            Toast.makeText(this, "与相机的连接已断开，请重新连接", Toast.LENGTH_SHORT).show();
            return;
        }
        if (SessionHolder.repo != null) SessionHolder.repo.setPaused(true);
        startActivity(new Intent(this, LiveViewActivity.class));
    }

    // ------------------------------------------------------------------ download listener / repo listener

    @Override
    public void onDownloadChanged() {
        main.post(this::handleDownloadChanged);
    }

    private void handleDownloadChanged() {
        if (!showingGallery) {
            adapterSetPaused(DownloadManager.get().isActive());
            if (adapter != null) adapter.notifyDataSetChanged();
            return;
        }
        DownloadManager.State s = DownloadManager.get().snapshot();
        updateBars();
        // Byte progress should only rebind the progress panel, never a full screen of photos.
        if (adapter != null && (!s.active || lastSavedCount != s.succeeded)) adapter.notifyDataSetChanged();
        lastSavedCount = s.succeeded;
        if (wasDownloading && !s.active) {
            if (s.error != null) {
                showNotice("传输提示", s.error + (s.succeeded > 0 ? "\n\n已成功保存 " + s.succeeded + " 张。" : ""));
            } else if (s.cancelled) {
                if (s.succeeded > 0) toast("已取消，已保存 " + s.succeeded + " 张");
            } else {
                toast(s.succeeded > 0 ? "已保存 " + s.succeeded + " 项到手机" : "没有文件被保存");
            }
        }
        wasDownloading = s.active;
    }

    @Override
    public void onGalleryUpdated() {
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    private void showNotice(String title, String message) {
        if (isFinishing()) return;
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("知道了", null).show();
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ disconnect

    private void onDisconnectClicked() {
        if (DownloadManager.get().isActive()) {
            new AlertDialog.Builder(this)
                    .setTitle("正在传输照片")
                    .setMessage("现在断开连接会取消正在进行的传输。已经传完的部分会保留，下次可以继续。")
                    .setPositiveButton("断开连接", (d, w) -> {
                        DownloadManager.get().cancel();
                        doDisconnectToHome(null);
                    })
                    .setNegativeButton("继续传输", null)
                    .show();
            return;
        }
        doDisconnectToHome(null);
    }

    private void doDisconnectToHome(String error) {
        final FujiClient c = SessionHolder.client;
        SessionHolder.client = null;
        GalleryRepo repo = SessionHolder.repo;
        SessionHolder.repo = null;
        if (repo != null) {
            repo.setListener(null);
            repo.setPaused(true);
            repo.close();
        }
        invalidateFlow();
        autoWifiAttempted = null;
        showingGallery = false;
        homeView = null;
        galleryView = null;
        if (bleCtl != null) bleCtl.close();
        buildHome(error != null ? error : null);
        refreshHomeHero();
        if (error == null) toast("已断开与相机的连接");
        DownloadManager.get().reset();
        io.execute(() -> {
            if (c != null) c.abortAndClose();
            if (SessionHolder.wifi != null) SessionHolder.wifi.release();
        });
    }

    private void tearDownAfterLostConnection() {
        final FujiClient c = SessionHolder.client;
        SessionHolder.client = null;
        GalleryRepo repo = SessionHolder.repo;
        SessionHolder.repo = null;
        if (repo != null) {
            repo.setListener(null);
            repo.setPaused(true);
            repo.close();
        }
        DownloadManager.get().reset();
        invalidateFlow();
        autoWifiAttempted = null;
        if (bleCtl != null) bleCtl.close();
        buildHome("与相机的连接已断开，请重新连接。");
        io.execute(() -> {
            if (c != null) c.abortAndClose();
            if (SessionHolder.wifi != null) SessionHolder.wifi.release();
        });
    }

    // ------------------------------------------------------------------ lifecycle

    private int liveStopPolls;
    private final Runnable liveStopCheck = new Runnable() {
        @Override
        public void run() {
            if (!showingGallery) return;
            FujiClient c = SessionHolder.client;
            if (c == null) {
                tearDownAfterLostConnection();
                return;
            }
            if (c.state() == FujiClient.State.LIVE) {
                if (++liveStopPolls > 50) { // live view teardown never finished: treat as disconnected
                    tearDownAfterLostConnection();
                    return;
                }
                main.postDelayed(this, 200);
                return;
            }
            syncGalleryAfterLive(c, SessionHolder.repo);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        DownloadManager.get().addListener(this);
        GalleryRepo repo = SessionHolder.repo;
        if (repo != null) repo.setListener(this);
        main.removeCallbacks(wifiWatch);
        if (!showingGallery) {
            main.postDelayed(wifiWatch, 500);
            return;
        }
        wasDownloading = DownloadManager.get().isActive();
        FujiClient c = SessionHolder.client;
        if (c == null) {
            tearDownAfterLostConnection();
            return;
        }
        if (c.state() == FujiClient.State.LIVE) {
            // LiveViewActivity asked the client to stop and finished before the camera answered; wait for it.
            liveStopPolls = 0;
            main.removeCallbacks(liveStopCheck);
            main.postDelayed(liveStopCheck, 150);
            return;
        }
        // Returning from PhotoViewerActivity (or any non-live resume): resume thumbnails IMMEDIATELY and never
        // issue a blocking refreshHandles() here (on dual-slot bodies that switches cards and stalls the grid).
        if (repo != null) {
            repo.setPaused(DownloadManager.get().isActive());
            paintCardFilterBar(c);
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        updateHeader();
        updateBars();
    }

    private void syncGalleryAfterLive(FujiClient c, GalleryRepo repo) {
        if (c.state() == FujiClient.State.CLOSED) {
            tearDownAfterLostConnection();
            return;
        }
        if (c.state() == FujiClient.State.GALLERY && repo != null && adapter != null) {
            io.execute(() -> {
                try {
                    c.refreshHandles();
                } catch (IOException ignored) {
                }
                final List<Long> fresh = c.handles();
                main.post(() -> {
                    if (!showingGallery || SessionHolder.client != c || adapter == null || repo != SessionHolder.repo) return;
                    if (!fresh.equals(new ArrayList<>(displayHandles))) {
                        displayHandles.clear();
                        displayHandles.addAll(fresh);
                        selected.retainAll(fresh);
                        repo.reset(fresh);
                        adapter.notifyDataSetChanged();
                        updateHeader();
                    }
                    paintCardFilterBar(c);
                    repo.setPaused(DownloadManager.get().isActive());
                    updateBars();
                    adapter.notifyDataSetChanged();
                });
            });
        }
    }

    @Override
    protected void onPause() {
        main.removeCallbacks(wifiWatch);
        DownloadManager.get().removeListener(this);
        GalleryRepo repo = SessionHolder.repo;
        if (repo != null) {
            repo.setListener(null);
            repo.setPaused(true);
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        DownloadManager.get().removeListener(this);
        GalleryRepo repo = SessionHolder.repo;
        if (repo != null) repo.setListener(null);
        if (isFinishing()) invalidateFlow();
        if (isFinishing() && bleCtl != null) bleCtl.close();
        if (isFinishing() && SessionHolder.client != null) {
            // leaving the app entirely: release the camera connection and the requested Wi-Fi network
            final FujiClient c = SessionHolder.client;
            SessionHolder.client = null;
            SessionHolder.repo = null;
            if (repo != null) {
                repo.setPaused(true);
                repo.close();
            }
            io.execute(() -> {
                c.abortAndClose();
                if (SessionHolder.wifi != null) SessionHolder.wifi.release();
            });
        } else if (isFinishing() && SessionHolder.wifi != null) {
            SessionHolder.wifi.release();
        }
        super.onDestroy();
    }

    /** Launches a real native Activity for photo preview so HarmonyOS / OEM system engines play open & back transitions. */
    private void openPhotoViewer(int position) {
        final FujiClient c = SessionHolder.client;
        if (c == null || c.state() != FujiClient.State.GALLERY || displayHandles.isEmpty()) return;
        long[] arr = new long[displayHandles.size()];
        for (int i = 0; i < arr.length; i++) arr[i] = displayHandles.get(i);
        Intent it = new Intent(this, PhotoViewerActivity.class);
        it.putExtra("handles", arr);
        it.putExtra("pos", position);
        startActivity(it); // native Activity start, NO custom overridePendingTransition -> OEM native open animation
    }

    /** Returns to home WITHOUT disconnecting camera Wi-Fi / PTP session, via native TransitionManager fade. */
    private void backToHomeKeepConnection() {
        buildHome(null); // keeps SessionHolder.client, SessionHolder.repo and camera Wi-Fi intact
        refreshHomeHero();
        setStatus("", false);
    }

    private void handleAppBack() {
        if (busy() && !showingGallery) {
            cancelConnection();
            return;
        }
        if (showingGallery) {
            if (selecting) {
                selecting = false;
                selected.clear();
                if (adapter != null) adapter.notifyDataSetChanged();
                updateBars();
                return;
            }
            backToHomeKeepConnection(); // keep camera connected; ONLY "断开连接" disconnects
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onBackPressed() {
        handleAppBack();
    }

    // ------------------------------------------------------------------ adapter & tiles

    private final class GalleryAdapter extends BaseAdapter {
        @Override
        public int getCount() {
            return displayHandles.size();
        }

        @Override
        public Long getItem(int position) {
            return displayHandles.get(position);
        }

        @Override
        public long getItemId(int position) {
            return displayHandles.get(position);
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            PhotoTile tile = convertView instanceof PhotoTile ? (PhotoTile) convertView : new PhotoTile(MainActivity.this);
            tile.bind(displayHandles.get(position));
            return tile;
        }
    }

    private final class PhotoTile extends FrameLayout {
        private final ImageView image;
        private final TextView kind;
        private final View dim;
        private final CheckBadge badge;
        private final TextView savedBadge;
        private final TextView formatBadge;
        private final TextView slotBadge;
        private long handle;

        PhotoTile(Context ctx) {
            super(ctx);
            setBackground(Ui.bg(Ui.TILE, 9, ctx));
            setClickable(false);
            setFocusable(false);
            setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), Ui.dp(view.getContext(), 9));
                }
            });
            setClipToOutline(true);

            image = new ImageView(ctx);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            addView(image);

            kind = Ui.overline(ctx, "", Ui.FAINT);
            kind.setGravity(Gravity.CENTER);
            LayoutParams kp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            addView(kind, kp);

            dim = new View(ctx);
            dim.setBackgroundColor(0x45000000);
            dim.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
            addView(dim);

            slotBadge = Ui.text(ctx, "", 9.5f, Color.WHITE, Ui.MEDIUM);
            slotBadge.setBackground(Ui.bg(0x9E000000, 5, ctx));
            slotBadge.setPadding(Ui.dp(ctx, 5), Ui.dp(ctx, 2), Ui.dp(ctx, 5), Ui.dp(ctx, 2));
            LayoutParams sbp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
            sbp.setMargins(Ui.dp(ctx, 6), Ui.dp(ctx, 6), 0, 0);
            addView(slotBadge, sbp);
            slotBadge.setVisibility(GONE);

            badge = new CheckBadge(ctx);
            LayoutParams bp = new LayoutParams(Ui.dp(ctx, 24), Ui.dp(ctx, 24), Gravity.TOP | Gravity.END);
            bp.setMargins(0, Ui.dp(ctx, 7), Ui.dp(ctx, 7), 0);
            addView(badge, bp);

            savedBadge = Ui.text(ctx, "已保存", 10, 0xFF171B21, Ui.MEDIUM);
            savedBadge.setBackground(Ui.bg(Color.WHITE, 100, ctx));
            savedBadge.setPadding(Ui.dp(ctx, 7), Ui.dp(ctx, 3), Ui.dp(ctx, 7), Ui.dp(ctx, 3));
            LayoutParams sp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
            sp.setMargins(Ui.dp(ctx, 7), 0, 0, Ui.dp(ctx, 7));
            addView(savedBadge, sp);
            savedBadge.setVisibility(GONE);

            // Media format capsule pinned to bottom-right of every tile
            formatBadge = Ui.text(ctx, "", 9.5f, Color.WHITE, Ui.MEDIUM);
            formatBadge.setLetterSpacing(0.06f);
            formatBadge.setGravity(Gravity.CENTER);
            formatBadge.setBackground(Ui.bg(0xA8000000, 5, ctx));
            formatBadge.setPadding(Ui.dp(ctx, 5), Ui.dp(ctx, 2), Ui.dp(ctx, 5), Ui.dp(ctx, 2));
            LayoutParams fp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
            fp.setMargins(0, 0, Ui.dp(ctx, 6), Ui.dp(ctx, 6));
            addView(formatBadge, fp);
            formatBadge.setVisibility(GONE);
        }

        void bind(long h) {
            this.handle = h;
            GalleryRepo repo = SessionHolder.repo;
            ObjectInfo info = repo == null ? null : repo.info(handle);
            Bitmap bmp = repo == null ? null : repo.thumb(handle);
            boolean sel = selected.contains(handle);
            if (bmp != null) {
                image.setImageBitmap(bmp);
                image.setVisibility(VISIBLE);
                kind.setVisibility(GONE);
            } else {
                image.setImageDrawable(null);
                image.setVisibility(GONE);
                kind.setVisibility(VISIBLE);
                kind.setText(info != null ? info.kindLabel() : "");
            }
            dim.setVisibility(sel ? VISIBLE : GONE);
            badge.setVisibility(selecting ? VISIBLE : GONE);
            badge.setChecked(sel);
            setSelected(sel);
            setContentDescription((info == null ? "照片" : info.filename) +
                    (selecting ? (sel ? "，已选" : "，未选") : ""));
            boolean saved = info != null && DownloadManager.get().isSaved(info.filename);
            savedBadge.setVisibility(saved ? VISIBLE : GONE);

            FujiClient c = SessionHolder.client;
            boolean showSlot = c != null && c.slotCount() == 2 && c.cardFilter() == 0;
            slotBadge.setText(showSlot ? "卡" + c.slotOfHandle(h) : "");
            slotBadge.setVisibility(showSlot ? VISIBLE : GONE);

            String fmt = info != null ? info.kindLabel() : "";
            formatBadge.setText(fmt);
            formatBadge.setVisibility(fmt.isEmpty() ? GONE : VISIBLE);
            if (repo != null) repo.request(handle);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = MeasureSpec.getSize(widthMeasureSpec);
            if (w == 0) w = getResources().getDisplayMetrics().widthPixels / 3;
            int exact = MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY);
            super.onMeasure(exact, exact);
        }
    }

    /** Small filled dot used for the connected indicator. */
    private static final class DotView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        DotView(Context c, int color) {
            super(c);
            paint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float r = Math.min(getWidth(), getHeight()) / 2f;
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, r, paint);
        }
    }

    /** Contrast over both dark and light photographs, independent of the system theme. */
    private static final class CheckBadge extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private boolean checked;

        CheckBadge(Context c) {
            super(c);
            fill.setColor(Color.WHITE);
            stroke.setColor(Color.WHITE);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(Ui.dp(c, 2.2f));
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
        }

        void setChecked(boolean b) {
            if (checked != b) {
                checked = b;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float r = Math.min(w, h) / 2f;
            fill.setColor(checked ? 0xFF1570E6 : 0x48000000);
            canvas.drawCircle(w / 2f, h / 2f, r, fill);
            stroke.setStrokeWidth(Ui.dp(getContext(), 1.6f));
            canvas.drawCircle(w / 2f, h / 2f, r - stroke.getStrokeWidth() / 2, stroke);
            if (checked) {
                stroke.setStrokeWidth(Ui.dp(getContext(), 2.2f));
                path.reset();
                path.moveTo(w * 0.29f, h * 0.52f);
                path.lineTo(w * 0.44f, h * 0.67f);
                path.lineTo(w * 0.72f, h * 0.36f);
                canvas.drawPath(path, stroke);
            }
        }
    }

    /** Thin horizontal progress line on the dark progress panel. */
    private static final class ProgressLineView extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float progress;
        private float targetP;

        ProgressLineView(Context c) {
            super(c);
            track.setColor(0xFF3A3A3A);
            bar.setColor(0xFF75E3BE);
        }

        void setProgress(float p) {
            targetP = Math.max(0f, Math.min(1f, p));
            if (targetP == 0f || !ValueAnimator.areAnimatorsEnabled()) progress = targetP;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float h = getHeight();
            float r = h / 2f;
            if (Math.abs(targetP - progress) > 0.0015f) {
                progress += (targetP - progress) * 0.28f;
                postInvalidateOnAnimation();
            } else {
                progress = targetP;
            }
            canvas.drawRoundRect(0, 0, getWidth(), h, r, r, track);
            if (progress > 0f) {
                float w = Math.max(h, getWidth() * progress);
                canvas.drawRoundRect(0, 0, w, h, r, r, bar);
            }
        }
    }
}
