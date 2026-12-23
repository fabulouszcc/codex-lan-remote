package dev.codexlan.remote;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ModelMenuTest {
    @Test public void separatePersistentControlNeverBecomesAnOrdinaryNotch() throws Exception {
        JSONObject model=new JSONObject().put("efforts",new JSONArray("[\"low\",\"medium\",\"high\",\"ultra\",\"persistent\"]"));
        JSONArray values=ModelPresentation.regularEfforts(model,"persistent");
        assertEquals(4,values.length());
        assertEquals("ultra",values.getString(3));
        assertEquals(3,ModelPresentation.effortIndex(values,"persistent"));
        assertEquals(1,ModelPresentation.effortIndex(values,"medium"));
        assertTrue(NextTurnModels.supports(model,"persistent"));
        assertEquals(5,model.getJSONArray("efforts").length());
    }
    @Test public void displayedNameAndEffortUseTheDesktopLabels() throws Exception {
        assertEquals("GPT-6.3 Astra",ModelPresentation.modelName(new JSONObject().put("model","gpt-6.3-astra")));
        assertEquals("My Model",ModelPresentation.modelName(new JSONObject().put("model","id").put("displayName","My Model")));
        assertEquals("极低",ModelPresentation.effort("minimal"));
        assertEquals("Persistent",ModelPresentation.effort("persistent"));
    }
    @Test public void emptyOrUnsupportedLevelsAreNotInvented() throws Exception {
        JSONObject empty=new JSONObject().put("efforts",new JSONArray("[null,\"\"]"));
        assertEquals(0,ModelPresentation.regularEfforts(empty,"ultra").length());
        JSONObject onlyLow=new JSONObject().put("efforts",new JSONArray().put("low"));
        assertFalse(NextTurnModels.supports(onlyLow,"persistent"));
        assertEquals("low",NextTurnModels.initial(onlyLow,"ultra"));
    }
    @Test public void sidebarShowsOnlyTheLiveTurnAndPrefersPublicActivity() throws Exception {
        JSONObject tool=new JSONObject().put("type","tool").put("status","inProgress")
            .put("toolType","commandExecution").put("action","read").put("actionLabel","app.java")
            .put("output","private output");
        JSONObject turn=new JSONObject().put("id","active").put("startedAtMs",3500)
            .put("status","inProgress").put("timeline",new JSONArray().put(tool));
        JSONObject activity=new JSONObject().put("label","正在执行工具…")
            .put("summary","正在核对\n 文件").put("startedAtMs",3100L);
        JSONObject live=new JSONObject().put("id","t").put("ready",true)
            .put("activeTurnId","active").put("activity",activity).put("turns",new JSONArray().put(turn));
        JSONObject state=new JSONObject().put("online",true)
            .put("catalog",new JSONArray().put(new JSONObject().put("id","t").put("groupName","Project")))
            .put("threads",new JSONArray().put(live));
        JSONObject first=ChatCatalog.rows(state).get(0);
        assertEquals("Project",first.getString("groupName"));
        assertEquals("正在核对 文件",first.getString("runningTitle"));
        assertEquals(3100,first.getLong("runningSince"));
        assertFalse(first.toString().contains("private output"));
        activity.remove("startedAtMs");activity.remove("summary");
        JSONObject toolRow=ChatCatalog.rows(state).get(0);
        assertEquals("正在读取 app.java",toolRow.getString("runningTitle"));
        assertEquals("book",toolRow.getString("runningIcon"));
        assertEquals(3500,toolRow.getLong("runningSince"));
        tool.put("status","completed");
        assertEquals("正在执行工具",ChatCatalog.rows(state).get(0).getString("runningTitle"));
        activity.remove("label");
        assertEquals("正在思考",ChatCatalog.rows(state).get(0).getString("runningTitle"));
    }
    @Test public void sidebarDoesNotReviveStaleOrDisconnectedActivity() throws Exception {
        JSONObject live=new JSONObject().put("id","t").put("ready",true).put("activeTurnId","a")
            .put("turns",new JSONArray().put(new JSONObject().put("id","a").put("status","inProgress")));
        JSONObject state=new JSONObject().put("online",false).put("threads",new JSONArray().put(live));
        assertFalse(ChatCatalog.rows(state).get(0).has("runningTitle"));
        state.put("online",true);live.put("connectionMode","offline");
        assertFalse(ChatCatalog.rows(state).get(0).has("runningTitle"));
        live.put("connectionMode","native").put("ready",false);
        assertFalse(ChatCatalog.rows(state).get(0).has("runningTitle"));
        live.put("ready",true).remove("activeTurnId");
        assertFalse(ChatCatalog.rows(state).get(0).has("runningTitle"));
        live.put("activeTurnId",JSONObject.NULL);
        assertFalse(ChatCatalog.rows(state).get(0).has("runningTitle"));
        live.put("activeTurnId","a").getJSONArray("turns").getJSONObject(0).put("status","completed");
        assertFalse(ChatCatalog.rows(state).get(0).has("runningTitle"));
    }
    @Test public void sidebarTimeKeepsTotalMinutes(){
        assertEquals("0秒",ChatCatalog.duration(-1000));
        assertEquals("0秒",ChatCatalog.duration(999));
        assertEquals("1分钟 0秒",ChatCatalog.duration(60000));
        assertEquals("62分钟 3秒",ChatCatalog.duration(3723000));
    }
}
