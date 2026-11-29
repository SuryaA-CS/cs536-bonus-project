package edu.purdue.cs536.sgai.common;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Random;
import org.junit.Test;

public class ViewChangeDetectorTest {
    private static final int N = ViewChangeDetector.W * ViewChangeDetector.H;

    /** A textured "scene" (deterministic per seed). */
    private static int[] scene(long seed) {
        Random r = new Random(seed);
        int[] t = new int[N];
        for (int i = 0; i < N; i++) t[i] = 40 + r.nextInt(180);
        return t;
    }

    /** The same scene with small camera noise. */
    private static int[] noisy(int[] base, long seed) {
        Random r = new Random(seed);
        int[] t = base.clone();
        for (int i = 0; i < N; i++) t[i] = Math.max(0, Math.min(255, t[i] + r.nextInt(5) - 2));
        return t;
    }

    /** Feeds frames of one scene every 100 ms; returns the time of the first trigger, or -1. */
    private static long hold(ViewChangeDetector d, int[] scene, long from, long durationMs) {
        for (long t = from; t < from + durationMs; t += 100) {
            if (d.onFrame(noisy(scene, t), t)) return t;
        }
        return -1;
    }

    @Test
    public void snapsOnceTheViewIsSteady() {
        ViewChangeDetector d = new ViewChangeDetector();
        long t = hold(d, scene(1), 0, 3000);
        assertTrue("should trigger after ~1 s steady", t >= ViewChangeDetector.STABLE_MS && t < 2000);
    }

    @Test
    public void sameSceneOnlyRechecksWithBackoff() {
        ViewChangeDetector d = new ViewChangeDetector();
        int[] slide = scene(1);
        long t = hold(d, slide, 0, 3000);
        d.snapped(t);
        // Nothing before the first recheck, then rechecks at growing intervals.
        long gap = ViewChangeDetector.RECHECK_MS;
        for (int i = 0; i < 4; i++) {
            long next = hold(d, slide, t + 100, 60_000);
            assertTrue("recheck " + i + " after " + (next - t), next >= t + gap && next < t + gap + 1000);
            d.snapped(next);
            t = next;
            gap = Math.min(gap * 2, ViewChangeDetector.MAX_RECHECK_MS);
        }
    }

    @Test
    public void changeAfterRechecksResetsBackoff() {
        ViewChangeDetector d = new ViewChangeDetector();
        long t = hold(d, scene(1), 0, 3000);
        d.snapped(t);
        t = hold(d, scene(1), t + 100, 60_000); // a recheck: next one would wait 16 s
        d.snapped(t);
        t = hold(d, scene(2), t + 100, 60_000); // a real change
        d.snapped(t);
        long next = hold(d, scene(2), t + 100, 60_000);
        assertTrue(next - t < ViewChangeDetector.RECHECK_MS + 1000);
    }

    @Test
    public void newSceneTriggersAfterTheMinimumGap() {
        ViewChangeDetector d = new ViewChangeDetector();
        long t = hold(d, scene(1), 0, 3000);
        d.snapped(t);
        long t2 = hold(d, scene(2), t + 100, 20_000);
        assertTrue(t2 >= t + ViewChangeDetector.MIN_GAP_MS);
    }

    @Test
    public void movingHeadNeverTriggers() {
        ViewChangeDetector d = new ViewChangeDetector();
        for (long t = 0; t < 10_000; t += 100) assertFalse(d.onFrame(scene(t), t)); // every frame differs
    }

    @Test
    public void blankViewNeverTriggers() {
        ViewChangeDetector d = new ViewChangeDetector();
        int[] wall = new int[N];
        java.util.Arrays.fill(wall, 128);
        assertTrue(hold(d, wall, 0, 10_000) < 0);
    }
}
