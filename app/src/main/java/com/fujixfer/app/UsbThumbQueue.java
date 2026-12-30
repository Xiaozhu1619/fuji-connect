package com.fujixfer.app;

import com.fujixfer.core.ObjectInfo;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Visible USB tiles own their displayed image independently of the bounded disk/memory cache.
 * The grid, viewer strip and JPG/RAF pair can share the same key. */
final class UsbThumbQueue<T> {
    private static final class Tile<T> {
        int references;
        T picture;
    }

    private final Map<String, Tile<T>> visible = new HashMap<>();
    private final LinkedHashMap<String, ObjectInfo> upgrades = new LinkedHashMap<>();

    synchronized void retain(String key, T initial) {
        Tile<T> tile = visible.computeIfAbsent(key, k -> new Tile<>());
        tile.references++;
        if (tile.picture == null) tile.picture = initial;
    }

    synchronized boolean release(String key) {
        Tile<T> tile = visible.get(key);
        if (tile != null && --tile.references > 0) return false;
        visible.remove(key);
        upgrades.remove(key);
        return true;
    }

    synchronized boolean visible(String key) { return visible.containsKey(key); }

    synchronized T picture(String key) {
        Tile<T> tile = visible.get(key);
        return tile == null ? null : tile.picture;
    }

    synchronized void show(String key, T picture) {
        Tile<T> tile = visible.get(key);
        if (tile != null && picture != null) tile.picture = picture;
    }

    synchronized boolean defer(String key, ObjectInfo item) {
        if (!visible.containsKey(key)) return false;
        upgrades.put(key, item);
        return true;
    }

    synchronized boolean pending() { return !upgrades.isEmpty(); }

    synchronized ObjectInfo next() {
        if (upgrades.isEmpty()) return null;
        // Fill empty cells (especially MOV posters) before sharpening existing photos.
        String first = upgrades.keySet().iterator().next();
        for (String key : upgrades.keySet()) {
            if (visible.get(key).picture == null) {
                first = key;
                break;
            }
        }
        return upgrades.remove(first);
    }

    synchronized void clear() {
        visible.clear();
        upgrades.clear();
    }
}
