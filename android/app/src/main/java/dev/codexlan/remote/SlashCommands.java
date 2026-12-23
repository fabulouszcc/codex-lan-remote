package dev.codexlan.remote;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

final class SlashCommands {
    static final Map<String,String> LOCAL=new LinkedHashMap<>();
    static {
        LOCAL.put("model","选择模型和思考强度");
        LOCAL.put("skills","选择电脑上的技能");
        LOCAL.put("status","查看连接和会话状态");
        LOCAL.put("new","在当前项目新建聊天");
        LOCAL.put("usage","查看用量");
        LOCAL.put("queue","查看排队消息");
        LOCAL.put("search","定位对话");
        LOCAL.put("compact","压缩会话上下文");
        LOCAL.put("sync","重新同步会话");
        LOCAL.put("settings","打开设置");
        LOCAL.put("help","查看命令帮助");
    }
    static boolean suggesting(String value){
        return value!=null&&value.length()<=129&&value.matches("/[\\p{L}\\p{N}._:-]*");
    }
    static String action(String value) {
        String clean=value.trim().toLowerCase(Locale.ROOT);
        return clean.startsWith("/")&&LOCAL.containsKey(clean.substring(1))?clean.substring(1):"";
    }
    static boolean matches(String query,String command) {
        return suggesting(query)&&command.toLowerCase(Locale.ROOT).startsWith(query.substring(1).toLowerCase(Locale.ROOT));
    }
}
