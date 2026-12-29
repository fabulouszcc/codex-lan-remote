package dev.codexlan.remote;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** A bounded view of the active computer, shared by the preview and the system notification. */
record LiveCard(String computerName, List<LiveTasks.Task> tasks) {
    LiveCard {
        if (tasks.isEmpty()) throw new IllegalArgumentException("Empty task card");
        tasks = Collections.unmodifiableList(new ArrayList<>(tasks));
    }

    LiveTasks.Task first() { return tasks.get(0); }

    int activeCount() {
        int count = 0;
        for (LiveTasks.Task t : tasks) if (t.active()) count++;
        return count;
    }

    String heading() {
        int count = activeCount();
        return count == 0 ? "已结束" : count + " 项任务";
    }

    // Some system islands display the base notification title, even if a
    // separate chip label is supplied. Never put free-form text on that line.
    String brief() {
        return switch (first().state()) {
            case INPUT -> "待回复";
            case APPROVAL -> "待审批";
            case RUNNING -> switch (first().summary()) {
                case "正在思考" -> "思考中";
                case "正在读取文件", "正在浏览目录" -> "读取中";
                case "正在编辑文件" -> "编辑中";
                case "正在搜索网页", "正在搜索文件" -> "搜索中";
                case "正在生成图像" -> "生成中";
                case "正在查看图像" -> "看图中";
                case "正在运行命令", "正在调用工具" -> "执行中";
                case "等待电脑确认" -> "待确认";
                default -> "运行中";
            };
            default -> "已结束";
        };
    }

    List<LiveTasks.Task> visible() {
        return tasks.subList(0, Math.min(first().active() ? 2 : 3, tasks.size()));
    }

    String tail() {
        if (first().active()) {
            int left = activeCount() - visible().size();
            if (left > 0) return "还有 " + left + " 项任务";
            int ended = tasks.size() - visible().size();
            return ended > 0 ? "另 " + ended + " 项已结束" : "";
        }
        for (LiveTasks.Task task : tasks)
            if (task.state() != LiveTasks.State.DONE) return "已结束 " + tasks.size() + " 项任务";
        return "已完成 " + tasks.size() + " 项任务";
    }
}
