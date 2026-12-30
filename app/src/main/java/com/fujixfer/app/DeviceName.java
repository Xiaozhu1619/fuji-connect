package com.fujixfer.app;

final class DeviceName {
    static final int LIMIT = 26;

    static boolean valid(String text) {
        return text != null && text.length() <= LIMIT && text.matches("[A-Za-z0-9.-]+");
    }

    static String fromModel(String model) {
        String name = model.replaceAll("[^A-Za-z0-9.-]+", "-").replaceAll("^-+|-+$", "");
        return name.isEmpty() ? "Android" : name.substring(0, Math.min(name.length(), LIMIT));
    }
}
