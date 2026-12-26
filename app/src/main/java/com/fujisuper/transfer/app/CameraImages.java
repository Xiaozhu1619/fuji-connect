package com.fujisuper.transfer.app;

import com.fujisuper.transfer.R;
import com.fujisuper.transfer.core.CameraModels;

/** Maps read-only camera model identifiers to bundled official product cutouts (UI artwork only). */
public final class CameraImages {
    private CameraImages() {}

    public static int drawableForKey(String key) {
        if (key == null) return R.drawable.cam_x_h2;
        switch (key) {
            case "x_h1": return R.drawable.cam_x_h1;
            case "x_h2": return R.drawable.cam_x_h2;
            case "x_h2s": return R.drawable.cam_x_h2s;
            case "x_t3": return R.drawable.cam_x_t3;
            case "x_t4": return R.drawable.cam_x_t4;
            case "x_t5": return R.drawable.cam_x_t5;
            case "x_t6": return R.drawable.cam_x_t6;
            case "x_t50": return R.drawable.cam_x_t50;
            case "x_t30": return R.drawable.cam_x_t30;
            case "x_t30_ii": return R.drawable.cam_x_t30_ii;
            case "x_t30_iii": return R.drawable.cam_x_t30_iii;
            case "x_s20": return R.drawable.cam_x_s20;
            case "x_m5": return R.drawable.cam_x_m5;
            case "x_e3": return R.drawable.cam_x_e3;
            case "x_e4": return R.drawable.cam_x_e4;
            case "x_e5": return R.drawable.cam_x_e5;
            case "x_pro2": return R.drawable.cam_x_pro2;
            case "x_pro3": return R.drawable.cam_x_pro3;
            case "x100v": return R.drawable.cam_x100v;
            case "x100vi": return R.drawable.cam_x100vi;
            case "x_a5": return R.drawable.cam_x_a5;
            case "x_a7": return R.drawable.cam_x_a7;
            case "x_hf1": return R.drawable.cam_x_hf1;
            case "gfx100": return R.drawable.cam_gfx100;
            case "gfx100_ii": return R.drawable.cam_gfx100_ii;
            case "gfx100s": return R.drawable.cam_gfx100s;
            case "gfx100s_ii": return R.drawable.cam_gfx100s_ii;
            case "gfx50s_ii": return R.drawable.cam_gfx50s_ii;
            case "gfx100rf": return R.drawable.cam_gfx100rf;
            default: return R.drawable.cam_x_h2;
        }
    }

    /** Resolves best matching artwork from candidate strings (first recognizable candidate wins). */
    public static int resolveDrawable(String... candidates) {
        return drawableForKey(CameraModels.matchModel(candidates));
    }

    public static String resolveDisplayName(String... candidates) {
        String key = CameraModels.matchModel(candidates);
        return key != null ? CameraModels.displayName(key) : null;
    }
}
