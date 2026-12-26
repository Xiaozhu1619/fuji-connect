package com.fujisuper.transfer.core;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Simulated Fujifilm Wi-Fi camera matching the X-H2 (firmware 05.20) behaviour observed on the real body.
 */
final class FakeCamera implements Closeable {
    static final class Obj {
        final int handle;
        final String filename;
        final int format;
        final String date;
        final byte[] data;

        Obj(int handle, String filename, int format, String date, int size) {
            this.handle = handle;
            this.filename = filename;
            this.format = format;
            this.date = date;
            this.data = new byte[size];
            for (int i = 0; i < size; i++) data[i] = (byte) (i * 31 + (i >>> 8) + filename.hashCode());
        }
    }

    final List<Obj> objects = new ArrayList<>();
    final List<Obj> slot2Objects = new ArrayList<>();
    /** When true, property 0xD244 (UINT8) exists and selects which card's gallery 0xD620/D621 and handles refer to. */
    volatile boolean dualSlot = false;
    volatile int d244Slot = 1;
    /** Number of initial SetDevicePropValue(0xD244) calls that return 0x2019 busy before succeeding. */
    volatile int slotSwitchBusyCount = 0;
    volatile int partialD621PerSwitch = 0; // when >0, first N D621 reads after each slot switch return only half the handles
    private int partialD621Left = 0;
    final AtomicInteger slotSwitches = new AtomicInteger();

    private List<Obj> activeObjects() {
        return dualSlot && d244Slot == 2 ? slot2Objects : objects;
    }

    final AtomicInteger controlConnections = new AtomicInteger();
    final AtomicInteger partialCalls = new AtomicInteger();
    final AtomicInteger getThumbCalls = new AtomicInteger();
    final AtomicInteger liveFrames = new AtomicInteger();
    final List<String> log = java.util.Collections.synchronizedList(new ArrayList<>());
    final List<String> errors = java.util.Collections.synchronizedList(new ArrayList<>());

    /** Number of INIT_FAIL(0x2019) replies to send on a socket before ACK (keeps the socket open!). */
    volatile int initBusyFailCount = 0;
    /** First connection's init reply is delayed this many ms (tests patience on one socket). */
    volatile long delayFirstInitReplyMs = 0;
    volatile boolean dropMidPartialOnce = false;
    volatile long dropAfterBytes = 700_000;
    volatile int dropLiveAfterFrames = 0;
    /** Number of 0xD621 calls that should answer 0x2019 (device busy) before succeeding. */
    volatile int d621BusyCount = 0;
    /** When true, 0xD621 always fails with 0x2003 so the client must fall back to 0x1007. */
    volatile boolean d621AlwaysFail = false;
    /** Return 0x2019 once on a GetPartialObject call. */
    volatile int partialBusyRefusals = 0;
    /** Return smaller-than-requested lengths on alternating partial calls to exercise variable-length reads. */
    volatile boolean variablePartialLengths = false;
    /** How many times 0xD212 reports 0xDF00=0 before reporting df00Ready (simulates MENU/OK confirm). */
    volatile int d212WaitZeroPolls = 0;
    /** Simulate a camera whose 0xD212 list never contains 0xDF00. */
    volatile boolean d212OmitsDf00 = false;
    /** Override INIT_FAIL non-busy rejection (when != 0, replies type 5 with this code and keeps socket). */
    volatile int hardInitRejectCode = 0;

    private final ServerSocket controlSrv;
    private final ServerSocket eventSrv;
    private final ServerSocket liveSrv;
    private final String cameraName;
    private volatile boolean closed;

    private volatile int mode = -1;
    private volatile int df00 = 6;
    private final int df00Ready;
    private volatile int compSmall = 0;
    private volatile int correctSize = 0;
    private volatile long openTid = -1;
    private volatile boolean liveStreamDesired = false;
    private volatile Socket eventSocket;
    private volatile Socket liveSocket;
    private int d212Calls = 0;
    private int delayUsedCount = 0;

    FakeCamera(String cameraName) throws IOException {
        this(cameraName, 6);
    }

    FakeCamera(String cameraName, int df00Ready) throws IOException {
        this.cameraName = cameraName;
        this.df00Ready = df00Ready;
        controlSrv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        eventSrv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        liveSrv = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"));
        // Non-contiguous handles (like a card after deletions); newest handle = 100.
        objects.add(new Obj(3, "DSCF1001.JPG", 0x3801, "20260313", 900_000));
        objects.add(new Obj(50, "DSCF1002.JPG", 0x3801, "20260323", 1_300_000));
        objects.add(new Obj(100, "DSCF0100.RAF", 0xF802, "20260323", 3_400_000));
        startAcceptor(controlSrv, this::handleControlConnection, "fake-control");
        startAcceptor(eventSrv, this::handleEventConnection, "fake-event");
        startAcceptor(liveSrv, this::handleLiveConnection, "fake-live");
    }

    int port() { return controlSrv.getLocalPort(); }
    int eventPort() { return eventSrv.getLocalPort(); }
    int livePort() { return liveSrv.getLocalPort(); }

    private interface Handler { void run(Socket s); }

    private void startAcceptor(ServerSocket ss, Handler h, String name) {
        Thread t = new Thread(() -> {
            while (!closed) {
                try {
                    Socket s = ss.accept();
                    Thread w = new Thread(() -> h.run(s), name);
                    w.setDaemon(true);
                    w.start();
                } catch (IOException e) {
                    if (!closed) errors.add(name + " accept: " + e);
                    return;
                }
            }
        }, name + "-accept");
        t.setDaemon(true);
        t.start();
    }

    private void handleControlConnection(Socket s) {
        int connIndex = controlConnections.incrementAndGet();
        try {
            s.setTcpNoDelay(true);
            s.setSoTimeout(30000);
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            OutputStream out = s.getOutputStream();

            int busySent = 0;
            boolean accepted = false;
            // Handshake loop: client may resend the 82-byte init on this SAME socket.
            while (!accepted) {
                byte[] lenB = new byte[4];
                in.readFully(lenB);
                long len = Ptp.u32(lenB, 0);
                if (len != 82) {
                    errors.add("bad init length " + len);
                    s.close();
                    return;
                }
                byte[] rest = new byte[78];
                in.readFully(rest);
                if (Ptp.u32(rest, 0) != 1 || Ptp.u32(rest, 4) != 0x8f53e4f2L) {
                    errors.add("bad init header");
                    s.close();
                    return;
                }
                log.add("INIT82 conn=" + connIndex);

                if (hardInitRejectCode != 0) {
                    byte[] fail = new byte[12];
                    Ptp.putU32(fail, 0, 12);
                    Ptp.putU32(fail, 4, 5);
                    Ptp.putU32(fail, 8, hardInitRejectCode);
                    out.write(fail);
                    out.flush();
                    Thread.sleep(30);
                    continue;
                }
                if (initBusyFailCount > 0 && busySent < initBusyFailCount) {
                    busySent++;
                    byte[] fail = new byte[12];
                    Ptp.putU32(fail, 0, 12);
                    Ptp.putU32(fail, 4, 5); // INIT_FAIL
                    Ptp.putU32(fail, 8, 0x2019); // busy with last connection
                    out.write(fail);
                    out.flush();
                    continue;
                }

                long extraDelay = 0;
                synchronized (this) {
                    if (connIndex == 1 && delayUsedCount == 0 && delayFirstInitReplyMs > 0) {
                        extraDelay = delayFirstInitReplyMs;
                        delayUsedCount++;
                    }
                }
                if (extraDelay > 0) Thread.sleep(extraDelay);

                byte[] name = (cameraName + "\0").getBytes(StandardCharsets.UTF_16LE);
                byte[] ack = new byte[28 + name.length];
                Ptp.putU32(ack, 0, ack.length);
                Ptp.putU32(ack, 4, 2); // INIT_COMMAND_ACK
                System.arraycopy(rest, 4, ack, 12, 16);
                System.arraycopy(name, 0, ack, 28, name.length);
                out.write(ack);
                out.flush();
                accepted = true;
            }

            while (!closed) {
                byte[] hdr = new byte[12];
                try {
                    in.readFully(hdr);
                } catch (EOFException eof) {
                    return;
                }
                long clen = Ptp.u32(hdr, 0);
                int type = Ptp.u16(hdr, 4);
                int op = Ptp.u16(hdr, 6);
                long tid = Ptp.u32(hdr, 8);
                if (type != 1 || clen < 12 || clen > 4096) {
                    errors.add("bad container type=" + type + " len=" + clen);
                    return;
                }
                int np = (int) ((clen - 12) / 4);
                long[] p = new long[np];
                if (clen > 12) {
                    byte[] extra = new byte[(int) clen - 12];
                    in.readFully(extra);
                    for (int i = 0; i < np; i++) p[i] = Ptp.u32(extra, 4 * i);
                }

                byte[] dataIn = null;
                if (op == Ptp.OC_SET_DEVICE_PROP_VALUE) {
                    byte[] dh = new byte[12];
                    in.readFully(dh);
                    long dlen = Ptp.u32(dh, 0);
                    if (Ptp.u16(dh, 4) != 2 || dlen < 12 || dlen > 4096) {
                        errors.add("bad setprop data container");
                        return;
                    }
                    dataIn = new byte[(int) dlen - 12];
                    in.readFully(dataIn);
                }

                if (op == Ptp.OC_SET_DEVICE_PROP_VALUE && dataIn != null && dataIn.length == 2) {
                    log.add(String.format("1016 %04X=%d", (int) p[0], Ptp.u16(dataIn, 0)));
                } else if (op == Ptp.OC_SET_DEVICE_PROP_VALUE && dataIn != null && (int) p[0] == 0xDF28) {
                    log.add("1016 DF28[" + dataIn.length + "]");
                    if (dataIn.length != 4) errors.add("DF28 write expected 4 bytes, got " + dataIn.length);
                } else if (op == Ptp.OC_GET_PARTIAL_OBJECT) {
                    log.add(String.format("101B(%x,%x,%x)", p[0], p[1], p[2]));
                } else {
                    StringBuilder ps = new StringBuilder();
                    for (long v : p) {
                        if (ps.length() > 0) ps.append(",");
                        ps.append(Integer.toHexString((int) v));
                    }
                    log.add(String.format("%04X(%s)", op, ps));
                }

                try {
                    handleCommand(op, tid, p, dataIn, out);
                } catch (DropConnection drop) {
                    return;
                }
            }
        } catch (Exception e) {
            // client closed socket or socket timeout: normal
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static final class DropConnection extends Exception {}

    private void handleCommand(int op, long tid, long[] p, byte[] dataIn, OutputStream out)
            throws IOException, DropConnection {
        switch (op) {
            case Ptp.OC_OPEN_SESSION:
                if (p.length < 1 || p[0] != 1) errors.add("OpenSession expected param 1");
                sendResp(out, tid, Ptp.RC_OK);
                return;
            case Ptp.OC_CLOSE_SESSION:
                sendResp(out, tid, Ptp.RC_OK);
                return;
            case Ptp.OC_GET_DEVICE_PROP_VALUE: {
                int code = (int) p[0];
                if (code == 0xD621 && d621AlwaysFail) {
                    sendResp(out, tid, 0x2003);
                    return;
                }
                if (code == 0xD621 && d621BusyCount > 0) {
                    d621BusyCount--;
                    sendResp(out, tid, Ptp.RC_DEVICE_BUSY);
                    return;
                }
                byte[] v = getProp(code);
                if (v == null) sendResp(out, tid, 0x2005);
                else sendDataResp(out, tid, op, v);
                return;
            }
            case Ptp.OC_SET_DEVICE_PROP_VALUE: {
                int code = (int) p[0];
                int rc = setProp(code, dataIn);
                sendResp(out, tid, rc);
                return;
            }
            case Ptp.OC_GET_OBJECT_INFO: {
                if (mode != 20) {
                    errors.add("GetObjectInfo in mode " + mode);
                    sendResp(out, tid, 0x2005);
                    return;
                }
                Obj o = object((int) p[0]);
                if (o == null) { sendResp(out, tid, 0x2009); return; }
                long size = (compSmall == 2 && correctSize == 1) ? o.data.length : 100_000L;
                sendDataResp(out, tid, op, objectInfo(o, size));
                return;
            }
            case Ptp.OC_GET_THUMB: {
                if (mode != 20) {
                    errors.add("GetThumb in mode " + mode);
                    sendResp(out, tid, 0x2005);
                    return;
                }
                if (object((int) p[0]) == null) { sendResp(out, tid, 0x2009); return; }
                getThumbCalls.incrementAndGet();
                sendDataResp(out, tid, op, fakeJpeg("THUMB-" + p[0]));
                return;
            }
            case Ptp.OC_GET_PARTIAL_OBJECT: {
                if (mode != 20 || compSmall != 2 || correctSize != 1) {
                    errors.add("GetPartialObject without gallery20+real-size (mode=" + mode + " d226=" + compSmall + " d227=" + correctSize + ")");
                    sendResp(out, tid, 0x2005);
                    return;
                }
                if (partialBusyRefusals > 0) {
                    partialBusyRefusals--;
                    sendResp(out, tid, Ptp.RC_DEVICE_BUSY);
                    return;
                }
                int h = (int) p[0];
                long offset = p[1];
                long length = p[2];
                Obj o = object(h);
                if (o == null || offset < 0 || length < 0 || offset >= o.data.length || (offset & 0x1FF) != 0) {
                    errors.add("bad/unaligned partial range h=" + h + " off=" + offset + " len=" + length);
                    sendResp(out, tid, 0x2009);
                    return;
                }
                int calls = partialCalls.incrementAndGet();
                long n = Math.min(length, o.data.length - offset);
                if (variablePartialLengths && (calls % 2 == 0) && n > 4096) {
                    n = n / 2; // camera returns only part of what was requested
                }
                byte[] dh = new byte[12];
                Ptp.putU32(dh, 0, 12L + n);
                Ptp.putU16(dh, 4, 2);
                Ptp.putU16(dh, 6, op);
                Ptp.putU32(dh, 8, tid);
                out.write(dh);
                int start = (int) offset;
                if (dropMidPartialOnce) {
                    dropMidPartialOnce = false;
                    long half = Math.min(n - 1, Math.max(64 * 1024, dropAfterBytes / 2));
                    out.write(o.data, start, (int) half);
                    out.flush();
                    errors.add("SIMULATED DROP after " + half + " bytes of handle " + h);
                    throw new DropConnection();
                }
                int pos = 0;
                while (pos < n) {
                    int step = (int) Math.min(64 * 1024, n - pos);
                    out.write(o.data, start + pos, step);
                    pos += step;
                }
                sendResp(out, tid, Ptp.RC_OK);
                return;
            }
            case Ptp.OC_GET_OBJECT: {
                Obj o = object((int) p[0]);
                if (o == null) { sendResp(out, tid, 0x2009); return; }
                byte[] dh = new byte[12];
                Ptp.putU32(dh, 0, 12L + o.data.length);
                Ptp.putU16(dh, 4, 2);
                Ptp.putU16(dh, 6, op);
                Ptp.putU32(dh, 8, tid);
                out.write(dh);
                out.write(o.data);
                sendResp(out, tid, Ptp.RC_OK);
                return;
            }
            case Ptp.OC_GET_OBJECT_HANDLES: {
                List<Obj> list = activeObjects();
                byte[] b = new byte[4 + 4 * list.size()];
                Ptp.putU32(b, 0, list.size());
                // standard 0x1007 returns ascending handles; client sorts newest-first
                for (int i = 0; i < list.size(); i++) {
                    Ptp.putU32(b, 4 + 4 * i, list.get(i).handle);
                }
                sendDataResp(out, tid, op, b);
                return;
            }
            case Ptp.OC_FUJI_GET_IMPORT_FOLDERS:
                sendResp(out, tid, Ptp.RC_OK);
                return;
            case Ptp.OC_FUJI_GET_EXT_OBJECT_INFO:
                if (p.length != 1 || p[0] != 0x10000001L) errors.add("0x9054 expected param 0x10000001");
                Obj probeObj = objects.size() > 2 ? objects.get(2) : new Obj(1, "PROBE.JPG", 0x3801, "20260101", 12345);
                sendDataResp(out, tid, op, objectInfo(probeObj, 12345));
                return;
            case Ptp.OC_FUJI_GET_EXT_THUMB:
                if (p.length == 1 && p[0] == 0x10000001L) {
                    sendDataResp(out, tid, op, fakeJpeg("PROBE-THUMB"));
                } else {
                    sendResp(out, tid, 0x2005);
                }
                return;
            case Ptp.OC_FUJI_GET_IMPORT_DATES:
                if (p.length != 2 || p[0] != 0 || p[1] != 30000) errors.add("0x9053 expected params (0,30000)");
                sendDataResp(out, tid, op, dateGroupsData());
                return;
            case Ptp.OC_FUJI_GET_DEVICE_PROP_DESC_ALL:
                sendDataResp(out, tid, op, new byte[4]); // count = 0
                return;
            case Ptp.OC_INITIATE_OPEN_CAPTURE: {
                if (mode != 22) {
                    errors.add("InitiateOpenCapture in mode " + mode);
                    sendResp(out, tid, 0x2005);
                    return;
                }
                openTid = tid;
                liveStreamDesired = true;
                final Socket ls = liveSocket;
                if (ls != null) {
                    Thread t = new Thread(() -> sendLiveFrames(ls), "fake-live-send");
                    t.setDaemon(true);
                    t.start();
                }
                sendResp(out, tid, Ptp.RC_OK);
                return;
            }
            case Ptp.OC_TERMINATE_OPEN_CAPTURE: {
                long arg = p.length > 0 ? p[0] : -1;
                if (openTid < 0 || arg != openTid) {
                    errors.add("TerminateOpenCapture wrong tid arg=" + arg + " expected=" + openTid);
                    sendResp(out, tid, 0x2004);
                    return;
                }
                openTid = -1;
                liveStreamDesired = false;
                sendResp(out, tid, Ptp.RC_OK);
                return;
            }
            case Ptp.OC_INITIATE_CAPTURE: {
                if (mode != 22 || openTid < 0) {
                    sendResp(out, tid, 0x2005);
                    return;
                }
                log.add("SHUTTER");
                sendResp(out, tid, Ptp.RC_OK);
                final Socket es = eventSocket;
                if (es != null) {
                    new Thread(() -> {
                        try {
                            Thread.sleep(40);
                            sendEvent(es, 0xC004); // fired
                            Thread.sleep(120);
                            sendEvent(es, 0xC001); // postview ready
                            Thread.sleep(120);
                            sendEvent(es, 0x400D); // capture complete
                        } catch (Exception e) {
                            errors.add("send events: " + e);
                        }
                    }).start();
                }
                return;
            }
            case Ptp.OC_FUJI_GET_POSTVIEW:
                sendDataResp(out, tid, op, fakeJpeg("POSTVIEW"));
                return;
            default:
                errors.add(String.format("unhandled op %04X", op));
                sendResp(out, tid, 0x2005);
        }
    }

    private byte[] getProp(int code) {
        switch (code) {
            case 0xD212: {
                if (d212OmitsDf00) {
                    byte[] b = new byte[2 + 6];
                    Ptp.putU16(b, 0, 1);
                    Ptp.putU16(b, 2, 0xD222);
                    Ptp.putU32(b, 4, objects.size());
                    return b;
                }
                int stateVal = df00;
                if (d212WaitZeroPolls > 0) {
                    d212WaitZeroPolls--;
                    stateVal = 0;
                } else {
                    stateVal = df00Ready;
                }
                byte[] b = new byte[2 + 12];
                Ptp.putU16(b, 0, 2);
                Ptp.putU16(b, 2, 0xDF00);
                Ptp.putU32(b, 4, stateVal);
                Ptp.putU16(b, 8, 0xD222);
                Ptp.putU32(b, 10, objects.size());
                return b;
            }
            case 0xDF22: return u32(5);
            case 0xDF25: return u32(5); // trap: equals 5, must NOT be used for old-protocol detection
            case 0xDF24: return new byte[]{0x0b, 0x00, 0x02, 0x00}; // u16 = 11 (> 6 => new protocol)
            case 0xDF21: return u32(4);
            case 0xDF28: return u32(3);
            case 0xDF00: return u16(df00);
            case 0xDF01: return u16(mode);
            case 0xDF2A: return new byte[]{0x02, 0x00, 0x00, 0x00};
            case 0xD226: return u16(compSmall);
            case 0xD227: return u16(correctSize);
            case 0xD22B: return u32(1);
            case 0xD244: return dualSlot ? new byte[]{(byte) d244Slot} : null;
            case 0xD620: return u32(activeObjects().size());
            case 0xD621: {
                List<Obj> list = activeObjects();
                int n = list.size();
                if (partialD621Left > 0) {
                    partialD621Left--;
                    n = n / 2; // simulate camera handle table not fully indexed yet (D620 still reports full count)
                }
                byte[] b = new byte[4 + 4 * n];
                Ptp.putU32(b, 0, n);
                for (int i = 0; i < n; i++) {
                    Ptp.putU32(b, 4 + 4 * i, list.get(list.size() - 1 - i).handle); // descending newest-first
                }
                return b;
            }
            default:
                return null;
        }
    }

    private int setProp(int code, byte[] v) {
        switch (code) {
            case 0xD244: {
                if (!dualSlot) return 0x2005; // OperationNotSupported on single-slot bodies
                if (slotSwitchBusyCount > 0) {
                    slotSwitchBusyCount--;
                    return Ptp.RC_DEVICE_BUSY;
                }
                if (v == null || v.length != 1 || (v[0] != 1 && v[0] != 2)) {
                    errors.add("bad 0xD244 payload length/value");
                    return 0x2005;
                }
                int s = v[0] & 0xFF;
                if (s != d244Slot) slotSwitches.incrementAndGet();
                d244Slot = s;
                partialD621Left = partialD621PerSwitch;
                log.add("SLOT->" + s);
                return Ptp.RC_OK;
            }
            case 0xDF01: {
                int m = Ptp.u16(v, 0);
                if (m == 20 || m == 22 || m == 2 || m == 5 || m == 11 || m == 1) {
                    mode = m;
                    return Ptp.RC_OK;
                }
                errors.add("bad client mode " + m);
                return 0x2005;
            }
            case 0xDF00: df00 = Ptp.u16(v, 0); return Ptp.RC_OK;
            case 0xD226: compSmall = Ptp.u16(v, 0); return Ptp.RC_OK;
            case 0xD227: correctSize = Ptp.u16(v, 0); return Ptp.RC_OK;
            case 0xDF28:
                if (v == null || v.length != 4) errors.add("setProp 0xDF28 got wrong byte length");
                return Ptp.RC_OK;
            case 0xDF2A: return Ptp.RC_OK;
            default:
                errors.add(String.format("setProp unknown %04X", code));
                return Ptp.RC_OK;
        }
    }

    private Obj object(int handle) {
        if (handle < 0 || handle >= 0x40000000) return null; // tagged handles must never reach camera
        for (Obj o : activeObjects()) if (o.handle == handle) return o;
        return null;
    }

    private byte[] objectInfo(Obj o, long size) {
        byte[] name = ptpString(o.filename);
        byte[] date = ptpString(o.date + "T101500");
        byte[] b = new byte[52 + name.length + date.length];
        Ptp.putU32(b, 0, dualSlot && d244Slot == 2 ? 0x00020001L : 0x00010001L);
        Ptp.putU16(b, 4, o.format);
        Ptp.putU32(b, 8, size);
        Ptp.putU32(b, 26, 6000);
        Ptp.putU32(b, 30, 4000);
        System.arraycopy(name, 0, b, 52, name.length);
        System.arraycopy(date, 0, b, 52 + name.length, date.length);
        return b;
    }

    private static byte[] ptpString(String s) {
        if (s.isEmpty()) return new byte[]{0};
        byte[] u = (s + "\0").getBytes(StandardCharsets.UTF_16LE);
        byte[] b = new byte[1 + u.length];
        b[0] = (byte) (s.length() + 1);
        System.arraycopy(u, 0, b, 1, u.length);
        return b;
    }

    private byte[] dateGroupsData() {
        java.util.TreeMap<String, Integer> byDay = new java.util.TreeMap<>(java.util.Collections.reverseOrder());
        for (Obj o : activeObjects()) byDay.put(o.date, byDay.containsKey(o.date) ? byDay.get(o.date) + 1 : 1);
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        writeU32(b, byDay.size());
        for (java.util.Map.Entry<String, Integer> e : byDay.entrySet()) writeDateRecord(b, e.getKey(), e.getValue());
        return b.toByteArray();
    }

    private static void writeU32(java.io.ByteArrayOutputStream b, long v) {
        b.write((int) v);
        b.write((int) (v >> 8));
        b.write((int) (v >> 16));
        b.write((int) (v >> 24));
    }

    private static void writeDateRecord(java.io.ByteArrayOutputStream b, String date, int count) {
        int n = date.length() + 1; // includes NUL code unit
        long blockLen = 4 + 1 + 2L * n + 4;
        writeU32(b, blockLen);
        b.write(n);
        byte[] u = date.getBytes(StandardCharsets.UTF_16LE);
        b.write(u, 0, u.length);
        b.write(0); b.write(0); // NUL UTF-16 code unit
        writeU32(b, count);
    }

    private static byte[] fakeJpeg(String tag) {
        byte[] t = tag.getBytes(StandardCharsets.US_ASCII);
        byte[] b = new byte[4 + t.length + 2];
        b[0] = (byte) 0xFF; b[1] = (byte) 0xD8; b[2] = (byte) 0xFF; b[3] = (byte) 0xE0;
        System.arraycopy(t, 0, b, 4, t.length);
        b[b.length - 2] = (byte) 0xFF; b[b.length - 1] = (byte) 0xD9;
        return b;
    }

    private static byte[] u32(long v) {
        byte[] b = new byte[4];
        Ptp.putU32(b, 0, v);
        return b;
    }

    private static byte[] u16(int v) {
        byte[] b = new byte[2];
        Ptp.putU16(b, 0, v);
        return b;
    }

    private void sendResp(OutputStream out, long tid, int code) throws IOException {
        byte[] h = new byte[12];
        Ptp.putU32(h, 0, 12);
        Ptp.putU16(h, 4, 3);
        Ptp.putU16(h, 6, code);
        Ptp.putU32(h, 8, tid);
        synchronized (out) {
            out.write(h);
            out.flush();
        }
    }

    private void sendDataResp(OutputStream out, long tid, int op, byte[] data) throws IOException {
        byte[] dh = new byte[12];
        Ptp.putU32(dh, 0, 12L + data.length);
        Ptp.putU16(dh, 4, 2);
        Ptp.putU16(dh, 6, op);
        Ptp.putU32(dh, 8, tid);
        synchronized (out) {
            out.write(dh);
            out.write(data);
            sendResp(out, tid, Ptp.RC_OK);
        }
    }

    private void handleEventConnection(Socket s) {
        eventSocket = s;
        try {
            InputStream in = s.getInputStream();
            while (!closed && in.read() >= 0) {
                // nothing expected from client
            }
        } catch (IOException ignored) {
        } finally {
            if (eventSocket == s) eventSocket = null;
        }
    }

    private void sendEvent(Socket s, int code) throws IOException {
        synchronized (s) {
            byte[] body = new byte[8];
            Ptp.putU16(body, 0, 4); // event container
            Ptp.putU16(body, 2, code);
            Ptp.putU32(body, 4, 1);
            byte[] len = new byte[4];
            Ptp.putU32(len, 0, 4 + body.length);
            s.getOutputStream().write(len);
            s.getOutputStream().write(body);
            s.getOutputStream().flush();
        }
    }

    private void handleLiveConnection(Socket s) {
        liveSocket = s;
        if (liveStreamDesired) {
            Thread t = new Thread(() -> sendLiveFrames(s), "fake-live-send");
            t.setDaemon(true);
            t.start();
        }
        try {
            InputStream in = s.getInputStream();
            while (!closed && in.read() >= 0) {
                // keep open
            }
        } catch (IOException ignored) {
        } finally {
            if (liveSocket == s) liveSocket = null;
        }
    }

    private void sendLiveFrames(Socket s) {
        try {
            int n = 0;
            while (!closed && liveStreamDesired && s == liveSocket && !s.isClosed()) {
                byte[] jpg = fakeJpeg("LIVE-" + (n++));
                byte[] payload = new byte[12 + jpg.length]; // 12 zero header bytes (as seen on X-H2)
                System.arraycopy(jpg, 0, payload, 12, jpg.length);
                byte[] len = new byte[4];
                Ptp.putU32(len, 0, 4 + payload.length);
                synchronized (s) {
                    s.getOutputStream().write(len);
                    s.getOutputStream().write(payload);
                    s.getOutputStream().flush();
                }
                liveFrames.incrementAndGet();
                if (dropLiveAfterFrames > 0) {
                    if (--dropLiveAfterFrames == 0) {
                        errors.add("SIMULATED LIVE DROP after frame " + liveFrames.get());
                        liveSocket = null;
                        closeQuietly(s);
                        break;
                    }
                }
                Thread.sleep(30);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void close() {
        closed = true;
        closeQuietly(controlSrv);
        closeQuietly(eventSrv);
        closeQuietly(liveSrv);
        closeQuietly(eventSocket);
        closeQuietly(liveSocket);
    }

    private static void closeQuietly(Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static byte[] readAll(java.io.File f) throws IOException {
        byte[] b = new byte[(int) f.length()];
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            raf.readFully(b);
        }
        return b;
    }
}
