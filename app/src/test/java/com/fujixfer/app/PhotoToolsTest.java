package com.fujixfer.app;

public final class PhotoToolsTest {
    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }

    public static void main(String[] args) {
        String max = "Fuji-Phone.1234567890ABCDE";
        check(DeviceName.valid(max) && !DeviceName.valid(max + "1"), "26 character boundary");
        for (String bad : new String[]{"", " ", "Foo Bar", "相机", "my_phone", "a/b", "X\n", "é", "１２"})
            check(!DeviceName.valid(bad), "invalid name " + bad);
        check(DeviceName.fromModel("Pixel 9 Pro").equals("Pixel-9-Pro"), "normalize spaces");
        check(DeviceName.fromModel("测试").equals("Android"), "empty fallback");
        check(DeviceName.fromModel(max + "123").equals(max), "long model");

        FrameCaption cap = new FrameCaption("FUJIFILM", "X-H2", "XF35mmF1.4 R", 35, 1.4,
                1.0 / 250, 160, "2024:02:29 17:42:19");
        check(cap.camera.equals("FUJIFILM X-H2"), "make and model");
        check(cap.fuji && cap.modelName.equals("X-H2"), "wordmark followed by model");
        check(cap.exposure.equals("35mm   ƒ/1.4   1/250s   ISO 160"), "exposure");
        check(cap.time.equals("2024.02.29  17:42"), "local capture time");
        check(cap.location.isEmpty(), "missing GPS");
        check(FrameCaption.coordinates(new double[]{31.2304, 121.4737}).equals("31.2304°N  121.4737°E"),
                "north-east coordinates");
        check(FrameCaption.coordinates(new double[]{-12.25, -43.5}).equals("12.2500°S  43.5000°W"),
                "south-west coordinates");
        for (double[] invalid : new double[][]{{}, {91, 0}, {20, -181}, {Double.NaN, 12}, {1, Double.POSITIVE_INFINITY}})
            check(FrameCaption.coordinates(invalid).isEmpty(), "malformed GPS");
        FrameCaption partial = new FrameCaption("Fujifilm", "FUJIFILM X-T5", null, 100, 0, 2.5,
                0, "2023:02:29 00:00:00");
        check(partial.camera.equals("FUJIFILM X-T5"), "avoid duplicate make");
        check(partial.fuji && partial.modelName.equals("X-T5"), "strip repeated make from logo row");
        FrameCaption other = new FrameCaption("Other", "X1", null, 0, 0, 0, 0, null);
        check(!other.fuji && other.modelName.equals("Other X1"), "preserve other makes");
        check(partial.exposure.equals("100mm   2.5s"), "long exposure, missing tags");
        check(partial.time.isEmpty(), "invalid date");
        check(new FrameCaption(null, null, null, 0, 0, .4, 0, null).exposure.equals("0.4s"),
                "do not round a fractional shutter time to 1/3s");
        FrameCaption empty = new FrameCaption(null, null, null, Double.NaN, 0, -1, -1, null);
        check(empty.camera.isEmpty() && empty.lens.isEmpty() && empty.exposure.isEmpty()
                && empty.time.isEmpty(), "no invented metadata");
        check(cap.day.equals("2024.02.29") && partial.day.isEmpty() && empty.day.isEmpty(), "date-only precision");
        for (int mask = 0; mask < 16; mask++) {
            FrameCaption fields = new FrameCaption(null, null, null,
                    (mask & 1) == 0 ? 0 : 35, (mask & 2) == 0 ? 0 : 1.4,
                    (mask & 4) == 0 ? 0 : .004, (mask & 8) == 0 ? 0 : 160, null);
            String[] labels = {"35mm", "ƒ/1.4", "1/250s", "ISO 160"};
            java.util.List<String> expected = new java.util.ArrayList<>();
            for (int bit = 0; bit < labels.length; bit++) if ((mask & (1 << bit)) != 0) expected.add(labels[bit]);
            check(fields.exposure.equals(String.join("   ", expected)), "missing EXIF combination " + mask);
        }
        FrameCaption unknown = new FrameCaption("Unknown", "N/A", "-", 0, 0, 0, 65535, null);
        check(unknown.camera.isEmpty() && unknown.lens.isEmpty() && unknown.exposure.isEmpty(), "skip placeholders");
        System.out.println("Device name and frame caption checks passed");
    }
}
