package com.fujisuper.transfer.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.widget.Toast;
import android.view.View;

import com.fujisuper.transfer.core.FujiClient;

import java.util.ArrayList;
import java.util.List;

/**
 * Native Android Activity for full-screen photo preview.
 * Opening uses Activity.startActivity() and closing uses Activity.finish() WITHOUT custom override animations,
 * so HarmonyOS / MIUI / ColorOS system transition engines handle open, close and edge-swipe predictive back natively.
 */
public final class PhotoViewerActivity extends Activity {
    private PhotoViewerView viewer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#08080A"));
        getWindow().setNavigationBarColor(Color.parseColor("#08080A"));

        Intent in = getIntent();
        long[] arr = in != null ? in.getLongArrayExtra("handles") : null;
        int pos = in != null ? in.getIntExtra("pos", 0) : 0;
        FujiClient c = SessionHolder.client;
        if (arr == null || arr.length == 0 || c == null) {
            finish();
            return;
        }
        List<Long> handles = new ArrayList<>(arr.length);
        for (long h : arr) handles.add(h);

        viewer = new PhotoViewerView(this, c, SessionHolder.repo, handles, pos, new PhotoViewerView.Callback() {
            @Override public void onRequestCloseViewer() {
                // Pure framework call; system plays its own default close transition
                finish();
            }

            @Override public void onSaveOriginal(long handle) {
                FujiClient cur = SessionHolder.client;
                if (cur == null || cur.state() != FujiClient.State.GALLERY) {
                    toast(PhotoViewerActivity.this, "相机连接已断开，请重新连接后再下载");
                    return;
                }
                if (DownloadManager.get().isActive()) {
                    toast(PhotoViewerActivity.this, "正在传输其它照片，请稍候再试");
                    return;
                }
                List<Long> one = new ArrayList<>();
                one.add(handle);
                DownloadManager.get().start(one);
                toast(PhotoViewerActivity.this, "已开始下载原图，完成后自动保存到系统相册");
            }
        });
        setContentView(viewer);
    }

    @Override
    public void finish() {
        if (viewer != null) viewer.close();
        super.finish();
    }

    @Override
    protected void onDestroy() {
        if (viewer != null) viewer.close();
        super.onDestroy();
    }

    private static void toast(android.content.Context ctx, String s) {
        Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show();
    }
}
