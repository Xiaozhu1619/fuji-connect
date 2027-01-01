package com.fujixfer.app;

import java.util.Arrays;

public final class PermissionPlanTest {
    public static void main(String[] args) {
        String fine = "android.permission.ACCESS_FINE_LOCATION";
        String coarse = "android.permission.ACCESS_COARSE_LOCATION";
        String read = "android.permission.READ_MEDIA_IMAGES";
        String partial = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED";
        for (int sdk = 29; sdk <= 37; sdk++) {
            PermissionPlan plan = new PermissionPlan(sdk);
            assert plan.getNearby().isEmpty() == (sdk < 31);
            assert plan.getConnection().contains(fine) == (sdk < 33);
            assert plan.getNotifications().isEmpty() == (sdk < 33);
            assert plan.getPhotos().contains(read) == (sdk >= 33);
            assert plan.getPhotos().contains(partial) == (sdk >= 34);
            assert plan.getPhotos().contains("android.permission.READ_EXTERNAL_STORAGE") == (sdk <= 32);
            assert plan.pending(plan.getLocation(), coarse::equals).equals(Arrays.asList(coarse, fine));
            assert plan.pending(plan.getLocation(), fine::equals).equals(Arrays.asList(coarse, fine));
            assert plan.pending(plan.getPhotos(), partial::equals).isEmpty() == (sdk >= 34);
            assert plan.pending(plan.getConnection(), p -> true).isEmpty();
            assert plan.pending(plan.getConnection(), p -> false).equals(plan.getConnection());
            assert !plan.getConnection().contains(read);
        }
        System.out.println("PermissionPlanTest passed");
    }
}
