package com.fujixfer.app;




public final class DisplayNamesTest {
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    public static void main(String[] args) throws Exception {
        String[][] names = {
            {"ABCDX-H2", "X-H2"}, {"1234X-T5", "X-T5"}, {"X-H2ABCD", "X-H2"},
            {"FUJIFILM X-H2S-1234", "X-H2S"}, {"x-t30 ii", "X-T30 II"},
            {"GFX100S II", "GFX100S II"}, {"X100VI-ABCD", "X100VI"},
            {"X-T200", "X-T200"}, {"abcd", "FUJIFILM"}
        };
        for (String[] test : names) check(test[1].equals(DisplayNames.galleryModel(test[0])), test[0]);
        check(DisplayNames.newer("v1.0.21", "1.0.9"), "numeric comparison");
        check(DisplayNames.newer("v1.1.0", "1.0.21"), "minor");
        check(DisplayNames.newer("2.0.0", "1.10.21"), "major");
        check(!DisplayNames.newer("v1.0.0", "1.0.21"), "older public release");
        check(!DisplayNames.newer("1.0.21", "1.0.21"), "same version");
        try {
            DisplayNames.newer("unknown", "1.0.21");
            throw new AssertionError("invalid tag");
        } catch (IllegalArgumentException expected) { }
        System.out.println("Display checks passed");
    }
}
