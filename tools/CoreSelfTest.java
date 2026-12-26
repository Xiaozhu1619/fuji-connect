package com.fujisuper.transfer.core;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.ConnectException;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Offline JVM end-to-end tests of the protocol core against the simulated X-H2 camera. */
public final class CoreSelfTest {
    private static int checks = 0;

    private static void check(boolean cond, String what) {
        checks++;
        if (!cond) throw new AssertionError("FAILED: " + what);
        System.out.println("  ok  " + what);
    }

    public static void main(String[] args) throws Exception {
        File tmp = new File(System.getProperty("java.io.tmpdir"), "fuji-selftest-" + System.nanoTime());
        if (!tmp.mkdirs()) throw new IOException("cannot create " + tmp);
        try {
            scenarioMain(tmp);
            scenarioMenuOkWait();
            scenarioMissingDf00();
            scenarioHardRefusal();
            scenarioDualSlot(tmp);
            scenarioFormatLabels();
            System.out.println("ALL " + checks + " CHECKS PASSED");
        } finally {
            deleteTree(tmp);
        }
    }

    private static FujiClient.Options optsFor(FakeCamera cam) {
        FujiClient.Options o = new FujiClient.Options();
        o.host = "127.0.0.1";
        o.port = cam.port();
        o.eventPort = cam.eventPort();
        o.livePort = cam.livePort();
        o.handshakeTimeoutMs = 20000;
        o.tcpConnectAttempts = 20;
        o.busyHandshakeRetries = 29;
        o.busyHandshakeDelayMs = 40; // faster in tests (same state machine)
        o.accessWaitMs = 8000;
        return o;
    }

    private static void scenarioMain(File tmp) throws Exception {
        FakeCamera cam = new FakeCamera("X-H2", 6);
        cam.initBusyFailCount = 3;       // 3x INIT_FAIL(0x2019) on same socket before ACK
        cam.delayFirstInitReplyMs = 4200; // reply slower than old 3.5s hint (still <20s) on first socket
        cam.dropMidPartialOnce = true;   // mid-chunk TCP drop during download -> must resume byte-identical
        cam.partialBusyRefusals = 1;     // 0x101B returns 0x2019 once -> must retry in-session
        cam.variablePartialLengths = true;
        cam.d621BusyCount = 2;           // 0xD621 returns 0x2019 twice before list
        try {
            // SocketOpener that refuses TCP with ConnectException twice before letting it reach FakeCamera
            AtomicInteger refusedOnce = new AtomicInteger(2);
            SocketOpener opener = () -> new Socket() {
                @Override
                public synchronized void connect(java.net.SocketAddress endpoint, int timeout) throws IOException {
                    if (refusedOnce.getAndDecrement() > 0) throw new ConnectException("simulated port not up yet");
                    super.connect(endpoint, timeout);
                }
            };

            FujiClient.Options o = optsFor(cam);
            o.clientName = "FujiSuperTransfer";
            FujiClient c = new FujiClient(opener, o);
            List<String> stages = Collections.synchronizedList(new ArrayList<>());
            c.connect(stages::add);

            check(c.state() == FujiClient.State.GALLERY, "connect reaches GALLERY");
            check("X-H2".equals(c.cameraName()), "camera name parsed from handshake ACK: " + c.cameraName());
            check(!c.isOldProtocol(), "0xDF24 u16=11 used (not 0xDF25=5) -> NOT misclassified as old protocol");
            // First handshake: 3x 0x2019 retries + slow reply on SAME socket => only 1 control TCP connection for it
            long init1 = cam.log.stream().filter(s -> s.equals("INIT82 conn=1")).count();
            check(init1 >= 4, "client resent 82B init on INIT_FAIL 0x2019");
            long conn1Inits = cam.log.stream().filter(s -> s.equals("INIT82 conn=1")).count();
            check(conn1Inits == 4, "all 4 init writes of handshake happened on ONE socket (conn=1 writes=" + conn1Inits + ")");
            check(stages.stream().anyMatch(s -> s.contains("握手") || s.contains("回应")), "handshake stage progress callbacks delivered");

            check(c.handles().equals(Arrays.asList(100L, 50L, 3L)), "real non-contiguous handles from 0xD621, newest first: " + c.handles());
            check(cam.log.contains("1016 DF01=20"), "XApp gallery mode 0xDF01=20 selected");
            check(lastProp16(cam.log, "D226") == 2 && lastProp16(cam.log, "D227") == 1, "gallery ends with D226=2, D227=1 (original size mode)");
            check(cam.log.contains("1016 DF28[4]"), "0xDF28 echoed as 4 raw bytes");

            // Order check for b0: DF28 read -> DF01 already 20 -> 9054(10000001) -> 9055(10000001) -> 9050 -> D22B -> 9053
            int iDf01 = cam.log.indexOf("1016 DF01=20");
            int iDf28 = indexStarting(cam.log, "1015(df28)");
            int i9054 = indexStarting(cam.log, "9054(10000001)");
            int i9055 = indexStarting(cam.log, "9055(10000001)");
            int i9053 = indexStarting(cam.log, "9053(0,7530)");
            check(iDf01 > 0 && iDf28 > iDf01 && i9054 > iDf28 && i9055 > i9054 && i9053 > i9055,
                    "b0 gallery extension command sequence matches gold standard");

            // object info in real-size mode gives real byte size
            ObjectInfo info100 = c.objectInfo(100);
            check("DSCF0100.RAF".equals(info100.filename), "ObjectInfo filename");
            check(info100.size == cam.objects.get(2).data.length, "ObjectInfo size is real file size: " + info100.size);
            byte[] thumb = c.thumbnail(100);
            check(thumb != null && thumb.length > 4 && (thumb[0] & 0xFF) == 0xFF, "thumbnail JPEG via 0x1008+0x100A");

            // Download with 0x2019 busy response, variable returned chunk lengths, AND a mid-chunk socket drop + resume
            File part = new File(tmp, "raf100.part");
            // pre-seed partial file with an unaligned byte count to exercise 512-alignment skip on resume
            byte[] pre = new byte[123456];
            System.arraycopy(cam.objects.get(2).data, 0, pre, 0, pre.length);
            try (RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
                raf.write(pre);
            }
            AtomicInteger lastPct = new AtomicInteger();
            int connsBeforeDl = cam.controlConnections.get();
            ObjectInfo done = c.download(info100, part, new FujiClient.DownloadListener() {
                @Override public void onProgress(long d, long total) { lastPct.set((int) (d * 100 / total)); }
                @Override public boolean isCancelled() { return false; }
            });
            check(done.size == cam.objects.get(2).data.length, "download reports real size");
            check(part.length() == done.size, "part file size complete");
            check(lastPct.get() == 100, "download progress reaches 100%");
            check(Arrays.equals(readAll(part), cam.objects.get(2).data),
                    "downloaded RAF byte-identical after 512-align overlap, variable returns, busy retry & mid-drop resume");
            check(cam.controlConnections.get() > connsBeforeDl, "mid-download drop triggered clean session reconnect");
            check(lastProp16(cam.log, "D226") == 2, "camera stays in D226=2 original-size mode after download");

            // Live view: order & stream + shutter + stream drop reconnect + restore gallery
            List<byte[]> frames = Collections.synchronizedList(new ArrayList<>());
            CountDownLatch threeFrames = new CountDownLatch(3);
            c.startLiveView(new FujiClient.LiveListener() {
                @Override public void onFrame(byte[] jpeg) { frames.add(jpeg); threeFrames.countDown(); }
                @Override public void onState(String message) {}
                @Override public void onReconnecting(String reason) {}
            });
            check(c.state() == FujiClient.State.LIVE, "startLiveView -> state LIVE");
            int i1016Df00 = cam.log.lastIndexOf("1016 DF00=6");
            int i1016Df01_22 = cam.log.indexOf("1016 DF01=22");
            int i1015Df2a = indexStarting(cam.log, "1015(df2a)");
            int i1016Df2a = indexStartingAfter(cam.log, "1016(df2a", i1015Df2a);
            int i902b = cam.log.lastIndexOf("902B()");
            int i101c = cam.log.indexOf("101C(0,0)");
            check(i1016Df01_22 > i1016Df00 && i1015Df2a > i1016Df01_22 && i1016Df2a > i1015Df2a
                    && i902b > i1016Df2a && i101c > i902b,
                    "live view start order: DF00=6 -> DF01=22 -> DF2A read/write -> 902B -> 101C");
            check(threeFrames.await(4, TimeUnit.SECONDS), "received live view frames");
            boolean okJpeg = !frames.isEmpty() && frames.stream().allMatch(f ->
                    f.length > 4 && (f[0] & 0xFF) == 0xFF && (f[1] & 0xFF) == 0xD8 && (f[2] & 0xFF) == 0xFF);
            check(okJpeg, "live frames stripped 12-byte prefix down to JPEG SOI (FF D8 FF)");

            CountDownLatch captured = new CountDownLatch(1);
            AtomicBoolean captureOk = new AtomicBoolean(false);
            AtomicBoolean previewJpegOk = new AtomicBoolean(false);
            c.capture((ok, msg, preview) -> {
                captureOk.set(ok);
                previewJpegOk.set(preview != null && preview.length > 4 && (preview[0] & 0xFF) == 0xFF);
                captured.countDown();
            });
            check(captured.await(6, TimeUnit.SECONDS), "shutter callback returned");
            check(captureOk.get() && previewJpegOk.get(), "shutter completed via C004/C001/400D and 0x9022 postview received");

            // live drop reconnect
            int beforeDrop = frames.size();
            cam.dropLiveAfterFrames = 2;
            long until = System.currentTimeMillis() + 6000;
            while (System.currentTimeMillis() < until && frames.size() < beforeDrop + 6) Thread.sleep(60);
            check(frames.size() >= beforeDrop + 6, "live stream auto-reconnected after drop and kept delivering frames");

            boolean refused = false;
            try { c.objectInfo(100); } catch (FujiClient.NotInGalleryException e) { refused = true; }
            check(refused, "gallery objectInfo refused while live view active");

            c.stopLiveView();
            check(c.state() == FujiClient.State.GALLERY, "stopLiveView restored GALLERY");
            int iTerm = lastIndexStarting(cam.log, "1018(");
            check(iTerm > i101c && lastProp16AfterIndex(cam.log, "DF01", iTerm) == 20,
                    "exit live view sent TerminateOpenCapture and returned to DF01=20");

            ObjectInfo info50 = c.objectInfo(50);
            File part2 = new File(tmp, "obj50.part");
            c.download(info50, part2, null);
            check(Arrays.equals(readAll(part2), cam.objects.get(1).data), "post-live download byte-identical");

            c.close();
            check(c.state() == FujiClient.State.CLOSED, "close() -> CLOSED");

            long errs = cam.errors.stream()
                    .filter(s -> !s.startsWith("SIMULATED DROP") && !s.startsWith("SIMULATED LIVE DROP")).count();
            for (String e : cam.errors) System.out.println("  fake note: " + e);
            check(errs == 0, "simulated camera reported zero protocol errors (" + errs + ")");
        } finally {
            cam.close();
        }
    }

    private static void scenarioMenuOkWait() throws Exception {
        FakeCamera cam = new FakeCamera("X-H2", 6);
        cam.d212WaitZeroPolls = 4; // 0xDF00 == 0 on first 4 polls, then becomes 6
        try {
            FujiClient c = new FujiClient(java.net.Socket::new, optsFor(cam));
            List<String> stages = Collections.synchronizedList(new ArrayList<>());
            long t0 = System.currentTimeMillis();
            c.connect(stages::add);
            long elapsed = System.currentTimeMillis() - t0;
            check(c.state() == FujiClient.State.GALLERY, "MENU/OK wait: eventually reaches GALLERY");
            check(elapsed >= 900, "waited while 0xDF00==0 (elapsed " + elapsed + " ms)");
            check(stages.stream().anyMatch(s -> s.contains("MENU/OK")), "showed MENU/OK prompt stage during wait");
            c.close();
        } finally {
            cam.close();
        }
    }

    private static void scenarioMissingDf00() throws Exception {
        FakeCamera cam = new FakeCamera("X-H2", 6);
        cam.d212OmitsDf00 = true; // 0xD212 never contains 0xDF00: must NOT block for 60s
        cam.d621AlwaysFail = true; // 0xD621 fails with 0x2003 -> must fall back to 0x1007, never 1..N fabricated
        try {
            FujiClient c = new FujiClient(java.net.Socket::new, optsFor(cam));
            long t0 = System.currentTimeMillis();
            c.connect(null);
            long elapsed = System.currentTimeMillis() - t0;
            check(c.state() == FujiClient.State.GALLERY && elapsed < 6000,
                    "missing 0xDF00 in 0xD212 does not stall (" + elapsed + " ms)");
            check(c.handles().equals(Arrays.asList(100L, 50L, 3L)),
                    "0xD621 failure falls back to 0x1007 handles (no fabricated 1..N): " + c.handles());
            c.close();
        } finally {
            cam.close();
        }
    }

    private static void scenarioHardRefusal() throws Exception {
        FakeCamera cam = new FakeCamera("X-H2", 6);
        cam.hardInitRejectCode = 0x2018; // non-0x2019 INIT_FAIL -> immediate fail, do not hammer socket
        try {
            FujiClient c = new FujiClient(java.net.Socket::new, optsFor(cam));
            long t0 = System.currentTimeMillis();
            boolean threw = false;
            try {
                c.connect(null);
            } catch (FujiTcpLink.CameraRefusedException e) {
                threw = true;
            } catch (IOException e) {
                threw = e.getMessage() != null && e.getMessage().contains("拒绝");
            }
            long elapsed = System.currentTimeMillis() - t0;
            check(threw && elapsed < 3000, "non-0x2019 INIT_FAIL fails fast without retry storm (" + elapsed + " ms)");
            long inits = cam.log.stream().filter(s -> s.startsWith("INIT82")).count();
            check(inits == 1, "hard refusal only sent init once (sent=" + inits + ")");
        } finally {
            cam.close();
        }
    }

    private static void scenarioDualSlot(File tmp) throws Exception {
        FakeCamera cam = new FakeCamera("X-T5", 6);
        cam.dualSlot = true;
        cam.d244Slot = 2; // camera starts with card 2 selected; client must detect and read active card first
        // Card 2 deliberately reuses raw handles 3 and same filename "DSCF1001.JPG" as card 1 (different bytes/date).
        cam.slot2Objects.add(new FakeCamera.Obj(120, "DSCF0120.HIF", 0x3801, "20260325", 1_100_000));
        cam.slot2Objects.add(new FakeCamera.Obj(77, "DSCF0077.MP4", 0x3000, "20260324", 2_200_000));
        FakeCamera.Obj dup3 = new FakeCamera.Obj(3, "DSCF1001.JPG", 0x3801, "20260319", 800_000);
        for (int i = 0; i < dup3.data.length; i++) dup3.data[i] = (byte) (i * 17 + 0x5A);
        cam.slot2Objects.add(dup3);
        cam.slotSwitchBusyCount = 1; // first SetDevicePropValue(0xD244) answers 0x2019 once
        final long F = FujiClient.SLOT2_HANDLE_FLAG;
        try {
            FujiClient c = new FujiClient(java.net.Socket::new, optsFor(cam));
            c.connect(null);
            check(c.slotCount() == 2, "dual-slot body detected via 0xD244 (slotCount=2)");
            check(c.cardFilter() == 0, "default card filter is 全部 (0)");

            List<Long> all = c.handles();
            check(all.size() == 6 && all.contains(3L) && all.contains(3L | F),
                    "全部 merges both cards with distinct handles even when raw handle 3 overlaps: " + all);
            check(all.equals(Arrays.asList(120L | F, 77L | F, 100L, 50L, 3L | F, 3L)),
                    "全部 interleaves card1/card2 newest-day-first by 0x9053 day labels: " + all);

            c.setCardFilter(1);
            check(c.handles().equals(Arrays.asList(100L, 50L, 3L)) && c.cardFilter() == 1,
                    "卡槽 1 filter shows untagged card-1 handles: " + c.handles());
            c.setCardFilter(2);
            check(c.handles().equals(Arrays.asList(120L | F, 77L | F, 3L | F)) && c.cardFilter() == 2,
                    "卡槽 2 filter shows 0x40000000-tagged card-2 handles: " + c.handles());
            c.setCardFilter(0);
            check(c.handles().equals(all), "switching back to 全部 restores merged list instantly from cache");

            ObjectInfo c1h3 = c.objectInfo(3L);
            check(cam.d244Slot == 1 && c1h3.handle == 3L && "20260313".equals(c1h3.captureDate.substring(0, 8)),
                    "objectInfo(raw 3) auto-switches camera to slot 1 and keeps untagged handle");
            ObjectInfo c2h3 = c.objectInfo(3L | F);
            check(cam.d244Slot == 2 && c2h3.handle == (3L | F) && c2h3.captureDate.startsWith("20260319"),
                    "objectInfo(3|0x40000000) auto-switches camera to slot 2 and returns tagged handle");

            byte[] th2 = c.thumbnail(120L | F);
            check(th2 != null && th2.length > 4 && (th2[0] & 0xFF) == 0xFF, "card-2 thumbnail fetched via raw handle");

            File part1 = new File(tmp, "slot1_3.part");
            File part2 = new File(tmp, "slot2_3.part");
            ObjectInfo dl1 = c.download(c1h3, part1, null); // camera currently on slot 2 -> must switch to 1
            ObjectInfo dl2 = c.download(c2h3, part2, null); // then back to slot 2
            byte[] card1Raw3 = null;
            for (FakeCamera.Obj o : cam.objects) if (o.handle == 3) card1Raw3 = o.data;
            check(dl1.handle == 3L && Arrays.equals(readAll(part1), card1Raw3),
                    "download card-1 handle 3 auto-switches to card 1 and bytes match card 1");
            check(dl2.handle == (3L | F) && Arrays.equals(readAll(part2), dup3.data)
                            && !Arrays.equals(dup3.data, card1Raw3),
                    "download card-2 tagged handle 3 switches to card 2 and bytes are NOT card 1's bytes");
            check(cam.errors.stream().noneMatch(s -> s.contains("tagged") || s.contains("bad/unaligned")),
                    "0x40000000 slot tag bit never leaked onto PTP wire");

            // Filter preference survives live view exit refresh (refreshHandlesInternal on dual slots)
            c.setCardFilter(2);
            c.startLiveView(new FujiClient.LiveListener() {
                @Override public void onFrame(byte[] jpeg) {}
                @Override public void onState(String message) {}
                @Override public void onReconnecting(String reason) {}
            });
            c.stopLiveView();
            check(c.state() == FujiClient.State.GALLERY && c.cardFilter() == 2 && c.handles().size() == 3,
                    "card filter and cached per-slot list survive live-view exit refresh");

            // Regression: every 0xD244 switch must run full b0(true) (9050 index wait + 9053 dates) before D621 handle read.
            List<String> snap = new ArrayList<>(cam.log);
            boolean everySwitchInitialized = true;
            int slotSwitchesSeen = 0;
            for (int i = 0; i < snap.size(); i++) {
                if (!snap.get(i).startsWith("SLOT->")) continue;
                slotSwitchesSeen++;
                int d621Idx = -1;
                for (int j = i + 1; j < snap.size(); j++) {
                    if (snap.get(j).startsWith("SLOT->")) break;
                    if (snap.get(j).startsWith("1015(d621)")) { d621Idx = j; break; }
                }
                if (d621Idx < 0) continue;
                boolean has9050 = false, has9053 = false;
                for (int j = i + 1; j < d621Idx; j++) {
                    if (snap.get(j).startsWith("9050(")) has9050 = true;
                    if (snap.get(j).startsWith("9053(")) has9053 = true;
                }
                if (!has9050 || !has9053) everySwitchInitialized = false;
            }
            check(slotSwitchesSeen >= 3 && everySwitchInitialized,
                    "every 0xD244 switch runs b0(true) (0x9050 index + 0x9053 dates) before reading D621");

            // Regression: if D621 initially returns fewer handles than D620 (indexing), retry until complete;
            // and refreshHandlesForFilter must not clobber the user's selected cardFilter.
            c.setCardFilter(0);
            cam.partialD621PerSwitch = 3;
            List<Long> refreshedSlot2 = c.refreshHandlesForFilter(2);
            cam.partialD621PerSwitch = 0;
            check(refreshedSlot2.equals(Arrays.asList(120L | F, 77L | F, 3L | F)) && c.cardFilter() == 0
                            && c.slotCount() == 2 && c.handles().size() == 6,
                    "refreshHandlesForFilter retries partial D621 to full count and preserves current cardFilter");
            c.close();
        } finally {
            cam.close();
        }

        // Slot 2 temporarily unreadable must NOT prevent browsing slot 1
        FakeCamera camDegraded = new FakeCamera("X-T5", 6);
        camDegraded.dualSlot = true;
        camDegraded.d621AlwaysFail = false;
        camDegraded.objects.clear();
        camDegraded.slot2Objects.add(new FakeCamera.Obj(10, "S2.JPG", 0x3801, "20260320", 50_000));
        try {
            // Only populate slot 2 and make slot 1 empty: slot 2 still reachable and downloadable
            FujiClient c = new FujiClient(java.net.Socket::new, optsFor(camDegraded));
            c.connect(null);
            check(c.slotCount() == 2 && c.handles().contains(10L | F),
                    "slot 2 photos listed in 全部 even when slot 1 has no files");
            c.setCardFilter(2);
            check(c.handles().equals(Arrays.asList(10L | F)), "卡槽 2 filter works when slot 1 is empty");
            c.close();
        } finally {
            camDegraded.close();
        }
    }

    private static void scenarioFormatLabels() {
        ObjectInfo mp4 = new ObjectInfo(1, 1, 0x3000, 100, 1, 1, "DSCF0001.MP4", "20260101T000000");
        ObjectInfo mov = new ObjectInfo(1, 1, 0x3000, 100, 1, 1, "DSCF0002.MOV", "20260101T000000");
        ObjectInfo hif = new ObjectInfo(1, 1, 0x3801, 100, 1, 1, "DSCF0003.HIF", "20260101T000000");
        ObjectInfo heic = new ObjectInfo(1, 1, 0x3801, 100, 1, 1, "DSCF0004.HEIC", "20260101T000000");
        ObjectInfo jpeg = new ObjectInfo(1, 1, 0x3801, 100, 1, 1, "DSCF0005.jpeg", "20260101T000000");
        ObjectInfo raf = new ObjectInfo(1, 1, 0xF802, 100, 1, 1, "DSCF0006.RAF", "20260101T000000");
        check("MP4".equals(mp4.kindLabel()) && "MOV".equals(mov.kindLabel()), "video badges distinguish MP4 vs MOV");
        check("HIF".equals(hif.kindLabel()) && "HEIC".equals(heic.kindLabel()), "HEIF badges show HIF/HEIC format");
        check("JPG".equals(jpeg.kindLabel()) && "RAF".equals(raf.kindLabel()), "JPG/RAF format badges correct");
        List<Long> oneSide = FujiClient.mergeByDayKey(Collections.singletonList(7L | FujiClient.SLOT2_HANDLE_FLAG),
                Collections.singletonList(new DateGroup("20260301", 1)), Collections.emptyList(), null);
        List<Long> fallback = FujiClient.mergeByDayKey(Arrays.asList(5L, 2L), Collections.emptyList(), Arrays.asList(9L), null);
        check(oneSide.equals(Collections.singletonList(7L | FujiClient.SLOT2_HANDLE_FLAG))
                && fallback.equals(Arrays.asList(5L, 2L, 9L)),
                "mergeByDayKey handles empty card and missing 0x9053 date-group mismatch fallback");
    }

    private static int lastIndexStarting(List<String> list, String prefix) {
        synchronized (list) {
            for (int i = list.size() - 1; i >= 0; i--) if (list.get(i).startsWith(prefix)) return i;
        }
        return -1;
    }

    private static int lastProp16(List<String> log, String prop) {
        int val = -1;
        synchronized (log) {
            for (String s : log) {
                if (s.startsWith("1016 " + prop + "=")) val = Integer.parseInt(s.substring(s.indexOf('=') + 1));
            }
        }
        return val;
    }

    private static int lastProp16AfterIndex(List<String> log, String prop, int afterIdx) {
        int val = -1;
        synchronized (log) {
            for (int i = Math.max(0, afterIdx); i < log.size(); i++) {
                String s = log.get(i);
                if (s.startsWith("1016 " + prop + "=")) val = Integer.parseInt(s.substring(s.indexOf('=') + 1));
            }
        }
        return val;
    }

    private static int indexStarting(List<String> list, String prefix) {
        synchronized (list) {
            for (int i = 0; i < list.size(); i++) if (list.get(i).startsWith(prefix)) return i;
        }
        return -1;
    }

    private static int indexStartingAfter(List<String> list, String prefix, int after) {
        synchronized (list) {
            for (int i = Math.max(0, after + 1); i < list.size(); i++) if (list.get(i).startsWith(prefix)) return i;
        }
        return -1;
    }

    private static byte[] readAll(File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            raf.readFully(b);
        }
        return b;
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }
}
