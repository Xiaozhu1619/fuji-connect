package com.fujisuper.transfer.app;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.fujisuper.transfer.R;
import com.fujisuper.transfer.core.FujiClient;
import com.fujisuper.transfer.core.ObjectInfo;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Full-screen immersive photo preview (Apple Photos style).
 * - Tap thumbnail opens here; left/right swipe switches photos; tap image toggles top bar.
 * - Reads full JPEG into app-private cache via existing FujiClient.download (never writes MediaStore directly).
 * - RAW / video items show thumbnail preview with a one-tap save-original button.
 * Pure viewer UI; does not modify connection or transfer business logic.
 */
public final class PhotoViewerView extends FrameLayout {
    public interface Callback {
        void onRequestCloseViewer();
        void onSaveOriginal(long handle);
    }

    private final FujiClient client;
    private final GalleryRepo repo;
    private final List<Long> handles;
    private final Callback cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final LruCache<Long, Bitmap> memCache = new LruCache<Long, Bitmap>(4) {
        @Override protected int sizeOf(Long k, Bitmap v) { return 1; }
    };
    private final File cacheDir;

    private final FrameLayout stage;
    private final ImageView image;
    private final TextView infoText;
    private final TextView countText;
    private final LinearLayout loadingBox;
    private final ProgressRing loadingRing;
    private final TextView loadingText;
    private final LinearLayout topBar;
    private final TextView bottomHint;

    private int pos;
    private volatile long gen;
    private volatile boolean closed;
    private boolean chromeVisible = true;
    private boolean errorRetry;
    private float downX, downY, dragDx;

    public PhotoViewerView(Context c, FujiClient client, GalleryRepo repo, List<Long> list, int startPos, Callback cb) {
        super(c);
        this.client = client;
        this.repo = repo;
        this.handles = new ArrayList<>(list);
        this.pos = Math.max(0, Math.min(startPos, this.handles.size() - 1));
        this.cb = cb;
        this.cacheDir = new File(c.getCacheDir(), "viewer");
        if (!cacheDir.isDirectory()) cacheDir.mkdirs();

        setBackgroundColor(Color.parseColor("#08080A"));
        setClickable(true);
        setFocusable(true);

        // Photo stage
        stage = new FrameLayout(c);
        image = new ImageView(c);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        stage.addView(image, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        addView(stage, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // Center loading ring + status
        loadingBox = Ui.column(c);
        loadingBox.setGravity(Gravity.CENTER_HORIZONTAL);
        loadingRing = new ProgressRing(c);
        loadingBox.addView(loadingRing, new LinearLayout.LayoutParams(dp(34), dp(34)));
        loadingText = Ui.text(c, "正在加载…", 12.5f, Color.parseColor("#B8BAC2"), Ui.MEDIUM);
        loadingText.setGravity(Gravity.CENTER);
        loadingBox.addView(loadingText, Ui.lpMargins(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, dp(14), 0, 0));
        addView(loadingBox, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Top floating capsule bar
        topBar = Ui.row(c);
        topBar.setBackground(bgRound(0xCC1C1D22, 28));
        topBar.setPadding(dp(8), dp(6), dp(14), dp(6));

        ImageView back = new ImageView(c);
        back.setImageResource(R.drawable.ui_ic_back);
        back.setColorFilter(Color.WHITE);
        back.setPadding(dp(10), dp(10), dp(10), dp(10));
        back.setBackground(bgRippleCircle());
        back.setOnClickListener(v -> cb.onRequestCloseViewer());
        topBar.addView(back, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout midCol = Ui.column(c);
        midCol.setGravity(Gravity.CENTER);
        countText = Ui.text(c, "", 14, Color.WHITE, Ui.MEDIUM);
        countText.setGravity(Gravity.CENTER);
        midCol.addView(countText);
        infoText = Ui.text(c, "", 11, Color.parseColor("#B0B2BA"), Ui.REGULAR);
        infoText.setGravity(Gravity.CENTER);
        midCol.addView(infoText, Ui.lpMargins(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 0, dp(3), 0, 0));
        topBar.addView(midCol, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        ImageView dl = new ImageView(c);
        dl.setImageResource(R.drawable.ui_ic_download);
        dl.setColorFilter(Color.WHITE);
        dl.setPadding(dp(10), dp(10), dp(10), dp(10));
        dl.setBackground(bgRippleCircle());
        dl.setContentDescription("保存原图");
        dl.setOnClickListener(v -> saveCurrent());
        topBar.addView(dl, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LayoutParams tbLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP);
        tbLp.leftMargin = dp(14); tbLp.rightMargin = dp(14); tbLp.topMargin = dp(12);
        addView(topBar, tbLp);

        // Bottom hint pill
        bottomHint = Ui.text(c, "左右滑动切换 · 点按隐藏工具栏", 11.5f, Color.parseColor("#D0D2D8"), Ui.MEDIUM);
        bottomHint.setGravity(Gravity.CENTER);
        bottomHint.setPadding(dp(16), dp(9), dp(16), dp(9));
        bottomHint.setBackground(bgRound(0x991C1D22, 20));
        LayoutParams bhLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bhLp.bottomMargin = dp(20);
        addView(bottomHint, bhLp);

        setupGestures();
        showCurrent(false);
    }

    private int dp(float v) { return Ui.dp(getContext(), v); }

    private GradientDrawable bgRound(int color, float r) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(r));
        return g;
    }

    private android.graphics.drawable.Drawable bgRippleCircle() {
        return Ui.ripple(bgRound(Color.TRANSPARENT, 50), 0x33FFFFFF);
    }

    private void setupGestures() {
        final GestureDetector gd = new GestureDetector(getContext(), new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { downX = e.getX(); downY = e.getY(); dragDx = 0; return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (errorRetry) { errorRetry = false; showCurrent(true); }
                else toggleChrome();
                return true;
            }
            @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                return false;
            }
        });

        setOnTouchListener((v, ev) -> {
            if (closed) return true; // block touch pass-through while close animation is running
            gd.onTouchEvent(ev);
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = ev.getX(); downY = ev.getY(); dragDx = 0;
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                // Left-edge swipe-right fallback returns to thumbnail grid
                if (downX < dp(32) && dx > dp(80) && Math.abs(dy) < Math.abs(dx) * 0.8f) {
                    dragDx = 0;
                    cb.onRequestCloseViewer();
                    return true;
                }
                if (Math.abs(dx) > dp(10) && Math.abs(dx) > Math.abs(dy)) {
                    dragDx = dx;
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                if (Math.abs(dragDx) > dp(56)) {
                    if (dragDx < 0 && pos < handles.size() - 1) { goTo(pos + 1, 1); return true; }
                    if (dragDx > 0 && pos > 0) { goTo(pos - 1, -1); return true; }
                }
                dragDx = 0;
            }
            return true;
        });
    }

    private void toggleChrome() {
        chromeVisible = !chromeVisible;
        topBar.animate().alpha(chromeVisible ? 1f : 0f).setDuration(220).start();
        bottomHint.animate().alpha(chromeVisible ? 1f : 0f).setDuration(220).start();
        topBar.setVisibility(View.VISIBLE);
        bottomHint.setVisibility(View.VISIBLE);
    }

    private void goTo(int newPos, int dir) {
        if (newPos < 0 || newPos >= handles.size()) return;
        pos = newPos;
        image.animate().cancel();
        image.animate().alpha(0f).setDuration(110).withEndAction(() -> {
            if (closed || pos != newPos) return;
            stage.setTranslationX(0f);
            showCurrent(true);
        }).start();
    }

    private void showCurrent(boolean animateIn) {
        final long myGen = ++gen;
        errorRetry = false;
        bottomHint.setText("左右滑动切换 · 点按隐藏工具栏");
        final long handle = handles.get(pos);
        countText.setText((pos + 1) + " / " + handles.size());
        image.setTranslationX(0f);
        stage.setTranslationX(0f);

        // Thumbnail placeholder underneath for instant visual feedback
        Bitmap thumb = repo != null ? repo.thumb(handle) : null;
        if (thumb != null && !thumb.isRecycled()) image.setImageBitmap(thumb);
        else image.setImageDrawable(null);
        image.setAlpha(thumb != null ? 0.55f : 0f);
        infoText.setText("正在读取文件信息…");
        loadingText.setText("正在加载…");
        loadingBox.setVisibility(View.VISIBLE);
        loadingRing.setActive(true);

        io.execute(() -> {
            if (closed || gen != myGen) return;
            ObjectInfo info = repo != null ? repo.info(handle) : null;
            // Disk thumbnails only know a display name. Never use that placeholder (or a made-up
            // filename) as a transfer identity: relocation compares the capture date as well.
            if (!DownloadManager.get().isActive() && (info == null || info.isJpeg() || info.captureDate.isEmpty())) {
                try {
                    info = client.objectInfo(handle, () -> closed || gen != myGen || DownloadManager.get().isActive());
                } catch (IOException e) {
                    if (closed || gen != myGen) return;
                    info = null;
                    DiagLog.add("VIEW", "metadata h=" + handle + " " + e.getClass().getSimpleName());
                }
            }
            if (closed || gen != myGen) return;
            final ObjectInfo fi = info;
            final String label = info != null ? ((client.slotCount() == 2 ? "卡" + client.slotOfHandle(handle) + " · " : "")
                    + info.kindLabel()) : "照片";
            main.post(() -> { if (!closed && gen == myGen) infoText.setText(label); });

            // Non-JPEG (RAW / video) or cache-disabled download conflict: show thumbnail preview cleanly
            if (fi == null || !fi.isJpeg() || DownloadManager.get().isActive()) {
                byte[] thumbBytes = null;
                if (thumb == null && fi != null && !DownloadManager.get().isActive()) {
                    try { thumbBytes = client.thumbnail(handle); } catch (Exception ignored) {}
                }
                final Bitmap tb = thumb != null ? thumb : (thumbBytes != null ? Ui.decode(thumbBytes, 1080) : null);
                main.post(() -> {
                    if (closed || gen != myGen) return;
                    if (tb != null) {
                        image.setImageBitmap(tb);
                        image.animate().alpha(1f).setDuration(240).start();
                    }
                    loadingBox.setVisibility(View.GONE);
                    loadingRing.setActive(false);
                    if (DownloadManager.get().isActive()) {
                        bottomHint.setText("正在传输其他照片，暂显示缩略图");
                    } else if (fi == null) {
                        errorRetry = true;
                        bottomHint.setText("读取失败，点按屏幕重试");
                    } else {
                        bottomHint.setText(fi.isMovie() ? "视频文件 · 右上角可保存原视频"
                                : fi.kindLabel() + " 文件 · 显示预览图，右上角可保存原文件");
                    }
                });
                return;
            }

            String key = "h_" + handle + "_" + fi.size + "_" + Integer.toHexString(
                    java.util.Objects.hash(fi.filename, fi.captureDate, client.cameraName()));
            File target = new File(cacheDir, key + ".jpg");
            File part = new File(cacheDir, key + ".part");
            try {
                if (!target.isFile() || target.length() != fi.size || fi.size <= 0) {
                    client.download(fi, part, new FujiClient.DownloadListener() {
                        @Override public void onProgress(long done, long total) {
                            if (closed || gen != myGen || total <= 0) return;
                            final int pct = (int) Math.min(100, done * 100 / total);
                            main.post(() -> {
                                if (!closed && gen == myGen) loadingText.setText("正在加载原图 " + pct + "%");
                            });
                        }
                        @Override public boolean isCancelled() {
                            return closed || gen != myGen || DownloadManager.get().isActive();
                        }
                    });
                    if (closed || gen != myGen) return;
                    if (target.exists()) target.delete();
                    if (!part.renameTo(target)) {
                        // fallback if rename fails on some fs
                        if (part.isFile() && part.length() > 0) target = part;
                    }
                }
                final File fShow = target;
                final Bitmap bmp = decodeFileBitmap(fShow, 2048);
                main.post(() -> {
                    if (closed || gen != myGen) return;
                    loadingBox.setVisibility(View.GONE);
                    loadingRing.setActive(false);
                    bottomHint.setText("左右滑动切换 · 点按隐藏工具栏");
                    if (bmp != null) {
                        image.setImageBitmap(bmp);
                        image.animate().alpha(1f).setDuration(240).start();
                        memCache.put(mhLong(handles, pos), bmp);
                    } else {
                        loadingText.setText("照片解码失败，请重试");
                        loadingBox.setVisibility(View.VISIBLE);
                    }
                });
            } catch (FujiClient.CancelledException ce) {
                main.post(() -> {
                    if (closed || gen != myGen) return;
                    image.setAlpha(1f);
                    loadingRing.setActive(false);
                    loadingBox.setVisibility(View.GONE);
                    bottomHint.setText("正在传输照片，暂显示缩略图");
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (closed || gen != myGen) return;
                    errorRetry = true;
                    loadingRing.setActive(false);
                    loadingText.setText("原图加载失败 · 点按屏幕重试");
                    loadingBox.setVisibility(View.VISIBLE);
                    bottomHint.setText("点按屏幕可重试加载原图");
                });
            } finally {
                // paused state is owned by MainActivity.onPause/onResume while viewer Activity is foreground.
            }
        });
    }

    private static long mhLong(List<Long> l, int i) { return l.get(i); }

    private void saveCurrent() {
        long h = handles.get(pos);
        cb.onSaveOriginal(h);
    }

    public void retry() {
        showCurrent(true);
    }

    public void close() {
        prepareCloseAnimation();
    }

    /** Stops loading but keeps the currently visible image on screen for the reverse reveal animation. */
    public void prepareCloseAnimation() {
        if (closed) return;
        closed = true;
        gen++;
        loadingRing.setActive(false);
        if (repo != null) repo.setPaused(DownloadManager.get().isActive());
        io.shutdownNow();
    }

    public FrameLayout getStageView() { return stage; }
    public long getCurrentHandle() { return handles.isEmpty() ? 0L : handles.get(Math.min(pos, handles.size() - 1)); }

    private static Bitmap decodeFileBitmap(File f, int maxSide) {
        try {
            BitmapFactory.Options b = new BitmapFactory.Options();
            b.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), b);
            if (b.outWidth <= 0 || b.outHeight <= 0) return null;
            int sample = 1;
            int big = Math.max(b.outWidth, b.outHeight);
            while (big / (sample * 2) >= maxSide) sample *= 2;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (OutOfMemoryError | RuntimeException e) {
            return null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        prepareCloseAnimation();
        super.onDetachedFromWindow();
    }

    /** Minimal white indeterminate ring for dark viewer background. */
    private static final class ProgressRing extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rf = new RectF();
        private ValueAnimator anim;
        private float phase;
        private boolean active;

        ProgressRing(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(Ui.dp(c, 3f));
            p.setColor(Color.WHITE);
        }

        void setActive(boolean a) {
            active = a;
            if (a) {
                if (anim == null) {
                    anim = ValueAnimator.ofFloat(0f, 1f);
                    anim.setDuration(1200);
                    anim.setRepeatCount(ValueAnimator.INFINITE);
                    anim.setInterpolator(new LinearInterpolator());
                    anim.addUpdateListener(x -> { phase = (float) x.getAnimatedValue(); invalidate(); });
                    anim.start();
                }
            } else if (anim != null) { anim.cancel(); anim = null; }
            setVisibility(a ? VISIBLE : GONE);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float r = Math.min(w, h) / 2f - p.getStrokeWidth();
            rf.set(w/2 - r, h/2 - r, w/2 + r, h/2 + r);
            c.drawArc(rf, -90f + phase * 360f, 120f, false, p);
        }
    }
}
