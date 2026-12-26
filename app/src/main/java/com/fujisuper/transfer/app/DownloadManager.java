package com.fujisuper.transfer.app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

import com.fujisuper.transfer.core.FujiClient;
import com.fujisuper.transfer.core.ObjectInfo;
import com.fujisuper.transfer.core.PtpResponseException;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Sequential photo download queue. Each file is fetched into a resumable .part file in the app cache and then
 * published into the system gallery through MediaStore. Runs while TransferService keeps the process alive.
 */
public final class DownloadManager {
    public interface Listener {
        void onDownloadChanged();
    }

    public static final class State {
        public boolean active;
        public boolean cancelling;
        public boolean finished;
        public boolean cancelled;
        public int total;
        public int done;
        public int succeeded;
        public String currentName = "";
        public String phase = "";
        public long bytes;
        public long totalBytes;
        public String error;

        public float fraction() {
            float current = totalBytes > 0 ? Math.min(1f, (float) bytes / totalBytes) : 0f;
            return total > 0 ? Math.min(1f, (done + current) / total) : 0f;
        }
    }

    private static final DownloadManager INSTANCE = new DownloadManager();

    public static DownloadManager get() {
        return INSTANCE;
    }

    private final CopyOnWriteArrayList<Listener> listeners = new CopyOnWriteArrayList<>();
    private final State state = new State();
    private final Object lock = new Object();
    private final Set<String> saved = Collections.synchronizedSet(new HashSet<String>());
    private Context appCtx;
    private SharedPreferences prefs;
    private volatile boolean cancelRequested;
    private Thread worker;
    private long lastNotify;

    public synchronized void init(Context ctx) {
        if (appCtx != null) return;
        appCtx = ctx.getApplicationContext();
        prefs = appCtx.getSharedPreferences("downloads", Context.MODE_PRIVATE);
        Set<String> old = prefs.getStringSet("saved_names", null);
        if (old != null) saved.addAll(old);
    }

    public boolean isSaved(String filename) {
        return filename != null && saved.contains(filename);
    }

    public void addListener(Listener l) {
        if (l != null && !listeners.contains(l)) listeners.add(l);
    }

    public void removeListener(Listener l) {
        listeners.remove(l);
    }

    public State snapshot() {
        State s = new State();
        synchronized (lock) {
            s.active = state.active;
            s.cancelling = state.cancelling;
            s.finished = state.finished;
            s.cancelled = state.cancelled;
            s.total = state.total;
            s.done = state.done;
            s.succeeded = state.succeeded;
            s.currentName = state.currentName;
            s.phase = state.phase;
            s.bytes = state.bytes;
            s.totalBytes = state.totalBytes;
            s.error = state.error;
        }
        return s;
    }

    public boolean isActive() {
        synchronized (lock) {
            return state.active;
        }
    }

    private void notifyListeners(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastNotify < 70) return;
        lastNotify = now;
        final List<Listener> copy = new ArrayList<>(listeners);
        for (Listener l : copy) {
            try {
                l.onDownloadChanged();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public boolean start(final List<Long> handles) {
        if (handles == null || handles.isEmpty()) return false;
        synchronized (lock) {
            if (state.active) return false;
            cancelRequested = false;
            state.active = true;
            state.cancelling = false;
            state.finished = false;
            state.cancelled = false;
            state.error = null;
            state.total = handles.size();
            state.done = 0;
            state.succeeded = 0;
            state.currentName = "";
            state.phase = "正在读取照片信息";
            state.bytes = 0;
            state.totalBytes = 0;
        }
        GalleryRepo repo = SessionHolder.repo;
        if (repo != null) repo.setPaused(true);
        notifyListeners(true);

        if (appCtx != null) {
            try {
                appCtx.startForegroundService(new Intent(appCtx, TransferService.class));
            } catch (RuntimeException ignored) {
            }
        }

        final List<Long> queue = new ArrayList<>(handles);
        worker = new Thread(() -> runQueue(queue), "fuji-download-queue");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    private void runQueue(List<Long> queue) {
        String error = null;
        try {
            error = transfer(queue);
        } catch (RuntimeException e) {
            error = "传输中断：" + message(e);
            android.util.Log.e("FujiDownload", "queue failed", e);
        } finally {
            if (appCtx != null) {
                try {
                    appCtx.stopService(new Intent(appCtx, TransferService.class));
                } catch (RuntimeException ignored) {}
            }
            synchronized (lock) {
                state.active = false;
                state.finished = true;
                state.cancelling = false;
                state.cancelled = cancelRequested;
                state.error = error;
            }
            notifyListeners(true);
        }
    }

    private static void trace(String msg) {
        android.util.Log.i("FujiDownload", msg);
        DiagLog.add("DL", msg);
    }

    private String transfer(List<Long> queue) {
        Context ctx = appCtx;
        String error = null;
        int succeeded = 0;
        for (int i = 0; i < queue.size(); i++) {
            if (cancelRequested) break;
            final long handle = queue.get(i);
            FujiClient c = SessionHolder.client;
            if (c == null || c.state() != FujiClient.State.GALLERY) {
                error = "与相机的连接已断开，请重新连接后再继续";
                break;
            }
            synchronized (lock) {
                state.done = i;
                state.currentName = "";
                state.phase = c.slotOfHandle(handle) != c.activeCardSlot()
                        ? "正在切换到卡槽 " + c.slotOfHandle(handle) : "正在读取照片信息";
                state.bytes = 0;
                state.totalBytes = 0;
            }
            long t0 = android.os.SystemClock.elapsedRealtime();
            trace("prepare " + (i + 1) + "/" + queue.size() + " slot=" + c.slotOfHandle(handle)
                    + " handle=" + FujiClient.rawHandle(handle));
            notifyListeners(true);
            ObjectInfo info;
            try {
                info = c.objectInfo(handle, () -> cancelRequested);
            } catch (FujiClient.CancelledException e) {
                cancelRequested = true;
                break;
            } catch (IOException e) {
                trace("metadata failed " + message(e));
                error = "读取文件信息失败：" + message(e);
                if (c.state() != FujiClient.State.GALLERY || !(e instanceof PtpResponseException)) break;
                synchronized (lock) { state.done = i + 1; }
                continue;
            }
            if (cancelRequested) break;
            trace("ready " + (android.os.SystemClock.elapsedRealtime() - t0) + "ms size=" + info.size);
            synchronized (lock) {
                state.currentName = info.filename;
                state.phase = "正在接收原图";
                state.totalBytes = info.size;
            }
            notifyListeners(true);

            File dir = new File(ctx.getCacheDir(), "dl");
            if (!dir.isDirectory() && !dir.mkdirs()) {
                error = "无法创建下载缓存目录";
                break;
            }
            File part = new File(dir, safe(info.filename) + "." + handle + ".part");
            try {
                final int index = i;
                ObjectInfo real = c.download(info, part, new FujiClient.DownloadListener() {
                    @Override
                    public void onProgress(long done, long total) {
                        synchronized (lock) {
                            state.done = index;
                            state.bytes = done;
                            state.totalBytes = total;
                        }
                        notifyListeners(false);
                    }

                    @Override
                    public boolean isCancelled() {
                        return cancelRequested;
                    }
                });
                if (cancelRequested) break;
                synchronized (lock) { state.phase = "正在保存到手机"; }
                notifyListeners(true);
                MediaSaver.save(ctx, real, part);
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                saved.add(real.filename);
                persistSaved();
                succeeded++;
                trace("saved " + (i + 1) + "/" + queue.size() + " bytes=" + real.size);
                synchronized (lock) {
                    state.succeeded = succeeded;
                    state.bytes = real.size;
                    state.totalBytes = real.size;
                }
            } catch (FujiClient.CancelledException ce) {
                cancelRequested = true;
                break;
            } catch (IOException e) {
                if (cancelRequested) break;
                trace("file failed " + e.getClass().getSimpleName() + " " + message(e));
                error = "「" + info.filename + "」" + message(e);
                if (c.state() != FujiClient.State.GALLERY) break;
            }
            synchronized (lock) {
                state.done = i + 1;
                state.bytes = state.totalBytes = 0;
            }
        }
        trace("finish saved=" + succeeded + "/" + queue.size() + " cancelled=" + cancelRequested);
        return error;
    }

    /** Cancels after the current chunk; a resumed file can be continued next time. */
    public void cancel() {
        cancelRequested = true;
        synchronized (lock) {
            if (state.active) state.cancelling = true;
        }
        notifyListeners(true);
    }

    /** Called when the connection is closed: cancel a running queue and forget transient state. */
    public void reset() {
        cancelRequested = true;
        synchronized (lock) {
            if (!state.active) {
                state.finished = false;
                state.error = null;
                state.currentName = "";
                state.done = 0;
                state.total = 0;
            }
        }
        notifyListeners(true);
    }

    private void persistSaved() {
        if (prefs == null) return;
        try {
            prefs.edit().putStringSet("saved_names", new HashSet<>(saved)).apply();
        } catch (RuntimeException ignored) {
        }
    }

    private static String safe(String name) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length(); i++) {
            char ch = name.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                    || ch == '.' || ch == '_' || ch == '-';
            sb.append(ok ? ch : '_');
        }
        return sb.toString();
    }

    private static String message(Exception e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }
}
