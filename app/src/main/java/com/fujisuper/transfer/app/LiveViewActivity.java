package com.fujisuper.transfer.app;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.fujisuper.transfer.core.FujiClient;

import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Full-screen wireless monitor: decodes the camera's live view JPEG stream and offers a remote shutter. */
public final class LiveViewActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final AtomicReference<byte[]> pendingFrame = new AtomicReference<>();
    private final AtomicBoolean decodingNow = new AtomicBoolean(false);

    private FujiClient client;
    private ImageView frameView;
    private View flashView;
    private TextView hud;
    private TextView stateText;
    private TextView retryBtn;
    private ImageView previewThumb;
    private LinearLayout bottomBar;
    private TouchShutter shutter;
    private TextView shutterHint;

    private boolean leaving;
    private boolean finished;
    private boolean liveReady;
    private boolean capturing;
    private volatile String stateMessage;

    private long lastFrameAt;
    private int frameWidth;
    private int frameHeight;
    private int framesSinceTick;
    private long lastTickAt;
    private int fps;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SessionHolder.init(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        client = SessionHolder.client;
        setContentView(buildUi());
        enterImmersive();
        if (client == null) {
            showError("与相机的连接已断开，请回到相册重新连接");
            return;
        }
        startLive();
        main.postDelayed(ticker, 500);
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private View buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.LIVE_BG);

        frameView = new ImageView(this);
        frameView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        frameView.setBackgroundColor(Color.BLACK);
        root.addView(frameView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        flashView = new View(this);
        flashView.setBackgroundColor(Color.WHITE);
        flashView.setAlpha(0f);
        root.addView(flashView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // top bar
        LinearLayout top = Ui.row(this);
        top.setPadding(dp(22), dp(18), dp(16), 0);
        View dot = new PaintedDot(this, Color.parseColor("#39D98A"));
        top.addView(dot, new LinearLayout.LayoutParams(dp(7), dp(7)));
        TextView live = Ui.text(this, "实时图传", 12, Color.WHITE, Ui.MEDIUM);
        live.setLetterSpacing(0.2f);
        top.addView(live, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, dp(9), 0, 0, 0));
        hud = Ui.text(this, "", 12, 0xB3FFFFFF, Ui.REGULAR);
        hud.setSingleLine(true);
        hud.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(hud, Ui.lpMargins(0, ViewGroup.LayoutParams.WRAP_CONTENT, dp(12), 0, 0, 0));
        ((LinearLayout.LayoutParams) hud.getLayoutParams()).weight = 1f;
        TextView close = Ui.textButton(this, "关闭", 14, Color.WHITE, Ui.MEDIUM);
        close.setPadding(dp(14), dp(8), dp(4), dp(8));
        close.setOnClickListener(v -> leave());
        top.addView(close);
        root.addView(top, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // center status / error
        stateText = Ui.text(this, "", 14, Color.WHITE, Ui.MEDIUM);
        stateText.setGravity(Gravity.CENTER);
        stateText.setLineSpacing(dp(3), 1f);
        stateText.setPadding(dp(20), dp(11), dp(20), dp(11));
        stateText.setBackground(Ui.bg(0xB31C1C1E, 22, this));
        stateText.setVisibility(View.GONE);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        sp.leftMargin = dp(28);
        sp.rightMargin = dp(28);
        root.addView(stateText, sp);

        retryBtn = Ui.text(this, "重试", 14, Color.WHITE, Ui.MEDIUM);
        retryBtn.setGravity(Gravity.CENTER);
        retryBtn.setPadding(dp(26), dp(10), dp(26), dp(10));
        retryBtn.setBackground(Ui.ripple(Ui.bgStroke(0x33000000, 0x99FFFFFF, 1f, 100, this), 0x44FFFFFF));
        retryBtn.setVisibility(View.GONE);
        FrameLayout.LayoutParams rp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        rp.topMargin = dp(110);
        retryBtn.setOnClickListener(v -> retryLive());
        root.addView(retryBtn, rp);

        // preview thumbnail after a shot (bottom-left)
        previewThumb = new ImageView(this);
        previewThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        previewThumb.setBackground(Ui.bgStroke(0x33FFFFFF, 0x80FFFFFF, 1.5f, 14, this));
        previewThumb.setClipToOutline(true);
        previewThumb.setVisibility(View.GONE);
        FrameLayout.LayoutParams pp = new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM | Gravity.START);
        pp.leftMargin = dp(24);
        pp.bottomMargin = dp(34);
        root.addView(previewThumb, pp);

        // bottom controls
        bottomBar = Ui.column(this);
        bottomBar.setGravity(Gravity.CENTER_HORIZONTAL);
        bottomBar.setPadding(0, 0, 0, dp(26));
        shutter = new TouchShutter(this);
        shutter.setOnClickListener(v -> onShutter());
        bottomBar.addView(shutter, new LinearLayout.LayoutParams(dp(74), dp(74)));
        shutterHint = Ui.text(this, "轻触拍照", 11, 0x99FFFFFF, Ui.MEDIUM);
        shutterHint.setLetterSpacing(0.22f);
        bottomBar.addView(shutterHint, Ui.lpMargins(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 0, dp(12), 0, 0));
        root.addView(bottomBar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int topInset;
            int bottomInset;
            if (Build.VERSION.SDK_INT >= 30) {
                topInset = insets.getInsets(WindowInsets.Type.displayCutout() | WindowInsets.Type.systemBars()).top;
                bottomInset = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()).bottom;
            } else {
                topInset = insets.getSystemWindowInsetTop();
                bottomInset = insets.getSystemWindowInsetBottom();
            }
            top.setPadding(dp(22), dp(18) + topInset, dp(16), 0);
            bottomBar.setPadding(0, 0, 0, dp(26) + bottomInset);
            FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) previewThumb.getLayoutParams();
            p.bottomMargin = dp(34) + bottomInset;
            previewThumb.setLayoutParams(p);
            return insets;
        });
        return root;
    }

    private void enterImmersive() {
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) enterImmersive();
    }

    // ------------------------------------------------------------------ live view lifecycle

    private void startLive() {
        if (client == null) return;
        showState("正在启动实时画面…");
        liveReady = false;
        shutter.setEnabled(false);
        shutterHint.setText("轻触拍照");
        new Thread(() -> {
            try {
                if (client.state() == FujiClient.State.CLOSED) {
                    client.ensureGallery(message -> main.post(() -> showState(message)));
                }
                if (client.state() != FujiClient.State.GALLERY) {
                    throw new IOException("相机当前不在相册模式，请退出后重试");
                }
                client.startLiveView(new FujiClient.LiveListener() {
                    @Override
                    public void onFrame(byte[] jpeg) {
                        submitFrame(jpeg);
                    }

                    @Override
                    public void onState(String message) {
                        main.post(() -> {
                            if (liveReady) {
                                if (message != null && !message.isEmpty()) showState(message);
                            }
                        });
                    }

                    @Override
                    public void onReconnecting(String reason) {
                        main.post(() -> showState("画面中断，正在重新连接…"));
                    }
                });
                main.post(this::onLiveStarted);
            } catch (IOException e) {
                main.post(() -> showError(friendly(e)));
            }
        }, "fuji-live-start").start();
    }

    private void retryLive() {
        if (leaving) return;
        retryBtn.setVisibility(View.GONE);
        startLive();
    }

    private void onLiveStarted() {
        if (leaving || isFinishing()) return;
        liveReady = true;
        lastFrameAt = 0;
        lastTickAt = SystemClock.uptimeMillis();
        framesSinceTick = 0;
        stateMessage = null;
        stateText.setVisibility(View.GONE);
        retryBtn.setVisibility(View.GONE);
        shutter.setEnabled(true);
        updateHud();
    }

    private void showState(String message) {
        stateMessage = message;
        if (message == null || message.isEmpty()) {
            stateText.setVisibility(View.GONE);
        } else {
            stateText.setText(message);
            stateText.setVisibility(View.VISIBLE);
        }
    }

    private String friendly(IOException e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? "无法打开实时画面，请重试" : m;
    }

    private void showError(String message) {
        liveReady = false;
        showState(message);
        retryBtn.setVisibility(client != null && !leaving ? View.VISIBLE : View.GONE);
        shutter.setEnabled(false);
    }

    // ------------------------------------------------------------------ frames

    private void submitFrame(byte[] jpeg) {
        pendingFrame.set(jpeg);
        if (decodingNow.compareAndSet(false, true)) {
            try {
                decoder.execute(this::drainFrames);
            } catch (RuntimeException e) {
                decodingNow.set(false);
            }
        }
    }

    private void drainFrames() {
        try {
            while (!leaving && !isFinishing()) {
                byte[] jpeg = pendingFrame.getAndSet(null);
                if (jpeg == null) {
                    decodingNow.set(false);
                    if (pendingFrame.get() != null && decodingNow.compareAndSet(false, true)) continue;
                    return;
                }
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap bmp;
                try {
                    bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
                } catch (OutOfMemoryError | RuntimeException e) {
                    bmp = null;
                }
                if (bmp != null) {
                    final Bitmap shown = bmp;
                    frameWidth = bmp.getWidth();
                    frameHeight = bmp.getHeight();
                    lastFrameAt = SystemClock.uptimeMillis();
                    framesSinceTick++;
                    main.post(() -> {
                        if (leaving || isFinishing()) return;
                        frameView.setImageBitmap(shown);
                        if (liveReady && stateText.getVisibility() == View.VISIBLE && stateMessage != null) {
                            // frames are flowing again: clear reconnect / waiting notices
                            stateMessage = null;
                            stateText.setVisibility(View.GONE);
                        }
                    });
                }
            }
        } catch (RuntimeException ignored) {
            decodingNow.set(false);
        }
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (leaving || isFinishing()) return;
            long now = SystemClock.uptimeMillis();
            long dt = now - lastTickAt;
            if (dt >= 500) {
                fps = (int) Math.round(framesSinceTick * 1000.0 / Math.max(1, dt));
                framesSinceTick = 0;
                lastTickAt = now;
                updateHud();
            }
            if (liveReady && lastFrameAt > 0 && now - lastFrameAt > 2600
                    && (stateText.getVisibility() != View.VISIBLE)) {
                showState("画面中断，正在重新连接…");
            }
            main.postDelayed(this, 250);
        }
    };

    private void updateHud() {
        String name = client == null || client.cameraName().isEmpty() ? "相机" : client.cameraName();
        if (frameWidth > 0 && frameHeight > 0) {
            hud.setText(String.format(Locale.ROOT, "%s · %d×%d · %d fps", name, frameWidth, frameHeight, fps));
        } else {
            hud.setText(name);
        }
    }

    // ------------------------------------------------------------------ shutter

    private void onShutter() {
        if (client == null || !liveReady || capturing) return;
        capturing = true;
        shutterHint.setText("正在拍摄…");
        Toast.makeText(this, "正在拍摄…", Toast.LENGTH_SHORT).show();
        client.capture((ok, message, preview) -> main.post(() -> {
            capturing = false;
            shutterHint.setText("轻触拍照");
            if (leaving || isFinishing()) return;
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            if (ok) flash();
            if (preview != null && preview.length > 0) {
                Bitmap b = Ui.decode(preview, 400);
                if (b != null) {
                    previewThumb.setImageBitmap(b);
                    previewThumb.setVisibility(View.VISIBLE);
                }
            }
        }));
    }

    private void flash() {
        flashView.animate().cancel();
        flashView.setAlpha(0.55f);
        flashView.animate().alpha(0f).setDuration(280).start();
    }

    // ------------------------------------------------------------------ leaving

    private void leave() {
        if (leaving) return;
        leaving = true;
        showState("正在返回相册…");
        retryBtn.setVisibility(View.GONE);
        shutter.setEnabled(false);
        // hard stop: never keep the user waiting on a camera that stopped answering
        main.postDelayed(() -> {
            if (!isFinishing()) {
                finished = true;
                finish();
            }
        }, 7000);
        new Thread(() -> {
            try {
                if (client != null && client.state() == FujiClient.State.LIVE) {
                    client.stopLiveView();
                }
            } catch (RuntimeException ignored) {
            }
            main.post(() -> {
                if (!isFinishing()) {
                    finished = true;
                    finish();
                }
            });
        }, "fuji-live-stop").start();
    }

    @Override
    public void onBackPressed() {
        leave();
    }

    @Override
    protected void onDestroy() {
        pendingFrame.set(null);
        decoder.shutdownNow();
        main.removeCallbacksAndMessages(null);
        if (!leaving && client != null && client.state() == FujiClient.State.LIVE) {
            leaving = true;
            new Thread(() -> {
                try {
                    client.stopLiveView();
                } catch (RuntimeException ignored) {
                }
            }, "fuji-live-stop-bg").start();
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ small custom views

    private static final class PaintedDot extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        PaintedDot(android.content.Context c, int color) {
            super(c);
            paint.setColor(color);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawCircle(getWidth() / 2f, getHeight() / 2f, Math.min(getWidth(), getHeight()) / 2f, paint);
        }
    }

    /** Camera-style shutter: white ring with a white inner disc, gentle press feedback. */
    private static final class TouchShutter extends View {
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private boolean pressed;
        private boolean enabled = true;

        TouchShutter(android.content.Context c) {
            super(c);
            density = c.getResources().getDisplayMetrics().density;
            ring.setColor(Color.WHITE);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(2.6f * density);
            disc.setColor(Color.WHITE);
            setClickable(true);
            setFocusable(true);
        }

        @Override
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
            setAlpha(enabled ? 1f : 0.35f);
            super.setEnabled(enabled);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!enabled) return false;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressed = true;
                    animate().scaleX(0.93f).scaleY(0.93f).setDuration(90).start();
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                    pressed = false;
                    animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                    invalidate();
                    performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    pressed = false;
                    animate().scaleX(1f).scaleY(1f).setDuration(120).start();
                    invalidate();
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float outer = Math.min(cx, cy) - ring.getStrokeWidth() / 2f - density;
            canvas.drawCircle(cx, cy, outer, ring);
            float inner = outer - 7.5f * density;
            canvas.drawCircle(cx, cy, pressed ? inner * 0.9f : inner, disc);
        }
    }
}
