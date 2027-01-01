package dev.codexlan.remote;

/** UI-thread gate: one preparation at a time, with forward progress under streaming. */
final class RenderGate {
    private boolean running;
    private int appliedRevision=-1;
    private long nextStart;
    // Render the first event immediately, coalescing only bursts of updates.
    long delay(long now) { return Math.max(0, nextStart - now); }
    boolean begin(long now) {
        if (running) return false;
        running = true;
        nextStart = now + 48;
        return true;
    }
    boolean complete(int revision,boolean samePage){
        running=false;
        if(!samePage||revision<=appliedRevision)return false;
        appliedRevision=revision;return true;
    }
    void failed(){running=false;}
}
