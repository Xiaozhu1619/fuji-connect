package com.fujixfer.app;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.List;
import java.util.ArrayList;

/** Only real, populated camera days participate in navigation and selection. */
final class PhotoDates {
    final NavigableMap<String, Integer> days = new TreeMap<>();
    final List<String> months = new ArrayList<>();

    PhotoDates(Iterable<String> captures) {
        for (String capture : captures) {
            if (capture == null || capture.length() < 8) continue;
            String day = capture.substring(0, 8);
            days.merge(day, 1, Integer::sum);
        }
        days.keySet().removeIf(day -> {
            try {
                return LocalDate.parse(day, DateTimeFormatter.BASIC_ISO_DATE).getYear() <= 0;
            } catch (DateTimeParseException invalid) {
                return true;
            }
        });
        for (String day : days.keySet()) {
            String month = day.substring(0, 6);
            if (months.isEmpty() || !months.get(months.size() - 1).equals(month)) months.add(month);
        }
    }

    String[] range(String from, String to) {
        String first = days.ceilingKey(from);
        String last = days.floorKey(to);
        return first == null || last == null || first.compareTo(last) > 0 ? null : new String[]{first, last};
    }
}
