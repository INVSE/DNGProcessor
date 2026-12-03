package amirz.dngprocessor.scheduler;

import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * In-process state of the conversion service. The darkroom uses it to show the
 * current file and a short session history; it is intentionally not persisted,
 * because the app already has the output files themselves as the durable record.
 */
public final class ConversionStatus {
    public enum State {
        WAITING,
        WORKING,
        DONE,
        ERROR
    }

    public static final class Entry {
        public final String name;
        public final long startedAt;
        public State state = State.WAITING;
        public String message;
        public int step;
        public int max;

        Entry(String name) {
            this.name = name;
            this.startedAt = System.currentTimeMillis();
        }
    }

    public interface Listener {
        void onStatusChanged();
    }

    private static final int MAX_ENTRIES = 20;
    private static final List<Entry> sEntries = new ArrayList<>();
    private static final Handler sMain = new Handler(Looper.getMainLooper());

    private static Entry sCurrent;
    private static Listener sListener;

    private ConversionStatus() {
    }

    public static synchronized void begin(String name) {
        Entry entry = new Entry(name);
        entry.state = State.WORKING;
        sEntries.add(0, entry);
        while (sEntries.size() > MAX_ENTRIES) {
            sEntries.remove(sEntries.size() - 1);
        }
        sCurrent = entry;
        notifyListener();
    }

    public static synchronized void progress(int step, int max) {
        if (sCurrent == null) {
            return;
        }
        sCurrent.step = step;
        sCurrent.max = max;
        notifyListener();
    }

    public static synchronized void finish() {
        if (sCurrent != null) {
            sCurrent.state = State.DONE;
            sCurrent.step = sCurrent.max;
            sCurrent = null;
            notifyListener();
        }
    }

    public static synchronized void fail(String message) {
        if (sCurrent != null) {
            sCurrent.state = State.ERROR;
            sCurrent.message = message;
            sCurrent = null;
            notifyListener();
        }
    }

    public static synchronized List<Entry> entries() {
        return new ArrayList<>(sEntries);
    }

    public static synchronized Entry current() {
        return sCurrent;
    }

    public static void setListener(Listener listener) {
        sListener = listener;
        if (listener != null) {
            listener.onStatusChanged();
        }
    }

    private static void notifyListener() {
        final Listener listener = sListener;
        if (listener != null) {
            sMain.post(listener::onStatusChanged);
        }
    }
}
