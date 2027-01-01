package com.fujixfer.core;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Fuji remote-shooting properties used by live view, as XApp's remote camera (CameraControlActivity,
 * native remote SDK) and libfuji describe them: property codes, the parser of the 0x902B descriptor
 * list, the 0xD212 state table and the display form of each value. Pure data, no I/O: the calls are
 * in {@link FujiLiveView}.
 */
public final class FujiRemote {
    private FujiRemote() {}

    // Property codes (XApp CameraProperty, libfuji fujiptp.h)
    /**
     * Exposure time, extended form 0xD240: milliseconds, or bit 31 and denominator × 1000.
     */
    public static final int PROP_SHUTTER = 0xD240;
    /** FNumber × 100 (280 = f/2.8). */
    public static final int PROP_APERTURE = 0x5007;
    /** LensFNumberList, see libfuji fujiptp.h. */
    public static final int LENS_F_NUMBERS = 0xD38D;
    public static final int PROP_CAPTURE_MODE = 0xD246;
    public static final int PROP_REC_MODE = 0xD019;
    public static final int PROP_MOVIE_ISO = 0xD02B;
    /** Exposure index: ISO in the low 24 bits, bit 31 set = AUTO. */
    public static final int PROP_ISO = 0xD02A;
    /** Exposure bias in 1/1000 EV steps, signed 16 bit (333 = +1/3 EV, 0xFEB3 = -333). */
    public static final int PROP_BIAS = 0x5010;
    /** Film simulation, FP_FujiSim order: 1 Provia … 20 Reala Ace. */
    public static final int PROP_FILM = 0xD001;

    /** The parameters offered in live view. */
    public static final int[] PARAMS = { PROP_SHUTTER, PROP_APERTURE, PROP_ISO, PROP_BIAS, PROP_FILM };

    /** 0xD212: state table polled on the command channel (u16 count, then {u16 code, u32 value}). */
    public static final int STATE_TABLE = 0xD212;
    /** State table entry: S1 lock state / AF area, the high word is reused in the LockS1Lock parameter. */
    public static final int STATE_S1_AREA = 0xD17C;
    /** State table entry: S1 lock status, 0 = released. */
    public static final int STATE_S1_STATUS = 0xD209;
    /** High word used in the LockS1Lock parameter when the camera did not report 0xD17C (13 × 9 AF grid). */
    public static final int LOCK_S1_BASE = 0x03020000;
    /** AF area grid: 13 columns × 9 rows, coordinates are 1-based (x 1..13, y 1..9). */
    public static final int AF_COLS = 13;
    public static final int AF_ROWS = 9;

    /** Display tokens the app localises instead of showing raw. */
    public static final String AUTO = "AUTO";
    public static final String BULB = "BULB";
    public static final String NONE = "—";
    /** Prefix of ISO values with bit 31 set: "AUTO≤N" (upper limit of auto ISO). */
    public static final String AUTO_MAX = "AUTO≤";

    // ---- dial tables mirrored from XApp a/h.O(I)
    // Shutter, aperture and exposure bias are moved with the camera's Step* commands (h.I), and the
    // Some bodies give only a sparse 0x902B list. Keep a reference scale for relative steps.
    /** Aperture f-number x100, 1/3 stops from f/1.0 to f/22. */
    private static final long[] APERTURES = {
            100, 110, 120, 140, 160, 180, 200, 220, 250, 280, 320, 350, 400, 450, 500, 560,
            640, 710, 800, 900, 1000, 1100, 1300, 1400, 1600, 1800, 2000, 2200,
    };
    /** Shutter slow speeds, seconds x1000 (30 s down to 1 s): positive values. */
    private static final long[] SHUTTER_SLOW = {
            30000, 25000, 20000, 15000, 13000, 10000, 8000, 6000, 5000, 4000, 3000, 2500,
            2000, 1600, 1300, 1000,
    };
    /** Shutter fractions 1/N, N x1000, from 1/1.3 s to 1/180000 s: sent with bit 31 set. */
    private static final long[] SHUTTER_FAST = {
            1300, 1600, 2000, 2500, 3000, 4000, 5000, 6000, 8000, 10000, 13000, 15000,
            20000, 25000, 30000, 40000, 50000, 60000, 80000, 100000, 125000, 160000,
            200000, 250000, 320000, 400000, 500000, 640000, 800000, 1000000, 1250000,
            1600000, 2000000, 2500000, 3200000, 4000000, 5000000, 6400000, 8000000,
            10000000, 13000000, 16000000, 20000000, 25000000, 32000000, 40000000, 50000000,
            64000000, 80000000, 100000000, 125000000, 160000000, 180000000,
    };

    /** One remote property: descriptor (type, allowed values, current value) plus the value in use. */
    public static final class Prop {
        public final int code;
        /** PTP data type from the descriptor: 1/2 = 8 bit, 3/4 = 16 bit, 5/6 = 32 bit (0 = unknown). */
        public final int type;
        /** Descriptor flag byte (1 = writable). */
        public final int flags;
        /** Default value carried by the descriptor, -1 if none. */
        public final long reported;
        /** Current value: the freshest of descriptor, 0xD212 state and GetDevicePropValue; -1 unknown. */
        public final long current;
        /** Values the camera accepts, in camera order; empty when the body sent no list. */
        public final long[] values;

        Prop(int code, int type, int flags, long reported, long current, long[] values) {
            this.code = code;
            this.type = type;
            this.flags = flags;
            this.reported = reported;
            this.current = current;
            this.values = values == null ? new long[0] : values;
        }

        /** True when SetDevicePropValue carries 4 bytes (PTP types 5, 6). */
        public boolean wide() { return widthOf(type) == 4; }

        public Prop withCurrent(long value) { return new Prop(code, type, flags, reported, value, values); }

        public Prop withValues(long[] list) { return new Prop(code, type, flags, reported, current, list); }
    }

    /** Byte width of a PTP data type as Fuji uses it for properties: 1, 2 or 4; 0 when unknown. */
    public static int widthOf(int type) {
        switch (type) {
            case 1: case 2: return 1;
            case 3: case 4: return 2;
            case 5: case 6: return 4;
            default: return 0;
        }
    }

    /** PTP data type used when the body sent no descriptor. */
    public static int defaultType(int code) {
        switch (code) {
            case PROP_SHUTTER:
            case PROP_ISO:
                return 6;
            default:
                return 4;
        }
    }

    /** Masks a value to the unsigned domain of a property type, so descriptor, state and set agree. */
    public static long normalize(int type, long value) {
        switch (widthOf(type)) {
            case 1: return value & 0xFFL;
            case 2: return value & 0xFFFFL;
            case 4: return value & 0xFFFFFFFFL;
            default: return value;
        }
    }

    /** Step opcode for a parameter (XApp/libfuji Step* calls): 0 when it cannot be stepped. */
    public static int stepOpcode(int code) {
        switch (code) {
            case PROP_SHUTTER: return Ptp.OC_FUJI_STEP_SHUTTER;
            case PROP_APERTURE: return Ptp.OC_FUJI_STEP_APERTURE;
            case PROP_BIAS: return Ptp.OC_FUJI_STEP_BIAS;
            default: return 0;
        }
    }

    // ---- dial tables and stepping, mirrored from XApp a/h.java (O / I / J / t)

    /** Fixed dial list for the stepped parameters; null for list-driven ones (ISO, film). */
    private static long[] steppedTable(int code) {
        switch (code) {
            case PROP_APERTURE: return APERTURES.clone();
            case PROP_SHUTTER: {
                long[] out = new long[SHUTTER_SLOW.length + SHUTTER_FAST.length];
                System.arraycopy(SHUTTER_SLOW, 0, out, 0, SHUTTER_SLOW.length);
                for (int i = 0; i < SHUTTER_FAST.length; i++) {
                    out[SHUTTER_SLOW.length + i] = 0x80000000L | SHUTTER_FAST[i];
                }
                return out;
            }
            case PROP_BIAS: {
                // 19 third-stop values from -3.0 to +3.0 EV, in the unsigned 16-bit domain
                long[] out = new long[19];
                for (int i = 0; i < out.length; i++) {
                    out[i] = (Math.round((i - 9) * 1000 / 3.0)) & 0xFFFFL;
                }
                return out;
            }
            default: return null;
        }
    }

    /** Parse counted UINT16/UINT32 arrays, rejecting malformed lengths and scalar values. */
    static long[] lensNumbers(byte[] data) {
        if (data == null || data.length < 6) return new long[0];
        for (int header : new int[]{4, 2}) {
            if (header == 2 && Ptp.u16(data, 2) == 0) break; // truncated 32-bit count, not a first f-number
            long n = header == 4 ? Ptp.u32(data, 0) : Ptp.u16(data, 0);
            if (n < 2 || n > 128) continue;
            for (int width : new int[]{2, 4}) {
                if (header + n * width != data.length) continue;
                long[] list = new long[(int) n];
                for (int i = 0; i < n; i++) list[i] = read(data, header + i * width, width == 2 ? 4 : 6);
                return list;
            }
        }
        return new long[0];
    }

    /** A sparse list of sample values (seen on the X-H2) is not a usable lens scale. */
    static long[] apertureList(long[] raw, long current) {
        if (raw == null) return new long[0];
        long[] stops = Arrays.stream(raw).filter(v -> v >= 50 && v < 10000).distinct().sorted().toArray();
        if (stops.length < 2 || stops.length > 128) return new long[0];
        if (current > 0 && current < 10000 && Arrays.binarySearch(stops, current) < 0) return new long[0];
        // Exclude continuous integer ranges and gaps larger than a full stop.
        for (int i = 1; i < stops.length; i++) {
            double ratio = (double) stops[i] / stops[i - 1];
            if (ratio < 1.02 || ratio > 1.5) return new long[0];
        }
        return stops;
    }

    public static boolean autoIso(long value) {
        return value >= 0 && (value & 0x80000000L) != 0 && !NONE.equals(formatIso(value));
    }

    /** Dial entries for a parameter, preferring a verified lens scale over the reference table. */
    public static long[] dialValues(int code, long[] descriptor) {
        if (code == PROP_APERTURE) {
            long[] lens = apertureList(descriptor, -1);
            if (lens.length > 0) return lens;
        }
        long[] fixed = steppedTable(code);
        if (fixed != null) return fixed;
        if (descriptor == null || descriptor.length == 0) return new long[0];
        long[] tmp = new long[descriptor.length];
        int n = 0;
        for (long raw : descriptor) {
            if ((int) raw == -1 && code != PROP_ISO) continue;
            if (NONE.equals(format(code, raw))) continue;  // XApp skips unprintable entries
            tmp[n++] = raw;
        }
        return Arrays.stream(tmp, 0, n).distinct().toArray();
    }

    /** Signed-domain view used for comparison (exposure bias is a signed 16-bit value). */
    public static long canonical(int code, long raw) {
        if (code == PROP_ISO) return raw & 0x80FFFFFFL;
        return code == PROP_BIAS ? (short) (raw & 0xFFFF) : raw;
    }

    /**
     * Value axis XApp uses to pick the dial position of an arbitrary camera value: logarithmic for
     * aperture/ISO, signed log for shutter (slow seconds negative, 1/N positive), plain EV for bias.
     */
    private static double metric(int code, long raw) {
        if (code == PROP_BIAS) return canonical(code, raw) / 1000.0;
        if (code == PROP_SHUTTER) {
            int v = (int) raw;
            if (v < 0) {
                double t = (v & 0x7FFFFFFF) / 1000.0;
                return t > 0 ? Math.log(t) : Double.NEGATIVE_INFINITY;
            }
            return -Math.log(Math.max(v, 1) / 1000.0);
        }
        return Math.log(Math.max(raw, 1));
    }

    /** Index of the dial entry closest to a camera value (XApp h.t). */
    public static int dialIndexOf(int code, long raw, long[] values) {
        if (values == null || values.length == 0) return -1;
        long want = canonical(code, raw);
        for (int i = 0; i < values.length; i++) {
            if (canonical(code, values[i]) == want) return i;
        }
        int best = 0;
        double wantMetric = metric(code, raw);
        double bestDist = Double.MAX_VALUE;
        for (int i = 0; i < values.length; i++) {
            double d = Math.abs(metric(code, values[i]) - wantMetric);
            if (d < bestDist) { bestDist = d; best = i; }
        }
        return best;
    }

    /**
     * Parses the GetDevicePropDescAll (0x902B) payload as the remote app does: u32 count, then count
     * self-sized entries. Each entry: u32 length (including these 4 bytes), u16 code, u16 type, u8
     * flags, default value, current value, u8 kind, then either
     *   2: u16 count + count values, or
     *   1: start, end, step (inclusive arithmetic range, e.g. exposure bias).
     * Value width follows the type: 1 byte (1, 2), 2 bytes (3, 4), 4 bytes (5, 6), little-endian.
     * Unknown or truncated entries simply end the parse.
     */
    public static Map<Integer, Prop> parseDescriptors(byte[] data) {
        if (data == null || data.length < 4) return Collections.emptyMap();
        Map<Integer, Prop> out = new LinkedHashMap<>();
        int size = data.length;
        long count = Math.min(Ptp.u32(data, 0), 512);
        int of = 4;
        for (long i = 0; i < count && of + 4 <= size; i++) {
            long len = Ptp.u32(data, of);
            if (len < 9 || len > size - of) break;
            int end = (int) (of + len);
            int code = Ptp.u16(data, of + 4);
            int type = Ptp.u16(data, of + 6);
            int flags = data[of + 8] & 0xFF;
            int width = widthOf(type);
            long def = -1, cur = -1;
            long[] values = new long[0];
            int p = of + 9;
            if (width > 0 && p + 2 * width + 1 <= end) {
                def = read(data, p, type);
                p += width;
                cur = read(data, p, type);
                p += width;
                int kind = data[p] & 0xFF;
                p++;
                if (kind == 2 && p + 2 <= end) {
                    int n = Ptp.u16(data, p);
                    p += 2;
                    if (n <= 1024 && p + (long) n * width <= end) {
                        values = new long[n];
                        for (int k = 0; k < n; k++) values[k] = read(data, p + k * width, type);
                    }
                } else if (kind == 1 && p + 3L * width <= end) {
                    long start = read(data, p, type);
                    long stop = read(data, p + width, type);
                    long step = read(data, p + 2 * width, type);
                    values = range(start, stop, step);
                }
            }
            out.put(code, new Prop(code, type, flags, def, cur, values));
            of = end;
        }
        return out;
    }

    /** Standard 0x1014 contains a single descriptor without the Fuji count and size fields. */
    static Prop singleDescriptor(int code, byte[] payload) {
        if (payload == null || payload.length < 6 || payload.length > 8192) return null;
        byte[] wrapped = new byte[8 + payload.length];
        Ptp.putU32(wrapped, 0, 1);
        Ptp.putU32(wrapped, 4, payload.length + 4);
        System.arraycopy(payload, 0, wrapped, 8, payload.length);
        return parseDescriptors(wrapped).get(code);
    }

    private static long[] range(long start, long stop, long step) {
        if (step == 0) return new long[0];
        if (step < 0) { long t = start; start = stop; stop = t; step = -step; }
        if (stop < start) return new long[0];
        long n = (stop - start) / step + 1;
        if (n > 1024) return new long[0];
        long[] out = new long[(int) n];
        for (int k = 0; k < out.length; k++) out[k] = start + k * step;
        return out;
    }

    /** Reads a value as the unsigned bit pattern of its width, the domain {@link #normalize} keeps. */
    private static long read(byte[] d, int p, int type) {
        switch (widthOf(type)) {
            case 1: return d[p] & 0xFFL;
            case 2: return Ptp.u16(d, p);
            default: return Ptp.u32(d, p);
        }
    }

    /** Parses the 0xD212 state table: u16 count, then count pairs of {u16 code, u32 value}. */
    public static Map<Integer, Long> parseState(byte[] data) {
        Map<Integer, Long> out = new LinkedHashMap<>();
        if (data == null || data.length < 2) return out;
        int n = Ptp.u16(data, 0);
        int p = 2;
        for (int i = 0; i < n && p + 6 <= data.length; i++, p += 6) {
            out.put(Ptp.u16(data, p), Ptp.u32(data, p + 2));
        }
        return out;
    }

    // ---- display forms

    public static String format(int code, long raw) {
        switch (code) {
            case PROP_SHUTTER: return formatShutter(raw);
            case PROP_APERTURE: return formatAperture(raw);
            case PROP_ISO: return formatIso(raw);
            case PROP_BIAS: return formatBias(raw);
            case PROP_FILM: return formatFilm(raw);
            default: return raw < 0 ? NONE : Long.toString(raw);
        }
    }

    /**
     * Shutter label. Positive values are seconds x1000 ("2000" → "2″", "25000" → "25″"); values with
     * bit 31 set are fractions 1/(N/1000) ("0x80013880" → "1/80", 0x80000514 → "1/1.3"); 0 is auto,
     * -1 is "no value".
     */
    public static String formatShutter(long raw) {
        int v = (int) raw;
        if (v == 0) return AUTO;
        if (v == -1) return NONE;
        double s = (v & 0x7FFFFFFF) / 1000.0;
        if (v < 0) {
            if (s <= 1.0 || s > 200000.0) return NONE;
            if (s < 10.0 && s != Math.rint(s)) return "1/" + String.format(Locale.US, "%.1f", s);
            return "1/" + Math.round(s);
        }
        if (s <= 0 || s > 3600.0) return NONE;
        return (s == Math.rint(s) ? String.format(Locale.US, "%.0f", s) : String.format(Locale.US, "%.1f", s)) + "″";
    }

    public static String formatAperture(long raw) {
        int v = (int) raw;
        if (v <= 0 || v >= 10000) return NONE;
        return String.format(Locale.US, "f/%.1f", v / 100.0);
    }

    /** ISO label: plain number, "AUTO" for -1, or "AUTO≤N" when bit 31 marks an auto-ISO ceiling. */
    public static String formatIso(long raw) {
        int v = (int) raw;
        if (v == -1) return AUTO;
        long iso = v & 0xFFFFFF;
        if (iso < 25 || iso > 500000) return NONE;
        return v < 0 ? AUTO_MAX + iso : Long.toString(iso);
    }

    public static String formatBias(long raw) {
        short ev = (short) (raw & 0xFFFF);
        if (Math.abs(ev) > 5000) return NONE;
        if (ev == 0) return "0.0";
        return String.format(Locale.US, "%+.1f", ev / 1000.0);
    }

    public static String formatFilm(long v) {
        String name = filmName(v);
        return name != null ? name : (v < 0 ? NONE : Long.toString(v));
    }

    /** Camera name of an FP_FujiSim value, matching Exif.filmName / Films.icon; null when unknown. */
    public static String filmName(long v) {
        switch ((int) v) {
            case 1: return "Provia";
            case 2: return "Velvia";
            case 3: return "Astia";
            case 4: return "Pro Neg. Hi";
            case 5: return "Pro Neg. Std";
            case 6: return "Monocromo";
            case 7: return "Monocromo +Ye";
            case 8: return "Monocromo +R";
            case 9: return "Monocromo +G";
            case 10: return "Seppia";
            case 11: return "Classic Chrome";
            case 12: return "Acros";
            case 13: return "Acros +Ye";
            case 14: return "Acros +R";
            case 15: return "Acros +G";
            case 16: return "Eterna";
            case 17: return "Classic Neg.";
            case 18: return "Eterna Bleach Bypass";
            case 19: return "Nostalgic Neg.";
            case 20: return "Reala Ace";
            default: return null;
        }
    }

    private static String trim(double s) {
        String t = String.format(Locale.US, "%.1f", s);
        return t.endsWith(".0") ? t.substring(0, t.length() - 2) : t;
    }
}
