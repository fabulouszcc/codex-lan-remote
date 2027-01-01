package dev.codexlan.remote;

/** The activity marks visible chats. Only a pending state GET is preemptible. */
final class StatePoll {
    private int viewers;
    private Runnable wake;

    void visibility(boolean entering) {
        Runnable interrupt;
        synchronized (this) {
            boolean wasVisible = viewers > 0;
            viewers = entering ? viewers + 1 : Math.max(0, viewers - 1);
            if (wasVisible == (viewers > 0)) return;
            interrupt = wake;
            wake = null;
        }
        // Do not wait up to a long-poll timeout to enter or leave live mode.
        if (interrupt != null) interrupt.run();
    }

    synchronized String begin(String version, boolean selected, Runnable interrupt) {
        wake = selected ? interrupt : null;
        return "/v1/state?delta=1" + (version.isEmpty() ? "" : "&after=" + version)
                + (selected && viewers > 0 ? "&live=1" : "");
    }

    synchronized void finish(Runnable interrupt) {
        if (wake == interrupt) wake = null;
    }
}
