package dev.codexlan.remote;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONObject;

/** A single page of a pending question, outside the recycled conversation rows. */
final class QuestionForm extends LinearLayout {
    interface Submit { void send(QuestionForm card); }
    private final UiPalette palette;
    private final boolean readOnly;
    private final Runnable toggle;
    private final Submit submit;
    private final QuestionAnswers model;
    private final ArrayList<RadioButton> choices=new ArrayList<>();
    private EditText custom;
    private TextView next;
    private boolean submitting;

    QuestionForm(Context context,QuestionAnswers model,boolean readOnly,Runnable toggle,Submit submit){
        super(context);
        this.model=model;this.readOnly=readOnly;this.toggle=toggle;this.submit=submit;
        palette=UiPalette.of(context);
        setOrientation(VERTICAL);
        setPadding(dp(14),dp(5),dp(14),dp(10));
        setBackground(box(palette.dark?0xff242424:0xfffafafa,18,palette.dark?0xff414141:0xffdfdfdf));
        drawPage();
    }

    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private GradientDrawable box(int color,int radius,int border){
        GradientDrawable shape=new GradientDrawable();shape.setCornerRadius(dp(radius));shape.setColor(color);
        if(border!=0)shape.setStroke(dp(1),border);
        return shape;
    }
    private TextView label(String text,int size,int color){
        TextView view=new TextView(getContext());
        view.setText(text);view.setTextSize(size);view.setTextColor(color);
        view.setTypeface(TranscriptFont.body());view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }
    private TextView action(String text,Runnable onClick){
        TextView view=label(text,14,palette.foreground);
        view.setGravity(Gravity.CENTER);view.setMinHeight(dp(44));view.setPadding(dp(12),0,dp(12),0);
        view.setFocusable(true);view.setOnClickListener(v->onClick.run());
        view.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName(Button.class.getName());
            }
        });
        return view;
    }
    private void closeKeyboard(){
        if(custom==null)return;
        custom.clearFocus();
        getContext().getSystemService(InputMethodManager.class).hideSoftInputFromWindow(custom.getWindowToken(),0);
    }
    private void move(int page){
        closeKeyboard();model.page=page;drawPage();
        post(()->requestRectangleOnScreen(new android.graphics.Rect(0,0,getWidth(),dp(70)),true));
    }
    private void toggleCard(){
        closeKeyboard();
        model.collapse(!model.collapsed);
        toggle.run();
        move(model.page);
    }
    void submitting(boolean value){
        submitting=value;
        if(value)closeKeyboard();
        drawPage();
    }
    private void refresh(){
        int selected=model.choice();
        for(int j=0;j<choices.size();j++){
            RadioButton option=choices.get(j);
            option.setChecked(j==selected);
            option.setBackground(j==selected?box(palette.dark?0xff263952:0xffe5effe,12,0):null);
        }
        if(custom!=null)custom.setAlpha(selected<0||model.draft().isEmpty()?1f:.6f);
        if(next!=null&&!readOnly){
            next.setEnabled(model.valid(model.page));next.setAlpha(next.isEnabled()?1f:.42f);
        }
    }
    private void drawPage(){
        removeAllViews();choices.clear();custom=null;next=null;
        int index=model.page,count=model.questions.length();
        JSONObject q=model.question(index);
        LinearLayout header=new LinearLayout(getContext());header.setGravity(Gravity.CENTER_VERTICAL);
        if(toggle!=null&&model.collapsed&&!model.accepted&&!submitting){
            TextView preview=label("",14,palette.foreground);
            StringBuilder title=new StringBuilder();
            for(MarkdownInline.Run run:MarkdownInline.prompt(q.optString("title")))title.append(run.text);
            preview.setText(title);preview.setSingleLine(true);
            preview.setEllipsize(android.text.TextUtils.TruncateAt.END);
            header.addView(preview,new LayoutParams(0,-2,1));
            TextView expand=action(readOnly?"查看问题":"继续回答",this::toggleCard);
            expand.setTextColor(palette.accent);header.addView(expand);
            header.setOnClickListener(v->toggleCard());
            addView(header);return;
        }
        String caption=q.optString("header");
        if(caption.isEmpty())caption=readOnly?"需要在电脑处理":"需要你的回复";
        if(count>1)caption+="   "+(index+1)+" / "+count;
        TextView info=label(caption,13,palette.muted);info.setMinHeight(dp(38));
        header.addView(info,new LayoutParams(0,-2,1));
        if(toggle!=null&&!submitting&&!model.accepted)header.addView(action("暂不回复",this::toggleCard));
        addView(header);
        if(submitting||model.accepted){
            TextView feedback=label(model.accepted?"已提交，等待电脑确认":"正在提交回答…",15,palette.foreground);
            feedback.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);feedback.setMinHeight(dp(44));
            addView(feedback);return;
        }
        TextView title=label("",16,palette.foreground);
        title.setTypeface(TranscriptFont.body(),Typeface.BOLD);title.setAccessibilityHeading(true);
        title.setPadding(0,0,0,dp(8));title.setLineSpacing(dp(2),1f);
        MessageBody.prompt(title,q.optString("title"));addView(title);
        JSONArray options=model.options(index);
        for(int j=0;j<options.length();j++){
            int choice=j;
            String name=QuestionAnswers.label(options,j);
            JSONObject item=options.optJSONObject(j);
            String detail=item==null?"":item.optString("description");
            android.text.SpannableStringBuilder text=new android.text.SpannableStringBuilder();
            for(MarkdownInline.Run run:MarkdownInline.prompt(name))text.append(run.text);
            if(!detail.isEmpty()){
                int start=text.length();text.append("\n").append(detail);
                text.setSpan(new android.text.style.ForegroundColorSpan(palette.muted),start,text.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                text.setSpan(new android.text.style.RelativeSizeSpan(.88f),start,text.length(),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            RadioButton option=new RadioButton(getContext());
            option.setTypeface(TranscriptFont.body());
            option.setText(text);option.setTextSize(15);option.setTextColor(palette.foreground);
            option.setButtonTintList(android.content.res.ColorStateList.valueOf(readOnly?palette.muted:palette.accent));
            option.setPadding(dp(6),dp(9),dp(8),dp(9));option.setMinHeight(dp(48));
            option.setOnClickListener(v->{model.choose(choice);closeKeyboard();refresh();});
            option.setEnabled(!readOnly);
            if(!readOnly)choices.add(option);
            addView(option,new LayoutParams(-1,-2));
        }
        if(!readOnly&&model.allowsCustom(index)){
            boolean secret=q.optBoolean("isSecret");
            custom=new EditText(getContext());custom.setTextColor(palette.foreground);
            custom.setHintTextColor(palette.muted);custom.setTextSize(15);
            custom.setHint(q.optString("placeholder",options.length()>0?"其他，请填写":"输入回答"));
            custom.setSaveEnabled(false);custom.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
            custom.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_MULTI_LINE));
            custom.setTypeface(TranscriptFont.body());
            if(secret)custom.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            custom.setMaxLines(secret?1:4);custom.setMinHeight(dp(46));
            custom.setPadding(dp(12),dp(8),dp(12),dp(8));
            custom.setBackground(box(palette.background,13,palette.dark?0xff414141:0xffdedede));
            custom.setText(model.draft());custom.setSelection(custom.length());
            custom.addTextChangedListener(new TextWatcher(){
                public void beforeTextChanged(CharSequence s,int a,int b,int c){}
                public void onTextChanged(CharSequence s,int a,int b,int c){model.edit(s.toString());refresh();}
                public void afterTextChanged(Editable s){}
            });
            custom.setOnFocusChangeListener((v,focused)->{
                if(focused){model.edit(custom.getText().toString());refresh();}
            });
            LayoutParams size=new LayoutParams(-1,-2);size.topMargin=dp(6);addView(custom,size);
        }
        LinearLayout buttons=new LinearLayout(getContext());buttons.setGravity(Gravity.CENTER_VERTICAL);
        if(index>0)buttons.addView(action("上一题",()->move(index-1)));
        buttons.addView(label(readOnly?"请在电脑 Codex 中回答":"",13,palette.muted),new LayoutParams(0,-2,1));
        if(index+1<count||!readOnly){
            next=action(index+1<count?"下一题":"提交回答",()->{
                if(model.page+1<count){move(model.page+1);return;}
                for(int i=0;i<count;i++)if(!model.valid(i)){move(i);return;}
                submit.send(this);
            });
            next.setTextColor(palette.background);next.setBackground(box(palette.foreground,24,0));
            buttons.addView(next);
        }
        LayoutParams p=new LayoutParams(-1,-2);p.topMargin=dp(10);addView(buttons,p);
        refresh();
    }
}
