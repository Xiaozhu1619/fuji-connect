package com.fujisuper.transfer.core;

/** JVM checks for UI model-artwork matching (no Android runtime needed). */
public final class ModelSelfTest {
    public static void main(String[] args) {
        Object[][] cases = {
            {"203DX-H2-203D", "x_h2"}, {"203DX-H2S-99D", "x_h2s"},
            {"FUJIFILM-X-H2-1234", "x_h2"}, {"X-H1", "x_h1"},
            {"X-T3", "x_t3"}, {"X-T30", "x_t30"},
            {"FUJIFILM-X-T30-1234", "x_t30"}, {"X-T5_1234", "x_t5"},
            {"X-T30 II", "x_t30_ii"}, {"X-T30 III", "x_t30_iii"},
            {"X-T4", "x_t4"}, {"X-T5", "x_t5"}, {"X-T50", "x_t50"}, {"X-T6", "x_t6"},
            {"FUJIFILM X100VI", "x100vi"}, {"FUJIFILM X100V", "x100v"},
            {"X-Pro3", "x_pro3"}, {"X-Pro2", "x_pro2"},
            {"X-S20", "x_s20"}, {"X-M5", "x_m5"},
            {"X-E3", "x_e3"}, {"X-E4", "x_e4"}, {"X-E5", "x_e5"},
            {"X-A5", "x_a5"}, {"X-A7", "x_a7"}, {"X half", "x_hf1"},
            {"GFX100 II", "gfx100_ii"}, {"GFX100S II", "gfx100s_ii"}, {"GFX100S", "gfx100s"},
            {"GFX100", "gfx100"}, {"GFX50S II", "gfx50s_ii"}, {"GFX100RF", "gfx100rf"}
        };
        int pass = 0;
        for (Object[] c : cases) {
            String got = CameraModels.matchModel((String) c[0], "fallback");
            if (c[1].equals(got)) pass++;
            else System.out.println("FAIL: " + c[0] + " -> " + got + " expected " + c[1]);
        }
        String multi = CameraModels.matchModel("", null, "unknown", "FUJIFILM X-T5");
        System.out.println("ModelSelfTest passed " + pass + "/" + cases.length);
        if (pass != cases.length || !"x_t5".equals(multi)) System.exit(1);
    }
}
