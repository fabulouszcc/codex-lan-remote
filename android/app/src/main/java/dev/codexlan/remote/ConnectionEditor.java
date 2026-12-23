package dev.codexlan.remote;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import java.util.List;
import java.util.function.Consumer;

/** Switching tabs edits a draft. Only the explicit verification action can change routes. */
final class ConnectionEditor {
    interface Verify {
        void start(ConnectionEditor editor,String mode,String address) throws Exception;
    }
    private final Activity host;
    private final UiPalette palette;
    private final ConnectionDraft draft;
    private final AppSheet sheet;
    private final RadioButton lan,et;
    private final EditText address;
    private final TextView hint,history,network,feedback;
    private final List<String> remembered;
    private Dialog dialog;
    private boolean direct,busy;
    private Runnable cancel;

    ConnectionEditor(Activity host,String computer,ConnectionDraft draft,List<String> remembered,
                     String initialMode,Consumer<Consumer<String>> configure,Verify verify){
        this.host=host;
        this.draft=draft;
        this.remembered=remembered;
        palette=UiPalette.of(host);
        sheet=new AppSheet(host,"连接方式","wifi");
        LinearLayout form=new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setFocusableInTouchMode(true);
        RadioGroup tabs=new RadioGroup(host);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setBackground(round(palette.dark?0xff171717:0xffeeeeef,16));
        tabs.setPadding(dp(4),dp(4),dp(4),dp(4));
        lan=tab(tabs,"局域网直连");
        et=tab(tabs,"EasyTier");
        form.addView(tabs);
        hint=text("",14,palette.muted);
        hint.setPadding(0,dp(18),0,dp(8));
        form.addView(hint);
        address=new EditText(host);
        address.setId(View.generateViewId());
        address.setSingleLine(true);
        address.setTypeface(TranscriptFont.body());
        address.setHint("IP 或 IP:端口");
        address.setTextSize(16);
        address.setTextColor(palette.foreground);
        address.setHintTextColor(palette.muted);
        address.setBackgroundTintList(null);
        address.setBackground(round(palette.dark?0xff353535:0xfff3f3f5,14));
        address.setPadding(dp(14),dp(12),dp(14),dp(12));
        address.setMinHeight(dp(50));
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        form.addView(address);
        history=link("clock","从历史地址选择");
        history.setOnClickListener(v->{
            AppSheet choices=new AppSheet(host,"局域网历史地址","clock");
            for(String item:remembered)
                choices.row("wifi",display(item),null,()->fill(item));
            choices.show();
        });
        form.addView(history);
        network=link("network","配置 EasyTier 组网");
        network.setOnClickListener(v->configure.accept(value->{
            if(value==null||!showing())return;
            draft.edit(false,value);
            if(!direct)fill(value);
        }));
        form.addView(network);
        feedback=text("",13,palette.muted);
        feedback.setPadding(0,dp(6),0,0);
        feedback.setVisibility(View.GONE);
        form.addView(feedback);
        direct="lan".equals(initialMode);
        tabs.check(direct?lan.getId():et.getId());
        select();
        tabs.setOnCheckedChangeListener((group,id)->{
            draft.edit(direct,address.getText().toString());
            direct=id==lan.getId();
            select();
        });
        form.requestFocus();
        sheet.message("验证「"+computer+"」的身份后才会保存地址。").content(form)
            .validate("验证并切换",()->{
                if(busy)return false;
                try{
                    String target=MobileState.connectionAddress(address.getText().toString());
                    working(true);
                    verify.start(this,direct?"lan":"easytier",target);
                }catch(Exception e){failure("请检查电脑 IP 和端口，例如 192.168.1.10:9443");}
                return false;
            }).cancel("取消").onDismiss(()->{if(cancel!=null)cancel.run();});
        dialog=sheet.show();
    }
    boolean showing(){return dialog!=null&&dialog.isShowing()&&!host.isDestroyed()&&!host.isFinishing();}
    void onCancel(Runnable cancel){this.cancel=cancel;}
    void complete(){cancel=null;sheet.dismiss();}
    void failure(String reason){
        if(!showing())return;
        cancel=null;
        working(false);
        feedback.setTextColor(palette.dark?0xffffaaa3:0xffb32420);
        feedback.setText(reason);
        feedback.setVisibility(View.VISIBLE);
    }
    private void working(boolean value){
        busy=value;
        for(View view:new View[]{lan,et,address,network,history})view.setEnabled(!value);
        feedback.setVisibility(View.GONE);
        sheet.setPrimaryState(value?"正在验证连接…":"验证并切换",!value);
    }
    private void select(){
        for(RadioButton choice:new RadioButton[]{lan,et}){
            choice.setBackground(choice.isChecked()?round(palette.dark?0xff414141:0xffffffff,13):null);
            choice.setTextColor(choice.isChecked()?palette.foreground:palette.muted);
            choice.setTypeface(TranscriptFont.body(),choice.isChecked()?Typeface.BOLD:Typeface.NORMAL);
        }
        hint.setText(direct?"电脑局域网地址":"电脑 EasyTier 虚拟地址");
        hint.setLabelFor(address.getId());
        history.setVisibility(direct&&!remembered.isEmpty()?View.VISIBLE:View.GONE);
        network.setVisibility(direct?View.GONE:View.VISIBLE);
        fill(draft.address(direct));
    }
    private String display(String address){return address.startsWith("https://")?address.substring(8):address;}
    private void fill(String value){
        feedback.setVisibility(View.GONE);
        address.setText(display(value));
        address.setSelection(address.length());
    }
    private int dp(int n){return Math.round(n*host.getResources().getDisplayMetrics().density);}
    private GradientDrawable round(int color,int radius){
        GradientDrawable shape=new GradientDrawable();
        shape.setCornerRadius(dp(radius));shape.setColor(color);
        return shape;
    }
    private RadioButton tab(RadioGroup tabs,String name){
        RadioButton tab=new RadioButton(host);
        tab.setButtonDrawable(null);
        tab.setId(View.generateViewId());
        tab.setText(name);
        tab.setTextSize(15);
        tab.setPadding(dp(4),dp(10),dp(4),dp(10));
        tab.setMinHeight(dp(48));
        tab.setGravity(Gravity.CENTER);
        tabs.addView(tab,new RadioGroup.LayoutParams(0,-2,1));
        return tab;
    }
    private TextView text(String title,int size,int color){
        TextView label=new TextView(host);
        label.setTypeface(TranscriptFont.body());
        label.setText(title);label.setTextSize(size);label.setTextColor(color);
        return label;
    }
    private TextView link(String name,String title){
        TextView view=text(title,14,palette.accent);
        UiIcon icon=new UiIcon(name,palette.accent);
        icon.setBounds(0,0,dp(17),dp(17));
        view.setCompoundDrawablesRelative(icon,null,null,null);
        view.setCompoundDrawablePadding(dp(7));
        view.setMinHeight(dp(48));
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setFocusable(true);
        return view;
    }
}
