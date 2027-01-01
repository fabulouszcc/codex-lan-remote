package dev.codexlan.remote;

import android.content.Context;
import android.graphics.Rect;
import android.view.View;
import android.widget.ListView;
import android.widget.TextView;

/** Preserve the reading anchor while adjustResize animates the keyboard/draft. */
final class TranscriptListView extends ListView {
    private boolean resizing,followBottom,snapToEnd,layingOut;
    private int anchor,anchorTop,retries;
    Runnable onViewportSettled;
    TranscriptListView(Context context){super(context);}
    boolean followingResize(){return snapToEnd||(resizing&&followBottom);}
    boolean selectingText(){
        View view=findFocus();
        return view instanceof TextView&&((TextView)view).isTextSelectable()&&((TextView)view).hasSelection();
    }
    boolean endTextSelection(){
        View view=findFocus();
        if(!(view instanceof TextView)||!((TextView)view).isTextSelectable())return false;
        cancelRestore();
        view.clearFocus();
        return true;
    }
    @Override public boolean requestChildRectangleOnScreen(View child,Rect rect,boolean immediate){
        // Clearing a text selection can synchronously request another scroll.
        // ListView must finish recycling its current child array first.
        return !layingOut&&super.requestChildRectangleOnScreen(child,rect,immediate);
    }
    // Let the next text layout absorb any new line without resetting ListView selection.
    void followReply(){
        snapToEnd=true;
        retries=1;
        requestLayout();
    }
    void toBottom(){
        removeCallbacks(retry);
        if(getCount()==0){snapToEnd=false;return;}
        if(resizing)followBottom=true;
        snapToEnd=true;retries=2;
        setSelection(getCount()-1);
    }
    private final Runnable retry=()->{
        if(!snapToEnd)return;
        if(getCount()>0&&isAttachedToWindow())setSelection(getCount()-1);
        else snapToEnd=false;
    };
    @Override protected void layoutChildren(){
        if(layingOut)return;
        layingOut=true;
        try{super.layoutChildren();}finally{layingOut=false;}
        if(!snapToEnd)return;
        removeCallbacks(retry);
        if(getChildCount()==0||getLastVisiblePosition()!=getCount()-1){
            // Adapter changes and the clock/keyboard resize can arrive before
            // ListView has replaced the previous frame's child views.
            if(getCount()>0&&retries>0){retries--;postOnAnimation(retry);return;}
        }else{
            int overflow=getChildAt(getChildCount()-1).getBottom()-getHeight()+getPaddingBottom();
            if(overflow>0)scrollListBy(overflow);
        }
        snapToEnd=false;
        if(onViewportSettled!=null)onViewportSettled.run();
    }
    private void cancelRestore(){
        snapToEnd=false;resizing=false;followBottom=false;
        removeCallbacks(restore);removeCallbacks(settle);removeCallbacks(retry);
    }
    void anchorAt(int index,int top){
        cancelRestore();
        setSelectionFromTop(index,top);
    }
    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event){
        if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN)cancelRestore();
        return super.dispatchTouchEvent(event);
    }
    private final Runnable settle=()->{resizing=false;if(onViewportSettled!=null)onViewportSettled.run();};
    private final Runnable restore=()->{
        if(!resizing||getAdapter()==null)return;
        int count=getAdapter().getCount();
        if(count>0){if(followBottom)toBottom();else setSelectionFromTop(Math.min(anchor,count-1),anchorTop-getPaddingTop());}
        removeCallbacks(settle);postDelayed(settle,100);
    };
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){
        if(oldh>0&&h!=oldh&&getAdapter()!=null){
            if(!resizing){
                int count=getAdapter().getCount();View last=getChildAt(getChildCount()-1),first=getChildAt(0);
                followBottom=snapToEnd||last==null||MobileState.viewportAtBottom(count,getLastVisiblePosition(),last.getBottom(),oldh,getPaddingBottom(),Math.round(48*getResources().getDisplayMetrics().density));
                anchor=getFirstVisiblePosition();anchorTop=first==null?getPaddingTop():first.getTop();
            }
            resizing=true;removeCallbacks(restore);removeCallbacks(settle);post(restore);
        }
        super.onSizeChanged(w,h,oldw,oldh);
    }
    @Override protected void onDetachedFromWindow(){cancelRestore();super.onDetachedFromWindow();}
}
