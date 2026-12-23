package dev.codexlan.remote;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only the live turn, never a staged next-turn selection, owns this clock. */
final class RunClock extends TextView {
    private long started;
    private boolean persistent;
    private final Runnable tick=new Runnable(){
        @Override public void run(){
            if(started<=0||!isShown()||getWindowVisibility()!=VISIBLE)return;
            long elapsed=Math.max(0,System.currentTimeMillis()-started);
            setText(ChatRows.clockLabel(persistent,elapsed));
            postDelayed(this,1000-elapsed%1000);
        }
    };
    RunClock(Context context){
        super(context);setTypeface(TranscriptFont.body());setTextSize(13);
        setFontFeatureSettings("tnum");setGravity(Gravity.CENTER);setIncludeFontPadding(false);
        setVisibility(GONE);setCompoundDrawablePadding(dp(6));
    }
    private int dp(int value){return Math.round(getResources().getDisplayMetrics().density*value);}
    void bind(JSONObject thread){
        String active=thread==null?"":MobileState.activeTurnId(thread);
        JSONObject activity=thread==null?null:thread.optJSONObject("activity");
        long start=active.isEmpty()||activity==null?0:activity.optLong("startedAtMs");
        if(!active.isEmpty()&&start<=0){
            JSONArray turns=thread.optJSONArray("turns");
            for(int i=turns==null?-1:turns.length()-1;i>=0;i--){
                JSONObject turn=turns.optJSONObject(i);
                if(turn!=null&&active.equals(turn.optString("id"))){start=turn.optLong("startedAtMs");break;}
            }
        }
        boolean mode=ChatRows.persistent(thread);
        if(start==started&&mode==persistent)return;
        removeCallbacks(tick);started=start;persistent=mode;
        if(started<=0){setVisibility(GONE);return;}
        UiPalette colors=UiPalette.of(getContext());
        setTextColor(mode?colors.foreground:colors.muted);
        setPadding(dp(12),dp(mode?7:3),dp(12),dp(mode?7:3));
        if(mode){
            GradientDrawable pill=new GradientDrawable();
            pill.setCornerRadius(dp(22));pill.setColor(colors.dark?0xff2b2b2b:0xfff1f1f2);
            setBackground(pill);
            UiIcon infinity=new UiIcon("progress",colors.dark?0xffb09bee:0xff7651bd);
            infinity.setBounds(0,0,dp(17),dp(17));setCompoundDrawables(infinity,null,null,null);
        }else{setBackground(null);setCompoundDrawables(null,null,null,null);}
        setVisibility(VISIBLE);removeCallbacks(tick);tick.run();
    }
    @Override public void onVisibilityAggregated(boolean visible){
        super.onVisibilityAggregated(visible);removeCallbacks(tick);if(visible)tick.run();
    }
    @Override protected void onDetachedFromWindow(){removeCallbacks(tick);super.onDetachedFromWindow();}
}
