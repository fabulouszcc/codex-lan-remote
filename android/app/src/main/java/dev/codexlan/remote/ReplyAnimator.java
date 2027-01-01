package dev.codexlan.remote;

import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.text.Selection;
import android.text.Spannable;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.CharacterStyle;
import android.text.style.UpdateAppearance;
import android.view.View;
import android.view.accessibility.AccessibilityManager;
import android.view.animation.PathInterpolator;
import android.widget.TextView;
import java.util.List;
import org.json.JSONObject;

/** The transcript owns the clock. A new ListView cell or the transition to
 * a completed turn must not discard the part still waiting to be drawn. */
final class ReplyAnimator {
    private final TranscriptListView list;
    private final ReplyTarget target = new ReplyTarget();
    private final ReplyStream stream = new ReplyStream();
    private final Runnable frame = this::advance;
    private List<Block> blocks;
    private View body, actions;
    private boolean note, initialized;

    ReplyAnimator(TranscriptListView list) { this.list=list; }

    void observe(String computer, JSONObject thread, List<ChatRows.Row> rows) {
        AccessibilityManager a11y = list.getContext().getSystemService(AccessibilityManager.class);
        if (!ValueAnimator.areAnimatorsEnabled() || a11y != null && a11y.isTouchExplorationEnabled()) {
            stop();
            return;
        }
        target.observe(computer, thread, rows);
        if (!target.animate || target.newMessage) {
            finish();
            initialized = target.newMessage;
        }
    }

    ReplyAnimator forRow(ChatRows.Row row) {
        if (!target.matches(row)) return null;
        note = "commentary".equals(row.data.optString("phase"));
        return this;
    }

    void bind(View container, List<Block> content) {
        release();
        StringBuilder rendered = new StringBuilder();
        for (Block block : content) {
            block.start = rendered.length();
            if (block.text != null) rendered.append(block.text);
        }
        stream.append(rendered.toString(), note, initialized && target.animate, SystemClock.uptimeMillis());
        initialized = true;
        if (!stream.playing()) return;
        body = container;
        blocks = content;
        for (Block block : blocks) block.draw(stream);
        list.postOnAnimation(frame);
    }

    void deferActions(View controls) {
        if (body == null) return;
        actions = controls;
        controls.setVisibility(View.INVISIBLE);
    }

    boolean hasHiddenText() {
        return body != null && stream.pending();
    }

    void stop() {
        finish();
        target.clear();
    }

    private void finish() {
        release();
        stream.reset();
        initialized = false;
    }

    private void release() {
        if (body == null) return;
        list.removeCallbacks(frame);
        for (Block block : blocks) block.finish();
        if (actions != null) actions.setVisibility(View.VISIBLE);
        body = actions = null;
        blocks = null;
    }

    private void advance() {
        if (body == null) return;
        if (!body.isAttachedToWindow() || list.selectingText() || !ValueAnimator.areAnimatorsEnabled()) {
            stop();
            return;
        }
        int before = stream.shown();
        stream.tick(SystemClock.uptimeMillis());
        if (!stream.playing()) { release(); return; }
        for (Block block : blocks) block.draw(stream);
        if (before != stream.shown()) list.followReply();
        list.postOnAnimation(frame);
    }

    /** Offsets refer to rendered prose only. A fence, table or image becomes
     * visible atomically when the preceding prose reaches its end. */
    static final class Block {
        final View root;
        final TextView label;
        final CharSequence text;
        private final UpdateAppearance repaint = new UpdateAppearance() {};
        private int start, shown = -1;
        private boolean fading;

        Block(View root, TextView label, CharSequence text) {
            this.root = root;
            this.label = label;
            this.text = text;
        }

        void draw(ReplyStream stream) {
            int available = stream.shown() - start;
            if (label == null || text.length() == 0) {
                root.setVisibility(available >= 0 ? View.VISIBLE : View.GONE);
                return;
            }
            if (available <= 0) {
                root.setVisibility(View.GONE);
                return;
            }
            root.setVisibility(View.VISIBLE);
            int end = Math.min(available, text.length());
            if (end == shown) {
                if (fading) {
                    ReplyStream.Batch first = stream.batches.peek();
                    if (first == null || first.start >= start + end) finish();
                    else {
                        // Invalidate cached glyphs in a selectable TextView without relayout.
                        Spannable value = (Spannable)label.getText();
                        value.setSpan(repaint, Math.max(0, first.start-start), end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                }
                return;
            }
            shown = end;
            if (end == text.length() && (stream.batches.isEmpty() || stream.batches.peek().start >= start+end)) return;
            label.setText(text.subSequence(0, end), TextView.BufferType.SPANNABLE);
            Spannable value = (Spannable)label.getText();
            fading = true;
            for (ReplyStream.Batch batch : stream.batches) {
                int from = Math.max(0, batch.start-start), to = Math.min(end, batch.end-start);
                if (from < to) value.setSpan(new Fade(batch.at, stream.fadeMs()), from, to, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }

        void finish() {
            root.setVisibility(View.VISIBLE);
            if (!fading) return;
            fading = false;
            int from = label.getSelectionStart(), to = label.getSelectionEnd();
            label.setText(text, TextView.BufferType.SPANNABLE);
            if (from >= 0 && to >= 0) Selection.setSelection((Spannable)label.getText(), from, to);
        }
    }

    private static final class Fade extends CharacterStyle implements UpdateAppearance {
        private static final PathInterpolator CURVE = new PathInterpolator(.37f,.55f,.86f,.88f);
        final long start;
        final int duration;
        Fade(long start, int duration) { this.start=start; this.duration=duration; }
        @Override public void updateDrawState(TextPaint paint) {
            float progress = (SystemClock.uptimeMillis() - start) / (float)duration;
            if (progress >= 1) return;
            float opacity = CURVE.getInterpolation(progress);
            paint.setAlpha(Math.round(paint.getAlpha()*opacity));
            paint.bgColor = (paint.bgColor & 0xffffff) | (Math.round((paint.bgColor >>> 24)*opacity) << 24);
        }
    }
}
