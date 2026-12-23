package dev.codexlan.remote;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Shader;
import android.widget.TextView;

/** One soft highlight passes over the active label, then rests for two seconds. */
final class LiveLabel extends TextView {
    private final Matrix matrix=new Matrix();
    private final int base,light;
    private LinearGradient gradient;
    private ValueAnimator sweep;
    private float offset;
    LiveLabel(Context context,String value,int size){
        this(context,value,size,UiPalette.of(context).muted);
    }
    LiveLabel(Context context,String value,int size,int color){
        super(context);
        UiPalette colors=UiPalette.of(context);base=color;light=colors.foreground;
        setTypeface(TranscriptFont.body());setTextColor(base);setText(value);setTextSize(size);
        setIncludeFontPadding(false);
    }
    @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){
        super.onSizeChanged(width,height,oldWidth,oldHeight);
        if(width>0)gradient=new LinearGradient(0,0,width,0,new int[]{base,light,light,base},
            new float[]{0,.4f,.6f,1},Shader.TileMode.CLAMP);
    }
    @Override public void onVisibilityAggregated(boolean visible){
        super.onVisibilityAggregated(visible);
        if(visible&&ValueAnimator.areAnimatorsEnabled()){
            if(sweep!=null)return;
            sweep=ValueAnimator.ofFloat(-1,1,1,1);sweep.setDuration(3000);
            sweep.setInterpolator(new android.view.animation.LinearInterpolator());
            sweep.setRepeatCount(ValueAnimator.INFINITE);
            sweep.addUpdateListener(a->{float x=(float)a.getAnimatedValue();if(x!=offset){offset=x;invalidate();}});
            sweep.start();
        }else stop();
    }
    private void stop(){
        if(sweep!=null){sweep.cancel();sweep=null;}
        getPaint().setShader(null);
    }
    @Override protected void onDetachedFromWindow(){stop();super.onDetachedFromWindow();}
    @Override protected void onDraw(Canvas canvas){
        if(sweep!=null&&gradient!=null){
            matrix.setTranslate(offset*getWidth(),0);gradient.setLocalMatrix(matrix);
            getPaint().setShader(gradient);
        }
        super.onDraw(canvas);
    }
}
