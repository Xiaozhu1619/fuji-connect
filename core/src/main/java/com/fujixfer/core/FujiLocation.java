package com.fujixfer.core;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;

/** Fujifilm Current Location service. This path never requests camera functions or Wi-Fi. */
public final class FujiLocation {
    private FujiLocation() {}

    public static final String SERVICE = "3B46EC2B-48BA-41FD-B1B8-ED860B60D22B";
    public static final String LOCATION_AND_SPEED = "0F36EC14-29E5-411A-A1B6-64EE8383F090";

    public static boolean supported(GattLink link) {
        return link.has(SERVICE, LOCATION_AND_SPEED);
    }

    public static boolean enabled(GattLink link) throws IOException {
        if (!link.has(FujiBle.SVC_CAMERA_SETTING, FujiBle.CH_LOCATION_SYNC_SETTING)) return true;
        byte[] setting = link.read(FujiBle.SVC_CAMERA_SETTING, FujiBle.CH_LOCATION_SYNC_SETTING);
        return setting.length > 0 && setting[0] == 1;
    }

    public static boolean usable(double lat, double lon, float accuracy, long ageMs) {
        return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180 && !(lat == 0 && lon == 0)
                && accuracy > 0 && accuracy <= 100 && ageMs >= 0 && ageMs <= 60_000;
    }

    public static void send(GattLink link, double lat, double lon, double altitude, float speed,
                            long fixTimeMs) throws IOException {
        if (!(lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180) || (lat == 0 && lon == 0)
                || !Double.isFinite(altitude) || !Float.isFinite(speed) || speed < 0 || fixTimeMs <= 0)
            throw new IllegalArgumentException("Invalid location");
        ZonedDateTime utc = Instant.ofEpochMilli(fixTimeMs).atZone(ZoneOffset.UTC);
        byte[] packet = ByteBuffer.allocate(23).order(ByteOrder.LITTLE_ENDIAN)
                .putInt((int) Math.round(lat * 1e7)).putInt((int) Math.round(lon * 1e7))
                .putInt((int) Math.round(altitude)).putInt(Math.round(speed * 100))
                .putShort((short) utc.getYear()).put((byte) utc.getMonthValue()).put((byte) utc.getDayOfMonth())
                .put((byte) utc.getHour()).put((byte) utc.getMinute()).put((byte) utc.getSecond()).array();
        link.write(SERVICE, LOCATION_AND_SPEED, packet);
    }
}
