package dev.codexlan.remote;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static dev.codexlan.remote.LiveTasks.State.*;
import static org.junit.Assert.*;

public class LiveCardTest {
    private static LiveTasks.Task task(String id, LiveTasks.State state) {
        return new LiveTasks.Task(id, "聊天 " + id, "摘要 " + id, 100, state);
    }

    private static LiveCard card(LiveTasks.Task... tasks) {
        return new LiveCard("Mac", Arrays.asList(tasks));
    }

    private static String brief(LiveTasks.State state, String summary) {
        return card(new LiveTasks.Task("a", "未公开的聊天标题", summary, 100, state)).brief();
    }

    @Test public void runningBriefUsesFixedShortActionsAndKeepsFreeTextPrivate() {
        assertEquals("思考中", brief(RUNNING, "正在思考"));
        assertEquals("编辑中", brief(RUNNING, "正在编辑文件"));
        assertEquals("执行中", brief(RUNNING, "正在运行命令"));
        assertEquals("搜索中", brief(RUNNING, "正在搜索网页"));
        assertEquals("运行中", brief(RUNNING, "正在核对一份尚未公开的项目报告和附件 /private/example.txt"));
        assertEquals("运行中", brief(RUNNING, ""));
    }

    @Test public void everyRunningLabelFitsThreeChineseCharactersAndAttentionWins() {
        for (String summary : new String[]{
            "正在思考", "正在编辑文件", "正在运行命令", "正在搜索网页", "正在查看图像",
            "正在生成图像", "正在读取文件", "正在搜索文件", "正在浏览目录", "正在调用工具",
            "正在处理", "等待电脑确认"
        }) {
            assertTrue(summary, brief(RUNNING, summary).matches("\\p{IsHan}{1,3}"));
            assertEquals("待回复", brief(INPUT, summary));
            assertEquals("待审批", brief(APPROVAL, summary));
        }
    }

    @Test public void attentionCountsAsActiveAndTheFirstTaskSetsTheBrief() {
        LiveTasks.Task approval = task("a", APPROVAL), question = task("b", INPUT);
        LiveCard both = card(approval, question);
        assertEquals(2, both.activeCount());
        assertEquals("2 项任务", both.heading());
        assertEquals("待审批", both.brief());
        assertEquals(Arrays.asList(approval, question), both.visible());
        assertEquals("", both.tail());
        assertEquals("待回复", card(question, approval).brief());
    }

    @Test public void activeCardKeepsOnlyTheFirstTwoRowsInOrder() {
        LiveTasks.Task a = task("a", RUNNING), b = task("b", RUNNING), c = task("c", RUNNING);
        LiveCard live = card(b, a, c);
        assertEquals(3, live.activeCount());
        assertEquals("运行中", live.brief());
        assertEquals(Arrays.asList(b, a), live.visible());
        assertEquals("还有 1 项任务", live.tail());
        assertEquals("还有 1 项任务", card(b, a, c, task("d", DONE)).tail());
        assertEquals("还有 2 项任务", card(task("q", INPUT), b, a, c, task("d", DONE)).tail());
    }

    @Test public void recentResultsDoNotCountAsRunning() {
        LiveTasks.Task running = task("r", RUNNING), finished = task("d", DONE);
        LiveCard mixed = card(running, finished, task("i", INTERRUPTED));
        assertEquals(1, mixed.activeCount());
        assertEquals("1 项任务", mixed.heading());
        assertEquals(Arrays.asList(running, finished), mixed.visible());
        assertEquals("另 1 项已结束", mixed.tail());
        assertEquals("", card(running, finished).tail());
        assertEquals("另 2 项已结束", card(task("q", INPUT), running, finished, task("f", FAILED)).tail());
    }

    @Test public void finishedCardShowsThreeRowsAndSummarizesAllOutcomes() {
        List<LiveTasks.Task> done = Arrays.asList(task("a", DONE), task("b", DONE), task("c", DONE));
        LiveCard ended = new LiveCard("Mac", done);
        assertEquals(0, ended.activeCount());
        assertEquals("已结束", ended.heading());
        assertEquals("已结束", ended.brief());
        assertEquals(done, ended.visible());
        assertEquals("已完成 3 项任务", ended.tail());
        assertEquals("已结束 3 项任务", card(done.get(0), task("b", FAILED), done.get(2)).tail());
        assertEquals("已结束 1 项任务", card(task("i", INTERRUPTED)).tail());
        LiveCard more = card(done.get(0), done.get(1), done.get(2), task("d", FAILED));
        assertEquals(done, more.visible());
        assertEquals("已结束 4 项任务", more.tail());
    }

    @Test public void laterPollCannotChangeAnAlreadyPublishedCard() {
        LiveTasks.Task running = task("a", RUNNING);
        List<LiveTasks.Task> snapshot = Arrays.asList(running);
        LiveCard current = new LiveCard("Mac", snapshot);
        snapshot.set(0, task("a", FAILED));
        assertEquals(running, current.first());
        assertEquals("运行中", current.brief());
    }
}
