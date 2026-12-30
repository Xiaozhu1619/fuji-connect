package com.fujixfer.app;

import com.fujixfer.core.ObjectInfo;

public final class UsbThumbQueueTest {
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    public static void main(String[] args) {
        UsbThumbQueue<Integer> queue = new UsbThumbQueue<>();
        ObjectInfo jpg = new ObjectInfo(1, 1, 0x3801, 200, "PHOTO.JPG", "20261230", 640, 480);
        ObjectInfo mov = new ObjectInfo(2, 1, 0x300D, 500, "VIDEO.MOV", "20261230", 640, 480);
        for (int i = 0; i < 48; i++) queue.retain("tile" + i, i);
        for (int i = 0; i < 48; i++) check(queue.picture("tile" + i) == i, "visible picture lost");
        queue.retain("pair", null);
        queue.retain("pair", null);
        queue.show("pair", 1);
        queue.defer("pair", jpg);
        queue.defer("pair", jpg);
        check(!queue.release("pair") && queue.picture("pair") == 1, "JPG and RAF share a request");
        queue.retain("video", null);
        queue.defer("video", mov);
        check(queue.next() == mov && queue.next() == jpg && !queue.pending(), "poster before sharpening, no duplicates");
        queue.show("pair", null);
        check(queue.picture("pair") == 1, "retain first image on failed upgrade");
        queue.show("pair", 2);
        check(queue.picture("pair") == 2, "replace without placeholder");
        queue.defer("pair", jpg);
        check(queue.release("pair") && !queue.pending() && !queue.defer("pair", jpg), "cancel offscreen work");
        queue.defer("video", mov);
        queue.clear();
        check(!queue.visible("video") && queue.picture("tile0") == null && !queue.pending(), "clear on unplug");
        System.out.println("USB visible tile and upgrade queue checks passed");
    }
}
