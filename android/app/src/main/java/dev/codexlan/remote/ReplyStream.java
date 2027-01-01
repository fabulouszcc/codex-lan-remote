package dev.codexlan.remote;

import java.text.BreakIterator;
import java.util.ArrayDeque;
import java.util.Locale;

/**
 * A presentation clock for one assistant message. Feed it the already styled
 * text, never a partial Markdown source. Network state never waits for it.
 */
final class ReplyStream {
    static final int STEP_MS = 33, PROSE_FADE_MS = 220, NOTE_FADE_MS = 150;
    private static final int MAX_BACKLOG_MS = 5800;
    static final class Batch {
        final int start, end;
        final long at;
        Batch(int start, int end, long at) { this.start=start; this.end=end; this.at=at; }
    }
    final ArrayDeque<Batch> batches = new ArrayDeque<>();
    private final BreakIterator clusters = BreakIterator.getCharacterInstance(Locale.ROOT);
    private String target = "";
    private int shown, queued;
    private double nextStep, interval;
    private boolean note;

    int shown() { return shown; }
    int fadeMs() { return note ? NOTE_FADE_MS : PROSE_FADE_MS; }
    boolean pending() { return shown < target.length(); }
    boolean playing() { return pending() || !batches.isEmpty(); }

    void reset() {
        target = "";
        clusters.setText(target);
        shown = queued = 0;
        batches.clear();
        nextStep = 0;
        interval = STEP_MS;
    }

    // Skip playback for a replacement or the initial snapshot. Both must
    // appear intact, including the first snapshot after returning to a chat.
    void append(String text, boolean commentary, boolean animate, long now) {
        if (!animate || !text.startsWith(target) || (!target.isEmpty() && note != commentary)) {
            reset();
            note = commentary;
            target = text;
            shown = text.length();
            return;
        }
        if (text.equals(target)) return;
        tick(now);
        boolean drained = shown == target.length();
        int prior = target.length();
        target = text;
        note = commentary;
        clusters.setText(target);
        // A modifier or ZWJ arriving in the next packet may turn the old
        // endpoint into the middle of a glyph. Never split it into two spans.
        if (prior > 0 && drained && boundary(prior) != prior) {
            shown = boundary(prior);
            batches.clear();
            if (shown == target.length()) return;
        }
        if (note) {
            expose(target.length(), now);
            return;
        }
        // Use a steady reading pace even if the gateway delivers the entire
        // answer in one poll. Spread larger backlogs evenly over the budget.
        // The turn's completion time is independent of this local clock.
        if (drained) expose(boundary(shown + 1), now);
        // Only count newly received graphemes. UTF-16 offsets are for spans,
        // not pacing: a family emoji should take as long as one Han character.
        int start = drained ? shown : boundary(prior);
        for (int i = start; i < text.length(); i = boundary(i+1)) queued++;
        if (queued == 0) return;
        double pace = Math.min(STEP_MS, MAX_BACKLOG_MS / (double)queued);
        interval = drained ? pace : Math.min(interval, pace);
        nextStep = drained ? now + interval : Math.min(nextStep, now + interval);
    }

    void tick(long now) {
        while (!batches.isEmpty() && now - batches.peek().at >= fadeMs()) batches.remove();
        if (shown >= target.length() || now < nextStep) return;
        int steps = (int)Math.min(queued, 1 + Math.floor((now - nextStep) / interval));
        int end = shown;
        for (int i=0; i<steps; i++) end = boundary(end+1);
        queued -= steps;
        expose(end, now);
        nextStep += steps * interval;
    }

    private void expose(int end, long at) {
        if (end > shown) batches.add(new Batch(shown, end, at));
        shown = end;
    }

    // Older Android/JDK character iterators do not group all emoji sequences.
    private int boundary(int end) {
        if (end >= target.length()) return target.length();
        int i = clusters.following(end - 1);
        while (i != BreakIterator.DONE && i < target.length()) {
            int before = target.codePointBefore(i), after = target.codePointAt(i);
            if (before != 0x200d && after != 0x200d && after != 0xfe0f &&
                !(after >= 0x1f3fb && after <= 0x1f3ff) && !insideFlag(i)) break;
            i = clusters.following(i);
        }
        return i == BreakIterator.DONE ? target.length() : i;
    }

    private boolean insideFlag(int index) {
        if (!regional(target.codePointAt(index))) return false;
        int count=0;
        while (index>0 && regional(target.codePointBefore(index))) { index-=2; count++; }
        return count%2==1;
    }
    private static boolean regional(int code) { return code >= 0x1f1e6 && code <= 0x1f1ff; }
}
