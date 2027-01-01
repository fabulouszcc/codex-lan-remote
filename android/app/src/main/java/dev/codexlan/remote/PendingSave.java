package dev.codexlan.remote;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** A slow encrypted write must not delay the next poll or queue old snapshots. */
final class PendingSave {
    private final AtomicBoolean queued = new AtomicBoolean();
    private final Executor writer;
    private final Runnable saveLatest;

    PendingSave(Executor writer, Runnable saveLatest) {
        this.writer = writer;
        this.saveLatest = saveLatest;
    }

    void request() {
        if (!queued.compareAndSet(false, true)) return;
        writer.execute(() -> {
            // One more save can be requested while this write is in progress.
            queued.set(false);
            saveLatest.run();
        });
    }
}
