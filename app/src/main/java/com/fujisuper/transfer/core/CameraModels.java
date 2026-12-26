package com.fujisuper.transfer.core;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure-Java read-only camera model classifier for UI artwork selection.
 * Never touches pairing, BLE, Wi-Fi or PTP state; only matches model keywords in strings the app already has
 * (BLE device name such as "203DX-H2-203D", PTP camera name, Wi-Fi SSID).
 */
public final class CameraModels {
    private CameraModels() {}

    private static final class Rule {
        final String key;
        final Pattern pattern;
        Rule(String key, String regex) {
            this.key = key;
            this.pattern = Pattern.compile(regex);
        }
    }

    // Checked top-to-bottom: specific/longer names BEFORE their shorter prefixes.
    private static final Rule[] RULES = {
        new Rule("gfx100rf",   "GFX-?100-?RF(?![A-Z0-9])"),
        new Rule("gfx100s_ii", "GFX-?100-?S-?II(?![A-Z0-9])"),
        new Rule("gfx100_ii",  "GFX-?100-?II(?![A-Z0-9])"),
        new Rule("gfx100s",    "GFX-?100-?S(?![A-Z0-9])"),
        new Rule("gfx100",     "GFX-?100(?![A-Z0-9])"),
        new Rule("gfx50s_ii",  "GFX-?50-?S-?II(?![A-Z0-9])"),

        new Rule("x_h2s",      "X-?H2S(?![A-Z0-9])"),
        new Rule("x_h2",       "X-?H2(?![A-Z0-9])"),
        new Rule("x_h1",       "X-?H1(?![A-Z0-9])"),

        new Rule("x_t30_iii",  "X-?T30-?III(?![A-Z0-9])"),
        new Rule("x_t30_ii",   "X-?T30-?II(?![A-Z0-9])"),
        new Rule("x_t30",      "X-?T30(?![A-Z0-9])"),
        new Rule("x_t50",      "X-?T50(?![A-Z0-9])"),
        new Rule("x_t6",       "X-?T6(?![A-Z0-9])"),
        new Rule("x_t5",       "X-?T5(?![A-Z0-9])"),
        new Rule("x_t4",       "X-?T4(?![A-Z0-9])"),
        new Rule("x_t3",       "X-?T3(?![A-Z0-9])"),

        new Rule("x_s20",      "X-?S20(?![A-Z0-9])"),
        new Rule("x_m5",       "X-?M5(?![A-Z0-9])"),
        new Rule("x_e5",       "X-?E5(?![A-Z0-9])"),
        new Rule("x_e4",       "X-?E4(?![A-Z0-9])"),
        new Rule("x_e3",       "X-?E3(?![A-Z0-9])"),
        new Rule("x_pro3",     "X-?PRO3(?![A-Z0-9])"),
        new Rule("x_pro2",     "X-?PRO2(?![A-Z0-9])"),
        new Rule("x100vi",     "X-?100-?VI(?![A-Z0-9])"),
        new Rule("x100v",      "X-?100-?V(?![A-Z0-9])"),
        new Rule("x_a7",       "X-?A7(?![A-Z0-9])"),
        new Rule("x_a5",       "X-?A5(?![A-Z0-9])"),
        new Rule("x_hf1",      "(?:X-?HF1|X-?HALF)(?![A-Z0-9])")
    };

    /** Returns internal artwork key (e.g. "x_h2", "x_t5") or null when unrecognized. */
    public static String matchModel(String... candidates) {
        if (candidates == null) return null;
        for (String raw : candidates) {
            if (raw == null || raw.isEmpty()) continue;
            String norm = raw.toUpperCase(Locale.ROOT)
                    .replace('　', ' ')
                    .replaceAll("[\\s_]+", "-")
                    .replaceAll("-{2,}", "-");
            for (Rule r : RULES) {
                if (r.pattern.matcher(norm).find()) return r.key;
            }
        }
        return null;
    }

    /** Official marketing model name for a key, used for display labels. */
    public static String displayName(String key) {
        if (key == null) return "X-H2";
        switch (key) {
            case "x_h1": return "X-H1";
            case "x_h2": return "X-H2";
            case "x_h2s": return "X-H2S";
            case "x_t3": return "X-T3";
            case "x_t4": return "X-T4";
            case "x_t5": return "X-T5";
            case "x_t6": return "X-T6";
            case "x_t50": return "X-T50";
            case "x_t30": return "X-T30";
            case "x_t30_ii": return "X-T30 II";
            case "x_t30_iii": return "X-T30 III";
            case "x_s20": return "X-S20";
            case "x_m5": return "X-M5";
            case "x_e3": return "X-E3";
            case "x_e4": return "X-E4";
            case "x_e5": return "X-E5";
            case "x_pro2": return "X-Pro2";
            case "x_pro3": return "X-Pro3";
            case "x100v": return "X100V";
            case "x100vi": return "X100VI";
            case "x_a5": return "X-A5";
            case "x_a7": return "X-A7";
            case "x_hf1": return "X half";
            case "gfx100": return "GFX100";
            case "gfx100_ii": return "GFX100 II";
            case "gfx100s": return "GFX100S";
            case "gfx100s_ii": return "GFX100S II";
            case "gfx50s_ii": return "GFX50S II";
            case "gfx100rf": return "GFX100RF";
            default: return "X-H2";
        }
    }
}
