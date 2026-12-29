package com.fujixfer.app;

import com.fujixfer.core.CameraModels;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Presentation rules only. Never substitute this label for a BLE name, address, or SSID. */
final class DisplayNames {
    private static final Pattern MODEL = Pattern.compile(
        "GFX-?(?:100-?(?:S-?II|II|RF|S)?|50-?(?:S-?II|S|R))"
        + "|X-?(?:H2S|H[12]|HF1|PRO[123]|T30-?III|T30-?II|T(?:100|200|[1-6]0|[1-6])|"
        + "S(?:10|20)|M[15]|E[1-5]|A[1-7]|100-?(?:VI|V|F|T|S)?|10|20|30|70|Q[12])");
    static String galleryModel(String name) {
        String raw = name.toUpperCase(Locale.ROOT).replaceAll("[\\s_-]+", "-");
        Matcher m = MODEL.matcher(raw);
        if (!m.find()) return "FUJIFILM";
        String model = m.group();
        String key = CameraModels.matchModel(model);
        if (key != null) return CameraModels.displayName(key);
        return model.replaceFirst("^X-?(?=[A-Z])", "X-").replace("PRO", "Pro").replace("GFX-", "GFX");
    }

    private static final Pattern VERSION = Pattern.compile("^[vV]?(\\d{1,8})\\.(\\d{1,8})\\.(\\d{1,8})(?:\\+[-.a-zA-Z0-9]+)?$");
    static boolean newer(String latest, String installed) {
        Matcher a = VERSION.matcher(latest.trim()), b = VERSION.matcher(installed.trim());
        if (!a.matches() || !b.matches()) throw new IllegalArgumentException("Unexpected release tag");
        for (int i = 1; i <= 3; i++) {
            int diff = Integer.parseInt(a.group(i)) - Integer.parseInt(b.group(i));
            if (diff != 0) return diff > 0;
        }
        return false;
    }
}
