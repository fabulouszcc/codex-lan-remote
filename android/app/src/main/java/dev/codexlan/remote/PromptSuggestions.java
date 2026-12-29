package dev.codexlan.remote;

import java.util.LinkedHashSet;
import org.json.JSONArray;
import org.json.JSONObject;

/** A transient desktop hint, never draft text until the user accepts it. */
final class PromptSuggestions {
    record Origin(String computer,String chat,String turn) {}
    record Offer(Origin origin,String text) {
        // Preview/fill is reversible. A draft, new turn or changed desktop
        // selection invalidates the action even if a preview was already open.
        String draftIfCurrent(Offer current) {
            return equals(current)?text:null;
        }
    }
    private final LinkedHashSet<Origin> used=new LinkedHashSet<>();

    // Reserve most of the window for the transcript and toolbar. The available
    // height already excludes system bars and the IME when the keyboard opens.
    static int previewLines(int availableHeight,int lineHeight) {
        if(availableHeight<=0||lineHeight<=0)return 4;
        return Math.max(1,Math.min(4,availableHeight/lineHeight/5));
    }

    // Scrolling back to the starting point is still a drag, never a tap.
    static final class Tap {
        private final int slop;
        private float startX,startY;
        private boolean pending;
        Tap(int slop){this.slop=slop;}
        void down(float x,float y){startX=x;startY=y;pending=true;}
        void move(float x,float y){
            float dx=x-startX,dy=y-startY;
            if(dx*dx+dy*dy>slop*slop)cancel();
        }
        void cancel(){pending=false;}
        boolean up(float x,float y){
            move(x,y);
            boolean tap=pending;
            cancel();
            return tap;
        }
    }

    static Origin completed(String computer,JSONObject thread) {
        if(thread==null||computer==null||computer.isEmpty()||thread.optBoolean("metadataOnly")
                ||!MobileState.activeTurnId(thread).isEmpty())return null;
        JSONArray turns=thread.optJSONArray("turns");
        JSONObject last=turns==null||turns.length()==0?null:turns.optJSONObject(turns.length()-1);
        if(last==null||!"completed".equals(last.opt("status"))
                ||!(last.opt("id") instanceof String turn)||turn.isEmpty()
                ||!(thread.opt("id") instanceof String chat)||chat.isEmpty())return null;
        return new Origin(computer,chat,turn);
    }

    private Origin eligible(JSONObject state,JSONObject thread,String computer,String chat,
                            CharSequence draft,boolean busy) {
        if(busy||draft==null||draft.length()!=0||state==null||thread==null
                ||!computer.equals(state.opt("computer"))||!chat.equals(state.opt("selectedThreadId"))
                ||!chat.equals(thread.opt("id"))||MobileState.isMissing(state,chat))return null;
        Origin origin=completed(computer,thread);
        if(origin==null||used.contains(origin)||!MobileState.unavailableReason(state,thread,false).isEmpty()
                ||!MobileState.supports(thread,"start"))return null;
        for(String field:new String[]{"questions","approvals","attentionRequests","queuedMessages"}){
            JSONArray rows=thread.optJSONArray(field);
            if(rows!=null&&rows.length()>0)return null;
        }
        return origin;
    }

    Offer current(JSONObject state,JSONObject thread,String computer,String chat,
                  CharSequence draft,boolean busy) {
        JSONObject hint=thread==null?null:thread.optJSONObject("promptSuggestion");
        if(hint==null||!(hint.opt("text") instanceof String text)||text.length()>16000
                ||text.codePoints().allMatch(c->Character.isWhitespace(c)||Character.isSpaceChar(c)
                    ||Character.getType(c)==Character.FORMAT)||!SlashCommands.action(text).isEmpty())return null;
        Origin origin=eligible(state,thread,computer,chat,draft,busy);
        return origin!=null&&origin.turn().equals(hint.opt("turnId"))?new Offer(origin,text):null;
    }

    // A focus change can race a state broadcast. Prefer the latest offer or
    // withdrawal, but only when the same completed turn is already displayed.
    Offer forDisplay(JSONObject state,JSONObject thread,JSONObject latest,String computer,
                     String chat,CharSequence draft,boolean busy) {
        if(busy||draft==null||draft.length()!=0||latest==null)return null;
        if(state==latest)return current(state,thread,computer,chat,draft,false);
        Offer fresh=current(latest,SessionTarget.findThread(latest,chat),computer,chat,draft,false);
        return fresh!=null&&fresh.origin().equals(eligible(state,thread,computer,chat,draft,false))
                ?fresh:null;
    }

    boolean refreshOnReturn(long awayMs,JSONObject state,JSONObject thread,String computer,
                            String chat,CharSequence draft,boolean busy) {
        // Keep the live long-poll for short interruptions and running chats.
        return awayMs>=15000&&thread!=null&&"native".equals(thread.opt("connectionMode"))
                &&"idle".equals(thread.opt("runtimeStatus"))&&!thread.has("promptSuggestion")
                &&eligible(state,thread,computer,chat,draft,busy)!=null;
    }

    // A successful send can arrive before the next state poll. Keep only IDs
    // to avoid redisplaying a stale suggestion while the next turn starts.
    void acknowledged(String computer,ChatDrafts.Receipt receipt) {
        if(receipt.status!=ChatDrafts.Status.ACCEPTED||!"start".equals(receipt.op)||receipt.turn.isEmpty())return;
        Origin origin=new Origin(computer,receipt.chat,receipt.turn);
        if(used.add(origin)&&used.size()>128)used.remove(used.iterator().next());
    }
}
