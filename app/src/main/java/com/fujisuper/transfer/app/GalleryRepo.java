package com.fujisuper.transfer.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;

import com.fujisuper.transfer.core.FujiClient;
import com.fujisuper.transfer.core.ObjectInfo;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingDeque;

/**
 * Loads metadata + thumbnails for grid handles on a single worker thread.
 * Uses FujiClient.browseThumb (XApp gallery mode 0xD226=0, one GetObjectInfo warm-up per handle, fast GetThumb),
 * serves disk-cached thumbnails WITHOUT any network round-trip, drains same-slot handles in batches to avoid
 * card-switch ping-pong on dual-slot bodies, and posts UI refreshes in small ~160 ms batches like original m4.
 */
public final class GalleryRepo {
    public interface Listener {
        void onGalleryUpdated();
    }

    private static final String DISK_PREFIX = "v3_h";
    private static final String DISK_SUFFIX = ".jpg";

    private final FujiClient client;
    private final File dir;
    private final LruCache<Long, Bitmap> cache = new LruCache<>(160);
    private final ConcurrentHashMap<Long, ObjectInfo> infos = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Integer> failures = new ConcurrentHashMap<>();
    private final Map<Long, File> diskIndex = new ConcurrentHashMap<>();
    private final LinkedBlockingDeque<Long> queue = new LinkedBlockingDeque<>();
    private final Set<Long> queued = Collections.newSetFromMap(new ConcurrentHashMap<Long, Boolean>());
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Thread thread;
    private volatile boolean running = true;
    private volatile boolean paused;
    private volatile Listener listener;
    private volatile List<Long> handles = new ArrayList<>();

    public GalleryRepo(Context ctx, FujiClient client) {
        this.client = client;
        this.dir = new File(ctx.getCacheDir(), "thumbs");
        if (!dir.isDirectory()) dir.mkdirs();
        indexDiskFiles();
        thread = new Thread(this::worker, "fuji-gallery-repo");
        thread.setDaemon(true);
        thread.start();
    }

    private void indexDiskFiles() {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (!n.startsWith(DISK_PREFIX) || !n.endsWith(DISK_SUFFIX)) continue;
            int us = n.indexOf('_', DISK_PREFIX.length());
            if (us < 0) continue;
            try {
                long h = Long.parseLong(n.substring(DISK_PREFIX.length(), us));
                if (f.isFile() && f.length() > 0) diskIndex.put(h, f);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private static String safeName(String name) {
        StringBuilder sb = new StringBuilder();
        String src = name == null ? "" : name;
        for (int i = 0; i < src.length() && i < 64; i++) {
            char ch = src.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                    || ch == '.' || ch == '_' || ch == '-';
            sb.append(ok ? ch : '_');
        }
        return sb.length() == 0 ? "photo" : sb.toString();
    }

    private static File diskFileFor(File dir, long handle, String filename) {
        return new File(dir, DISK_PREFIX + handle + "_" + safeName(filename) + DISK_SUFFIX);
    }

    /** Recovers the file name from a disk-cache file name without touching the camera. */
    private static String filenameFromDisk(File f) {
        String n = f.getName();
        int us = n.indexOf('_', DISK_PREFIX.length());
        if (us < 0 || !n.endsWith(DISK_SUFFIX)) return "";
        return n.substring(us + 1, n.length() - DISK_SUFFIX.length());
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    public void setHandles(List<Long> h) {
        this.handles = new ArrayList<>(h);
    }

    public List<Long> handles() {
        return handles;
    }

    public ObjectInfo info(long handle) {
        return infos.get(handle);
    }

    public Bitmap thumb(long handle) {
        return cache.get(handle);
    }

    /** Clears metadata/queue after a reconnect or live view session (handles may have shifted). */
    public void reset(List<Long> newHandles) {
        this.handles = new ArrayList<>(newHandles);
        infos.clear();
        failures.clear();
        queue.clear();
        queued.clear();
        postNow();
    }

    public void close() {
        running = false;
        thread.interrupt();
    }

    public void setPaused(boolean p) {
        paused = p;
    }

    public boolean isPaused() {
        return paused;
    }

    /** Called from the adapter for visible tiles. Cheap when everything is already loaded. */
    public void request(long handle) {
        if (cache.get(handle) != null) return;
        if (!diskIndex.containsKey(handle)) {
            Integer f = failures.get(handle);
            if (f != null && f >= 4) return;
        }
        if (queued.add(handle)) queue.offerLast(handle);
    }

    private void worker() {
        long batchFirstAt = 0;
        while (running) {
            Long h = null;
            try {
                h = pollBatchFirst(120);
            } catch (InterruptedException e) {
                return;
            }
            if (h != null) {
                if (paused || client.state() != FujiClient.State.GALLERY) {
                    queue.offerFirst(h);
                    try { Thread.sleep(180); } catch (InterruptedException e) { return; }
                    continue;
                }
                boolean produced = loadOne(h);
                long now = SystemClock.uptimeMillis();
                if (produced && batchFirstAt == 0) batchFirstAt = now;
                // Flush a small batch every ~160 ms (or immediately when the queue is momentarily empty),
                // matching original m4's grouped thumbnail reveal instead of one-by-one flicker.
                if (batchFirstAt > 0 && (now - batchFirstAt >= 160 || queue.isEmpty())) {
                    batchFirstAt = 0;
                    postNow();
                }
            } else if (batchFirstAt > 0) {
                batchFirstAt = 0;
                postNow();
            }
        }
    }

    /** Prefer finishing queued handles on the camera's current card slot before switching to the other card. */
    private Long pollBatchFirst(long timeoutMs) throws InterruptedException {
        Long head = queue.pollFirst(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
        if (head == null || client.slotCount() != 2) return head;
        int active = client.activeCardSlot();
        if (client.slotOfHandle(head) == active) return head;
        try {
            int scanned = 0;
            for (Long cand : queue) {
                if (++scanned > 120) break;
                if (cand != null && client.slotOfHandle(cand) == active && queued.contains(cand)
                        && queue.remove(cand)) {
                    // We took head out of the deque, but it is still marked queued.
                    queue.offerFirst(head);
                    return cand;
                }
            }
        } catch (RuntimeException ignored) {
        }
        return head;
    }

    private boolean loadOne(long h) {
        Integer fails = failures.get(h);
        if (fails != null && fails >= 4) {
            queued.remove(h);
            return false;
        }
        try {
            Bitmap bmp = cache.get(h);
            if (bmp != null) {
                queued.remove(h);
                return false;
            }
            // 1) Disk cache: zero network calls, instant display on reconnect/re-entry.
            File cached = diskIndex.get(h);
            if (cached != null && cached.isFile() && cached.length() > 0) {
                bmp = decodeFile(cached);
                if (bmp != null) {
                    cache.put(h, bmp);
                    if (!infos.containsKey(h)) {
                        String fn = filenameFromDisk(cached);
                        if (!fn.isEmpty()) {
                            infos.put(h, new ObjectInfo(h, 0, 0, 0, 0, 0, fn, ""));
                        }
                    }
                    failures.remove(h);
                    queued.remove(h);
                    return true;
                }
            }

            // 2) Camera in gallery browse mode (0xD226=0), one atomic lock acquisition per thumbnail.
            ObjectInfo info = infos.get(h);
            FujiClient.BrowseThumb r = client.browseThumb(h);
            if (r.info != null) {
                info = r.info;
                infos.put(h, info);
                failures.remove(h);
            }
            if (r.thumb != null && r.thumb.length > 0) {
                bmp = Ui.decode(r.thumb, 420);
                if (bmp != null) {
                    cache.put(h, bmp);
                    File f = diskFileFor(dir, h, info != null ? info.filename : (String.valueOf(h)));
                    // Remove stale name variant for same handle before writing new one.
                    File old = diskIndex.put(h, f);
                    if (old != null && !old.equals(f)) old.delete();
                    saveFile(f, r.thumb);
                    failures.remove(h);
                    queued.remove(h);
                    return true;
                }
            }
            // No thumbnail available from camera for this object: show format placeholder, don't loop forever.
            bump(h);
            failures.put(h, 4);
            queued.remove(h);
            return info != null;
        } catch (FujiClient.NotInGalleryException e) {
            queue.offerLast(h);
            try { Thread.sleep(200); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            return false;
        } catch (IOException | RuntimeException e) {
            int f = bump(h);
            queued.remove(h);
            if (f < 4) {
                if (queued.add(h)) queue.offerLast(h);
            }
            try { Thread.sleep(90); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            return false;
        }
    }

    private int bump(long h) {
        Integer f = failures.get(h);
        int n = f == null ? 1 : f + 1;
        failures.put(h, n);
        return n;
    }

    private void postNow() {
        main.post(new Runnable() {
            @Override
            public void run() {
                Listener l = listener;
                if (l != null) l.onGalleryUpdated();
            }
        });
    }

    private static Bitmap decodeFile(File f) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    private void saveFile(File f, byte[] data) {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(data);
        } catch (IOException ignored) {
        }
    }
}
