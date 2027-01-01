package com.fujixfer.app;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

public final class FootprintsTest {
    public static void main(String[] args) {
        String wifi = "DSCF0001.JPG|20240229T100000";
        String usb = "usb:8:1:" + wifi;
        String old = "DSCF0002.JPG|20240110T080000";
        Meta point = new Meta(33.0, 118.0, null, 1);
        var data = new LinkedHashMap<String, Meta>();
        data.put(wifi, point);
        data.put(usb, point);
        data.put(old, point);
        data.put("unknown|20240230", point);
        data.put("missing|", new Meta(Double.NaN, 120, null, 1));
        data.put("empty|20240301", new Meta(0, 0, null, 1));

        Footprints journal = new Footprints(data, Set.of(usb));
        if (journal.getPoints().size() != 3 ||
                !List.copyOf(journal.getDays().keySet()).equals(List.of("20240229", "20240110")))
            throw new AssertionError("Keep history, drop invalid GPS and count real dates only");
        if (!journal.onDay("20240229").get(0).getFirst().equals(usb) ||
                !journal.available(Set.of(usb, old)).equals(Set.of(usb)))
            throw new AssertionError("Open only current album photos");
        data.put("usb:9:2:" + wifi, new Meta(34.0, 119.0, null, 1));
        Footprints offline = new Footprints(data, Set.of());
        if (offline.onDay("20240229").size() != 2 || !offline.available(Set.of(old)).isEmpty())
            throw new AssertionError("Keep distinct locations even without an album");
        if (!journal.getHasAlbumLocation() || offline.getHasAlbumLocation())
            throw new AssertionError("Separate connected album from historical GPS");
        String district = Footprints.Companion.district("南京市", null, "玄武区", "江苏省");
        if (!district.equals("南京市 · 玄武区") ||
                !Footprints.Companion.district("北京市", "朝阳区", "望京街道", "北京市").equals("北京市 · 朝阳区"))
            throw new AssertionError("Prefer district over street");
        var names = java.util.Map.of(Footprints.Companion.cell(point), district);
        var areas = offline.areas(names);
        if (areas.size() != 2 || !areas.get(0).getName().equals(district) || areas.get(0).getCount() != 3 ||
                areas.get(0).getUndated() != 1 || areas.get(1).getCount() != 1 ||
                !areas.get(0).getDays().equals(java.util.Map.of("20240229", 1, "20240110", 1)) ||
                !areas.get(1).getName().isEmpty())
            throw new AssertionError("Count dates within district and retain unresolved coordinates");
        System.out.println("Footprints OK");
    }
}
