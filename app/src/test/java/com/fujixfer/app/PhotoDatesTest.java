package com.fujixfer.app;

import java.util.Arrays;
import java.util.List;

public final class PhotoDatesTest {
    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
    }
    public static void main(String[] args) {
        PhotoDates dates = new PhotoDates(Arrays.asList("20260102T123400", "20240229", "20260107",
                "20260102T081212", "20230229", "20260031", "00000000", "unknown", "", null));
        check(dates.months.equals(List.of("202402", "202601")), "skip empty months and invalid dates");
        check(dates.days.get("20260102") == 2, "per-day count");
        check(!dates.days.containsKey("20260103"), "empty day disabled");
        check(Arrays.equals(dates.range("20260101", "20260131"), new String[]{"20260102","20260107"}), "whole month");
        check(Arrays.equals(dates.range("20240220", "20260106"), new String[]{"20240229","20260102"}), "cross year");
        check(Arrays.equals(dates.range("20260103", "20260107"), new String[]{"20260107","20260107"}), "one day");
        check(dates.range("20240201", "20240228") == null, "empty range");
        check(new PhotoDates(List.of()).range("20260101","20260228") == null, "empty album");
        System.out.println("8 photo date checks passed");
    }
}
