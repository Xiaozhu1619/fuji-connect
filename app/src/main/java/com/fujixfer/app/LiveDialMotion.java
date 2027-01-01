package com.fujixfer.app;

/** Positions are fractional stop indices. Both the pointer and every label start at viewport centre. */
final class LiveDialMotion {
    private LiveDialMotion() {}

    static float offset(int label, float position, float pitchPx) {
        return (label - position) * pitchPx;
    }

    static float drag(float position, float deltaPx, float pitchPx, int last) {
        return Math.max(0f, Math.min(last, position - deltaPx / pitchPx));
    }

    /** Project 105 ms of travel, ignoring release jitter and capping fast flicks at eight stops. */
    static int target(float position, float velocityPx, float pitchPx, int last) {
        float speed = -velocityPx / pitchPx;
        float coast = Math.abs(speed) < 3f ? 0f : Math.max(-8f, Math.min(8f, speed * 0.105f));
        return Math.max(0, Math.min(last, Math.round(position + coast)));
    }
}
