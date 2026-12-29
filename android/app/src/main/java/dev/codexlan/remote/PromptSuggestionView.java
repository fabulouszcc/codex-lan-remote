package dev.codexlan.remote;

import android.app.Dialog;
import android.text.Layout;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Objects;
import java.util.function.Consumer;

/** Keep the editor itself tappable for normal typing. Only the separate
 * action (or a hardware Tab key) turns a desktop hint into an editable draft. */
final class PromptSuggestionView extends LinearLayout {
    private final EditText editor;
    private final CharSequence placeholder;
    private final CharSequence description;
    private final int editorGravity;
    private final TextView hint;
    private final PreviewScroll scroll;
    private final Button accept;
    private final Consumer<PromptSuggestions.Offer> fill;
    private PromptSuggestions.Offer shown;
    private Dialog preview;

    PromptSuggestionView(EditText input,Consumer<PromptSuggestions.Offer> fill) {
        super(input.getContext());
        editor=input;
        placeholder=input.getHint();
        description=input.getContentDescription();
        editorGravity=input.getGravity();
        this.fill=fill;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setBaselineAligned(false);
        // Only the empty editor has an overlay. The editor keeps input focus
        // and the real draft always uses its own native selection and scroll.
        hint=new TextView(getContext());
        hint.setTextColor(input.getHintTextColors());
        hint.setTypeface(input.getTypeface());
        hint.setTextSize(TypedValue.COMPLEX_UNIT_PX,input.getTextSize());
        hint.setLetterSpacing(input.getLetterSpacing());
        hint.setIncludeFontPadding(input.getIncludeFontPadding());
        hint.setFallbackLineSpacing(true);
        hint.setLineSpacing(input.getLineSpacingExtra(),input.getLineSpacingMultiplier());
        hint.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
        hint.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        hint.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        hint.setGravity(Gravity.START|Gravity.TOP);
        hint.setPadding(input.getCompoundPaddingLeft(),0,input.getCompoundPaddingRight(),0);
        scroll=new PreviewScroll(input);
        scroll.addView(hint,new FrameLayout.LayoutParams(-1,-2));
        scroll.setVisibility(GONE);
        FrameLayout slot=new FrameLayout(getContext());
        slot.addView(editor,new FrameLayout.LayoutParams(-1,-2));
        slot.addView(scroll,new FrameLayout.LayoutParams(-1,-2));
        addView(slot,new LayoutParams(0,-2,1));
        accept=new Button(getContext(),null,android.R.attr.borderlessButtonStyle);
        accept.setText("填入");
        accept.setSingleLine();
        accept.setAllCaps(false);
        accept.setTextSize(14);
        accept.setTypeface(TranscriptFont.body());
        accept.setTextColor(UiPalette.of(getContext()).accent);
        accept.setPadding(dp(8),0,dp(8),0);
        accept.setMinimumWidth(dp(48));
        accept.setMinWidth(dp(48));
        accept.setMinimumHeight(dp(46));
        accept.setMinHeight(dp(46));
        accept.setContentDescription("填入推荐指令，长按查看全文");
        accept.setVisibility(GONE);
        accept.setOnClickListener(v->{if(shown!=null)fill.accept(shown);});
        accept.setOnLongClickListener(v->{
            PromptSuggestions.Offer offer=shown;
            if(offer==null)return false;
            preview=new AppSheet(getContext(),"推荐指令","edit").message(offer.text())
                    .primary("填入输入框",()->fill.accept(offer)).cancel("取消").show();
            preview.setOnDismissListener(d->{if(preview==d)preview=null;});
            return true;
        });
        LayoutParams action=new LayoutParams(-2,-2);
        action.gravity=Gravity.TOP;
        addView(accept,action);
        editor.setOnKeyListener((view,key,event)->{
            if(shown==null||key!=KeyEvent.KEYCODE_TAB||event.getAction()!=KeyEvent.ACTION_DOWN
                    ||!event.hasNoModifiers()||event.getRepeatCount()!=0)return false;
            fill.accept(shown);
            return true;
        });
    }

    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}

    private final class PreviewScroll extends ScrollView {
        private final PromptSuggestions.Tap tap;
        PreviewScroll(EditText input){
            super(input.getContext());
            tap=new PromptSuggestions.Tap(ViewConfiguration.get(getContext()).getScaledTouchSlop());
            setPadding(0,input.getCompoundPaddingTop(),0,input.getCompoundPaddingBottom());
            setClipToPadding(true);
            setFocusable(false);
            setClickable(true);
            setContentDescription("推荐指令，轻点输入，上下滑动查看全文");
            setOverScrollMode(OVER_SCROLL_NEVER);
            setVerticalScrollBarEnabled(false);
        }

        @Override protected void onMeasure(int widthSpec,int heightSpec){
            // Measure the complete text at its final width, then cap only the
            // viewport. Fallback fonts and emoji may change individual heights.
            super.onMeasure(widthSpec,heightSpec);
            Layout layout=hint.getLayout();
            int room=MeasureSpec.getMode(heightSpec)==MeasureSpec.UNSPECIFIED?0:MeasureSpec.getSize(heightSpec);
            int lines=PromptSuggestions.previewLines(room,hint.getLineHeight());
            if(layout!=null&&layout.getLineCount()>lines){
                int cap=getPaddingTop()+layout.getLineBottom(lines-1)+getPaddingBottom();
                if(cap<getMeasuredHeight())setMeasuredDimension(getMeasuredWidth(),cap);
            }
        }

        void reset(){
            tap.cancel();
            scrollTo(0,0);
            fling(0); // cancel any momentum left over from the previous offer
        }

        @Override protected void onScrollChanged(int x,int y,int oldX,int oldY){
            super.onScrollChanged(x,y,oldX,oldY);
            if(tap!=null&&y!=oldY)tap.cancel();
        }

        @Override public boolean onTouchEvent(MotionEvent event){
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN)tap.down(event.getX(),event.getY());
            else if(action==MotionEvent.ACTION_MOVE)tap.move(event.getX(),event.getY());
            else if(action!=MotionEvent.ACTION_UP)tap.cancel();
            boolean handled=super.onTouchEvent(event);
            if(action==MotionEvent.ACTION_UP&&tap.up(event.getX(),event.getY()))performClick();
            return handled;
        }

        @Override public boolean performClick(){
            super.performClick();
            PromptSuggestions.Offer target=shown;
            if(target==null||editor.length()!=0||!editor.requestFocus())return false;
            editor.post(()->{
                if(target.equals(shown)&&editor.isAttachedToWindow()&&editor.hasFocus()&&editor.hasWindowFocus())
                    getContext().getSystemService(InputMethodManager.class).showSoftInput(editor,InputMethodManager.SHOW_IMPLICIT);
            });
            return true;
        }
    }

    void bind(PromptSuggestions.Offer next) {
        if(editor.length()!=0)next=null;
        if(Objects.equals(shown,next))return;
        if(preview!=null)preview.dismiss();
        accept.cancelPendingInputEvents();
        accept.setPressed(false);
        scroll.reset();
        shown=next;
        editor.setHint(next==null?placeholder:null);
        editor.setContentDescription(next==null?description:placeholder);
        editor.setGravity(next==null?editorGravity:Gravity.START|Gravity.TOP);
        hint.setText(next==null?"":next.text());
        scroll.setVisibility(next==null?GONE:VISIBLE);
        accept.setVisibility(next==null?GONE:VISIBLE);
    }

    @Override protected void onDetachedFromWindow(){
        if(preview!=null)preview.dismiss();
        super.onDetachedFromWindow();
    }
}
