package amirz.dngprocessor.util;

import android.os.Debug;
import android.util.Log;

/**
 * Temporary profiling helper for CPU/wall timing per phase.
 * Used only for local measurements; remove before merging to dev.
 */
public final class Prof {
    private static final String TAG = "CPUProf";

    private Prof() {
    }

    public static long[] start() {
        return new long[] { System.nanoTime(), Debug.threadCpuTimeNanos() };
    }

    public static void mark(String phase, long[] start) {
        long wall = (System.nanoTime() - start[0]) / 1000000L;
        long cpu = start[1] < 0 ? -1 : (Debug.threadCpuTimeNanos() - start[1]) / 1000000L;
        Log.w(TAG, phase + " wall=" + wall + "ms threadCpu=" + cpu + "ms");
        start[0] = System.nanoTime();
        start[1] = Debug.threadCpuTimeNanos();
    }
}
