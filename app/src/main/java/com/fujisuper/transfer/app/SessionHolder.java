package com.fujisuper.transfer.app;

import android.content.Context;

import com.fujisuper.transfer.core.FujiClient;

/** Process-wide connection state shared by the activity, the live view and the download service. */
public final class SessionHolder {
    private SessionHolder() {}

    public static FujiClient client;
    public static CameraWifi wifi;
    public static GalleryRepo repo;
    public static String cameraSsid = "";
    public static Context appCtx;

    public static void init(Context ctx) {
        if (appCtx == null) appCtx = ctx.getApplicationContext();
        if (wifi == null) wifi = new CameraWifi(appCtx);
    }
}
