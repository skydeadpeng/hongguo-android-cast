package io.github.jackotom.hongguo.android;

import android.content.Context;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONObject;

/**
 * Isolated background lane for Drama Radar fetches. Mirrors AnnouncementRequests
 * so mirror/DNS delays can never block playback, downloads, or official catalog feeds.
 */
final class DramaRadarRequests {
    interface Fetcher {
        JSONObject fetch(Context context, boolean force, BooleanSupplier cancelled) throws Exception;
    }

    private static final int MAX_LISTENERS = 16;
    private static final DramaRadarRequests SHARED = new DramaRadarRequests(
        new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new SynchronousQueue<>(),
            runnable -> daemon(runnable, "HongguoDramaRadar")),
        timer(),
        DramaRadarClient::fetch,
        18_000L);

    static void fetch(Context context, boolean force, Consumer<JSONObject> callback) {
        SHARED.request(context == null ? null : context.getApplicationContext(), force, callback);
    }

    private static Thread daemon(Runnable runnable, String name) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        return thread;
    }

    private static ScheduledThreadPoolExecutor timer() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
            runnable -> daemon(runnable, "HongguoDramaRadarDeadline"));
        if (android.os.Build.VERSION.SDK_INT >= 21) timer.setRemoveOnCancelPolicy(true);
        return timer;
    }

    private final Executor executor;
    private final ScheduledExecutorService timer;
    private final Fetcher fetcher;
    private final long timeoutMs;
    private Flight active;

    DramaRadarRequests(Executor executor, ScheduledExecutorService timer, Fetcher fetcher, long timeoutMs) {
        this.executor = executor;
        this.timer = timer;
        this.fetcher = fetcher;
        this.timeoutMs = timeoutMs;
    }

    private final class Flight {
        final boolean force;
        final List<Consumer<JSONObject>> callbacks = new ArrayList<>();
        volatile boolean finished;
        ScheduledFuture<?> timeout;
        final FutureTask<Void> task;

        Flight(Context context, boolean force) {
            this.force = force;
            this.task = new FutureTask<>(() -> {
                JSONObject result = null;
                try {
                    result = fetcher.fetch(context, force, () -> finished);
                } catch (Exception ignored) {
                } finally {
                    finish(this, result, false);
                }
                return null;
            });
        }
    }

    void request(Context context, boolean force, Consumer<JSONObject> callback) {
        Flight flight = null;
        boolean rejected = false;
        synchronized (this) {
            if (active != null && (!force || active.force)) {
                if (active.callbacks.size() < MAX_LISTENERS) {
                    active.callbacks.add(callback);
                    return;
                }
                rejected = true;
            } else if (active != null) {
                // Active non-forced flight while caller requested force: wait on the active flight
                // rather than spawning overlapping mirror probes on the single worker.
                if (active.callbacks.size() < MAX_LISTENERS) {
                    active.callbacks.add(callback);
                    return;
                }
                rejected = true;
            } else {
                flight = new Flight(context, force);
                active = flight;
                flight.callbacks.add(callback);
                final Flight scheduled = flight;
                try {
                    flight.timeout = timer.schedule(() -> finish(scheduled, null, true), timeoutMs, TimeUnit.MILLISECONDS);
                    executor.execute(flight.task);
                } catch (RejectedExecutionException busy) {
                    rejected = true;
                }
            }
        }
        if (rejected) {
            if (flight != null) finish(flight, null, true);
            else deliver(callback, null);
        }
    }

    private void finish(Flight flight, JSONObject result, boolean cancel) {
        List<Consumer<JSONObject>> callbacks;
        synchronized (this) {
            if (flight.finished) return;
            flight.finished = true;
            if (active == flight) active = null;
            if (flight.timeout != null) flight.timeout.cancel(false);
            callbacks = new ArrayList<>(flight.callbacks);
            flight.callbacks.clear();
        }
        if (cancel) flight.task.cancel(true);
        for (Consumer<JSONObject> callback : callbacks) deliver(callback, result);
    }

    private static void deliver(Consumer<JSONObject> callback, JSONObject result) {
        try {
            callback.accept(result);
        } catch (RuntimeException ignored) { }
    }
}
