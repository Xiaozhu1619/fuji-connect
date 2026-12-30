package com.fujixfer.app;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.Locale;

/** Only the fields printed on the frame. Never use the file date as a capture date. */
final class FrameCaption {
    final String camera, lens, exposure, time, day, location, modelName;
    final boolean fuji;

    FrameCaption(String make, String model, String lens, double focal, double aperture,
                 double seconds, int iso, String date) {
        this(make, model, lens, focal, aperture, seconds, iso, date, null);
    }

    FrameCaption(String make, String model, String lens, double focal, double aperture,
                 double seconds, int iso, String date, double[] gps) {
        location = coordinates(gps);
        make = clean(make);
        model = clean(model);
        camera = model.regionMatches(true, 0, make, 0, make.length()) ? model : (make + " " + model).trim();
        fuji = camera.regionMatches(true, 0, "FUJIFILM", 0, 8);
        modelName = fuji ? model.replaceFirst("(?i)^FUJIFILM\\s*", "") : camera;
        this.lens = clean(lens);
        ArrayList<String> parts = new ArrayList<>();
        if (focal > 0 && focal < 100000) parts.add(number(focal) + "mm");
        if (aperture > 0 && aperture < 1000) parts.add("ƒ/" + number(aperture));
        if (seconds >= 0.000001 && seconds < 86400) {
            double reciprocal = 1 / seconds;
            boolean fraction = seconds <= 0.5 && Math.abs(reciprocal - Math.round(reciprocal)) < .02;
            parts.add(fraction || seconds < .1 ? "1/" + Math.round(reciprocal) + "s" : number(seconds) + "s");
        }
        if (iso > 0 && iso != 65535 && iso < 10000000) parts.add("ISO " + iso);
        exposure = String.join("   ", parts);
        time = captureTime(date);
        day = time.isEmpty() ? "" : time.substring(0, 10);
    }

    static String coordinates(double[] gps) {
        if (gps == null || gps.length < 2 || !Double.isFinite(gps[0]) || !Double.isFinite(gps[1])
                || Math.abs(gps[0]) > 90 || Math.abs(gps[1]) > 180) return "";
        return String.format(Locale.ROOT, "%.4f°%s  %.4f°%s", Math.abs(gps[0]), gps[0] < 0 ? "S" : "N",
                Math.abs(gps[1]), gps[1] < 0 ? "W" : "E");
    }

    private static String clean(String s) {
        if (s == null) return "";
        String text = s.replaceAll("[\\p{Cntrl}\\s]+", " ").trim();
        if (text.equals("-") || text.equalsIgnoreCase("unknown") || text.equalsIgnoreCase("n/a")) return "";
        return text.length() > 42 ? text.substring(0, 41) + "…" : text;
    }

    private static String number(double n) {
        return String.format(Locale.ROOT, "%.2f", n).replaceFirst("\\.?0+$", "");
    }

    private static String captureTime(String date) {
        if (date == null) return "";
        try {
            return LocalDateTime.parse(date.trim(), DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", Locale.ROOT)
                    .withResolverStyle(ResolverStyle.STRICT)).format(DateTimeFormatter.ofPattern("uuuu.MM.dd  HH:mm", Locale.ROOT));
        } catch (DateTimeParseException ignored) {
            return "";
        }
    }
}
