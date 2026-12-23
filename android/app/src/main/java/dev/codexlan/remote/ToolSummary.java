package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Deterministic desktop activity labels for hosts that don't expose generated titles. */
final class ToolSummary {
    private int tools,changes,reads,searches,lists,commands,web;
    private final Map<String,Integer> other=new LinkedHashMap<>();
    private final Map<Integer,JSONObject> agents=new LinkedHashMap<>();
    private JSONObject running;
    private int failed,declined,timedOut,total;
    private String subject="";
    private final String firstIcon,activityLabel,desktopLabel,desktopIcon;
    ToolSummary(JSONArray items){
        JSONObject first=items.optJSONObject(0);
        // The desktop caption belongs to the whole group. Only the first
        // item can carry it, even when another command is still running.
        Object label=first==null?null:first.opt("desktopLabel");
        desktopLabel=label instanceof String&&!((String)label).trim().isEmpty()?(String)label:"";
        String icon=first==null?"":first.optString("desktopIcon");
        switch(icon){
            case "book":case "search":case "edit":case "terminal":desktopIcon=icon;break;
            default:desktopIcon="";
        }
        for(int i=0;i<items.length();i++){
            JSONObject row=items.optJSONObject(i);if(row==null)continue;
            total++;
            if("inProgress".equals(row.optString("status")))running=row;
            String status=row.optString("status");
            if("failed".equals(status))failed++;
            if("declined".equals(status))declined++;
            if("timedOut".equals(status))timedOut++;
            if(items.length()==1)subject=row.optString("actionLabel");
            int count=Math.max(1,row.optInt("actionCount",1));
            switch(row.optString("toolType")){
                case "subAgentActivity":case "collabAgentToolCall":
                    int index=row.optInt("agentIndex",-i-1);
                    if(!agents.containsKey(index)||!"interacted".equals(row.optString("action")))agents.put(index,row);
                    break;
                case "fileChange":changes+=count;break;
                case "webSearch":web++;break;
                case "commandExecution":
                    switch(row.optString("action")){
                        case "read":reads+=count;break;
                        case "listFiles":lists+=count;break;
                        case "search":searches+=count;break;
                        default:commands++;
                    }break;
                default:
                    String name=row.optString("title");
                    if(name.isEmpty()||"工具调用".equals(name))tools++;
                    else other.put(name,other.getOrDefault(name,0)+1);
            }
        }
        JSONObject labelSource=running!=null&&running.has("activityLabel")?running:first;
        activityLabel=labelSource==null?"":labelSource.optString("activityLabel").trim();
        firstIcon=!agents.isEmpty()?"agents":tools>0?"terminal":changes>0?"edit":reads>0?"book":searches>0?"search":
            lists>0?"folder":commands>0?"terminal":web>0?"search":other.containsKey("查看图片")?"image":"terminal";
    }
    boolean running(){return running!=null;}
    boolean hasDesktopLabel(){return !desktopLabel.isEmpty();}
    static String failureLabel(JSONObject tool){
        switch(tool.optString("status")){
            case "failed":return "失败";
            case "declined":return "已拒绝";
            case "timedOut":return "超时";
            default:return "";
        }
    }
    boolean isAgents(){return !agents.isEmpty();}
    List<JSONObject> agentRows(){return new ArrayList<>(agents.values());}
    static String agentTitle(JSONObject agent){
        return agentTitle(java.util.Collections.singletonList(agent),agent.optString("action"));
    }
    private static String agentTitle(List<JSONObject> rows,String action){
        List<String> names=new ArrayList<>();
        for(JSONObject agent:rows){
            String name=agent.optString("agentName").trim();
            if(!name.isEmpty())names.add(name);
        }
        String subject;
        if(rows.size()>3||names.size()!=rows.size())subject=rows.size()+" 个智能体";
        else if(names.size()==1)subject=names.get(0);
        else subject=String.join("、",names.subList(0,names.size()-1))+"和"+names.get(names.size()-1);
        if(!"interacted".equals(action)&&subject.matches(".*[A-Za-z0-9]$"))subject+=" ";
        switch(action){
            case "completed":return subject+"已完成";
            case "started":return subject+"开始工作";
            case "interacted":return "已向 "+subject+" 发送消息";
            case "interrupted":return subject+"已中断";
            case "failed":return subject+"未成功";
            case "stopped":return subject+"已停止";
            case "unavailable":return subject+"不可用";
            default:return subject+"已更新";
        }
    }
    String icon(){
        if(!desktopIcon.isEmpty())return desktopIcon;
        if(running==null)return firstIcon;
        switch(running.optString("toolType")){
            case "fileChange":return "edit";
            case "webSearch":return "search";
            case "commandExecution":
                switch(running.optString("action")){
                    case "read":return "book";
                    case "search":return "search";
                    case "listFiles":return "folder";
                    default:return "terminal";
                }
            default:return firstIcon;
        }
    }
    String title(){
        if(hasDesktopLabel())return desktopLabel;
        if(!agents.isEmpty()){
            Map<String,List<JSONObject>> groups=new LinkedHashMap<>();
            for(JSONObject agent:agents.values())
                groups.computeIfAbsent(agent.optString("action"),k->new ArrayList<>()).add(agent);
            List<String> labels=new ArrayList<>();
            for(Map.Entry<String,List<JSONObject>> group:groups.entrySet())labels.add(agentTitle(group.getValue(),group.getKey()));
            return String.join("、",labels);
        }
        if(failed+declined+timedOut==0&&!activityLabel.isEmpty())return activityLabel;
        if(running!=null){
            String detail=running.optString("actionLabel");
            switch(running.optString("toolType")){
                case "fileChange":return "正在编辑文件";
                case "webSearch":return detail.isEmpty()?"正在搜索网页":"正在搜索网页："+detail;
                case "commandExecution":
                    switch(running.optString("action")){
                        case "read":return detail.isEmpty()?"正在读取文件":"正在读取 "+detail;
                        case "search":return detail.isEmpty()?"正在搜索文件":"正在搜索 "+detail;
                        case "listFiles":return detail.isEmpty()?"正在列出文件":"正在列出 "+detail+" 文件夹中的文件";
                        default:return commands>1?"正在执行 "+commands+" 条命令":"正在运行命令";
                    }
                default:return "正在调用 "+running.optString("title","工具");
            }
        }
        if(failed+declined+timedOut>0){
            if(total==1){
                String action=commands>0?"命令执行":changes>0?"编辑文件":reads>0?"读取文件":searches>0?"搜索":lists>0?"列出文件":web>0?"网页搜索":"工具调用";
                return action+(declined>0?"已被拒绝":timedOut>0?"超时":"失败");
            }
            List<String> states=new ArrayList<>();
            if(failed>0)states.add(failed+" 项失败");
            if(declined>0)states.add(declined+" 项被拒绝");
            if(timedOut>0)states.add(timedOut+" 项超时");
            return (commands==total?"已运行 "+commands+" 条命令":"已执行 "+total+" 项操作")+"，"+String.join("、",states);
        }
        if(!subject.isEmpty()){
            if(reads==1)return "已读取 "+subject;
            if(searches==1)return "已搜索 "+subject;
            if(lists==1)return "已列出 "+subject+" 文件夹中的文件";
        }
        List<String> parts=new ArrayList<>();
        if(tools>0)parts.add(tools==1?"已调用一个工具":"已进行 "+tools+" 次工具调用");
        if(changes>0)parts.add(changes==1?"已编辑一个文件":"已编辑 "+changes+" 个文件");
        if(reads>0)parts.add(reads==1?"已读取一个文件":"已读取 "+reads+" 个文件");
        if(searches>0)parts.add("已搜索文件 "+searches+" 次");
        if(lists>0)parts.add("已列出文件 "+lists+" 次");
        if(commands>0)parts.add(commands==1?"已运行一条命令":"已运行 "+commands+" 条命令");
        if(web>0)parts.add(web==1?"已搜索网页":"已搜索网页 "+web+" 次");
        for(Map.Entry<String,Integer> entry:other.entrySet()){
            String title=entry.getKey();
            if("查看图片".equals(title))title="已查看图片";
            else if("生成图片".equals(title))title="已生成图片";
            parts.add(title+(entry.getValue()==1?"":" "+entry.getValue()+" 次"));
        }
        if(parts.size()==1&&commands==1)return "已运行命令";
        return parts.isEmpty()?"工具调用":String.join("、",parts);
    }
}
