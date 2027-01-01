package dev.codexlan.remote;

import org.junit.Test;
import static org.junit.Assert.*;

public class ReplyStreamTest {
    private final ReplyStream stream = new ReplyStream();

    private void assertSettled(String text) {
        assertEquals(text.length(), stream.shown());
        assertFalse(stream.playing());
        assertTrue(stream.batches.isEmpty());
    }

    @Test public void openingAnActiveChatOnlyAnimatesSubsequentText() {
        String history = "已经显示的文字";
        stream.append(history, false, false, 1000);
        assertSettled(history);
        stream.append(history, false, true, 1050);
        assertSettled(history);

        stream.append(history + "继续", false, true, 1100);
        assertEquals(history.length() + 1, stream.shown());
        assertEquals(history.length(), stream.batches.getFirst().start);
        assertEquals(stream.shown(), stream.batches.getFirst().end);
        stream.tick(1125);
        assertEquals(history.length() + 1, stream.shown());
        stream.tick(1135);
        assertEquals(history.length() + 2, stream.shown());
        assertEquals(2, stream.batches.size());
        assertEquals(220, stream.fadeMs());
        stream.tick(1320);
        assertEquals(1, stream.batches.size());
        assertEquals(history.length() + 1, stream.batches.getFirst().start);
        stream.tick(1355);
        assertSettled(history + "继续");
    }

    @Test public void repeatedSnapshotsDoNotRestartTheClockOrReplayOldCharacters() {
        stream.append("一二", false, true, 1000);
        stream.append("一二", false, true, 1020);
        stream.append("一二三四", false, true, 1025);
        assertEquals(1, stream.shown());
        stream.tick(1035);
        assertEquals(2, stream.shown());
        stream.append("一二三四", false, true, 1050);
        stream.tick(1070);
        stream.tick(1105);
        int expected = 0;
        for (ReplyStream.Batch batch : stream.batches) {
            assertEquals(expected, batch.start);
            assertTrue(batch.end > batch.start);
            expected = batch.end;
        }
        assertEquals(4, expected);
        stream.tick(2200);
        stream.append("一二三四", false, true, 2210);
        assertSettled("一二三四");
    }

    @Test public void twoHundredCharactersStayReadableAcrossRepeatedSnapshots() {
        String text = "逐字显示".repeat(50);
        ReplyStream single = new ReplyStream();
        single.append(text, false, true, 1000);
        stream.append(text, false, true, 1000);
        for (int elapsed = 10; elapsed <= 6200; elapsed += 10) {
            long now = 1000 + elapsed;
            if (elapsed % 100 == 0) stream.append(text, false, true, now);
            single.tick(now);
            stream.tick(now);
            assertEquals("elapsed " + elapsed, single.shown(), stream.shown());
            if (elapsed == 300) assertEquals(10, stream.shown(), 4);
            if (elapsed == 3000) assertEquals(100, stream.shown(), 12);
        }
        assertEquals(text.length(), stream.shown());
        stream.tick(7450);
        assertSettled(text);
    }

    @Test public void largeBurstsAdvanceInSmallEvenBatches() {
        String text = "快速追赶".repeat(1000);
        stream.append(text, false, true, 1000);
        assertTrue(stream.shown() > 0 && stream.shown() < 50);
        int previous = stream.shown();
        for (int elapsed = 10; elapsed <= 6200; elapsed += 10) {
            stream.tick(1000 + elapsed);
            int added = stream.shown() - previous;
            assertTrue("batch size " + added, added >= 0 && added < 60);
            previous = stream.shown();
            if (elapsed % 1000 == 0) {
                assertEquals(text.length() * elapsed / 6000.0, stream.shown(), 400);
            }
        }
        assertEquals(text.length(), stream.shown());
        stream.tick(7450);
        assertSettled(text);
    }

    @Test public void firstStepPreservesWholeGraphemesAndUtf16SpanOffsets() {
        for (String glyph : new String[]{"🚀", "e\u0301", "👩🏽‍💻", "🇨🇳", "❤️", "👨‍👩‍👧‍👦"}) {
            stream.reset();
            stream.append("字", false, false, 1000);
            stream.append("字" + glyph + "尾", false, true, 1050);
            assertEquals(glyph, glyph.length() + 1, stream.shown());
            assertEquals(1, stream.batches.getFirst().start);
            assertEquals(stream.shown(), stream.batches.getFirst().end);
            stream.tick(1100);
            assertEquals(glyph.length() + 2, stream.shown());
        }
    }

    @Test public void longEmojiAndChineseBurstsKeepTheSamePace() {
        ReplyStream chinese = new ReplyStream();
        String glyph = "👩🏽‍💻";
        chinese.append("海".repeat(200), false, true, 1000);
        stream.append(glyph.repeat(200), false, true, 1000);
        for (int step = 0; step < 6500; step += 17) {
            stream.tick(1000+step);
            chinese.tick(1000+step);
            assertEquals(chinese.shown()*glyph.length(), stream.shown());
        }
    }

    @Test public void mixedTextAdvancesOneGraphemePerStep() {
        String[] glyphs = {"中", "👩🏽‍💻", "文", "🇨🇳", "e\u0301", "字"};
        stream.append(String.join("", glyphs), false, true, 1000);
        int end = 0;
        for (int i = 0; i < glyphs.length; i++) {
            stream.tick(1000 + 35 * i);
            end += glyphs[i].length();
            assertEquals(glyphs[i], end, stream.shown());
        }
    }

    @Test public void extendingTheLastGlyphAcrossPacketsNeverSplitsItsStyle() {
        for (String[] pair : new String[][]{{"👩","🏽‍💻"},{"🇨","🇳"},{"a","\u0301"},{"❤","️"}}) {
            stream.reset();
            stream.append(pair[0], false, true, 1000);
            stream.append(pair[0] + pair[1], false, true, 1010);
            assertSettled(pair[0] + pair[1]);
        }
    }

    @Test public void rewritesAndExplicitCancellationDiscardPendingFrames() {
        stream.append("这是之前的正文", false, true, 1000);
        assertTrue(stream.playing());
        stream.append("正文已改写", false, true, 1010);
        assertSettled("正文已改写");
        String finalText = "正文已改写，任务已完成。";
        stream.append(finalText, false, true, 1020);
        assertTrue(stream.playing());
        stream.append(finalText, false, false, 1025);
        assertSettled(finalText);
        stream.tick(1200);
        assertSettled(finalText);
        stream.append(finalText + "更多文字", false, true, 1210);
        stream.reset();
        stream.tick(1300);
        assertSettled("");
    }

    @Test public void commentaryAppearsAtOnceAndFadesOnlyNewText() {
        String note = "正在检查项目";
        stream.append(note, true, true, 1000);
        assertEquals(note.length(), stream.shown());
        assertEquals(150, stream.fadeMs());
        stream.append(note + "设置", true, true, 1100);
        assertEquals(note.length() + 2, stream.shown());
        stream.tick(1150);
        assertEquals(1, stream.batches.size());
        assertEquals(note.length(), stream.batches.getFirst().start);
        stream.tick(1250);
        assertSettled(note + "设置");
    }
}
