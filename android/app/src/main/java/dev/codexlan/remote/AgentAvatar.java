package dev.codexlan.remote;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Agent badges in desktop index order. All geometry uses a 16-unit canvas. */
final class AgentAvatar extends Drawable {
    private static final int[] COLORS = {
        0xffff9c2c, 0xffee569f, 0xff3689eb, 0xfffa6062, 0xff1895aa,
        0xff9e90bf, 0xff42ba96, 0xff7dcc60, 0xffffcd0f, 0xffa47af5
    };
    private static final int[] PALETTE = {
        0,1,2,3,4,5,6,7,8,9, 8,0,3,1,9,2,6,4,5, 0,3,1,9,2,7,6,4,5
    };
    private final Path base = new Path(), accent = new Path();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint detail = new Paint(Paint.ANTI_ALIAS_FLAG);

    AgentAvatar(int index, boolean dark) {
        int id = Math.floorMod(index, PALETTE.length);
        int color = COLORS[PALETTE[id]];
        int light = tint(color, 255, dark ? 0.34f : 0.20f);
        int shade = tint(color, 0, dark ? 0.30f : 0.43f);
        fill.setShader(new LinearGradient(-5,-5,5,5, light,shade, Shader.TileMode.CLAMP));
        detail.setShader(new LinearGradient(-4,4,4,-4, light,color, Shader.TileMode.CLAMP));
        geometry(id);
    }

    private static int tint(int color, int target, float amount) {
        float scale = 1-amount, add = target*amount;
        return Color.rgb(Math.round(Color.red(color)*scale+add),
                         Math.round(Color.green(color)*scale+add),
                         Math.round(Color.blue(color)*scale+add));
    }

    private void geometry(int id) {
        switch (id) {
            case 0: star(base,8,8,5.7f); star(accent,4,5.2f,3); break;
            case 1: petals(4,0,4,2.7f,0); break;
            case 2: petals(4,45,4.5f,3.3f,0); break;
            case 3: petals(4,45,5,3.1f,2); break;
            case 4: petals(2,45,3.8f,3.8f,0); break;
            case 5: star(base,4,8,4.8f); star(accent,4,5,2.1f); break;
            case 6: case 15: base.addCircle(0,0,7,Path.Direction.CW); break;
            case 7: pinwheel(8,1.5f); break;
            case 8: petals(8,0,5.1f,2.1f,2); break;
            case 9: star(base,4,7.8f,4); petals(4,0,3.5f,1.7f,0); break;
            case 10: petals(8,0,4,1.7f,0); break;
            case 11: pinwheel(4,0); break;
            case 12: petals(4,0,4.7f,3.2f,1.6f); break;
            case 13: petals(6,0,4.65f,2.15f,0); break;
            case 14: petals(4,0,4,2,0); satellites(45,1.1f); break;
            case 16: base.addCircle(0,0,7,Path.Direction.CW); star(accent,4,6,2.8f); break;
            case 17:
                base.moveTo(-6.5f,-6.5f);base.lineTo(6.5f,-6.5f);
                base.quadTo(1,0,6.5f,6.5f);base.lineTo(-6.5f,6.5f);
                base.quadTo(-1,0,-6.5f,-6.5f);base.close();star(accent,4,4,2);break;
            case 18: satellites(45,3.6f); break;
            case 19: star(base,8,8,5); star(accent,8,5,3); break;
            case 20: petals(6,30,4.2f,2.6f,0); break;
            case 21: petals(4,45,4.3f,2.9f,0); satellites(0,1); break;
            case 22: star(base,4,7.8f,4.7f); star(accent,4,4.6f,2.6f); break;
            case 23: star(base,4,7.8f,5.8f); break;
            case 24: pinwheel(8,0); break;
            case 25: petals(3,0,4.4f,2.8f,0); break;
            case 26: petals(8,0,4.8f,2.4f,0); break;
            case 27: base.addCircle(0,0,7,Path.Direction.CW); star(accent,4,6,4.2f); break;
        }
    }

    private void petals(int count, float angle, float radius, float width, float inner) {
        Path petal = new Path();
        petal.addOval(-width,-7.5f,width,-inner,Path.Direction.CW);
        for (int i=0;i<count;i++) {
            float degrees = angle + i*360f/count;
            Matrix turn = new Matrix();
            turn.setRotate(degrees);
            base.addPath(petal, turn);
            if (i%2==0) {
                turn.setScale(.78f,.78f);
                turn.postTranslate(0,-.22f*radius);
                turn.postRotate(degrees);
                accent.addPath(petal, turn);
            }
        }
        if (inner==0) accent.addCircle(0,0,1.6f,Path.Direction.CW);
    }

    private void pinwheel(int count, float inner) {
        Path blade = new Path();
        blade.moveTo(0,-inner);
        blade.quadTo(-2,-5,0,-7.8f);
        blade.quadTo(5,-5,0,-inner);
        blade.close();
        for (int i=0;i<count;i++) {
            Matrix turn = new Matrix();
            turn.setRotate(i*360f/count);
            (i%2==0 ? base : accent).addPath(blade,turn);
        }
    }

    private void satellites(float angle, float radius) {
        Path point = new Path();
        star(point,4,radius,.5f*radius);
        for (int i=0;i<4;i++) {
            Matrix turn = new Matrix();
            turn.setTranslate(0,radius>2?-4.8f:-6.8f);
            turn.postRotate(angle+90*i);
            accent.addPath(point,turn);
        }
    }

    private static void star(Path path, int tips, float outer, float inner) {
        path.moveTo(0,-outer);
        for (int i=1;i<tips*2;i++) {
            double a = i*Math.PI/tips;
            float r = i%2==0 ? outer : inner;
            path.lineTo((float)Math.sin(a)*r, -(float)Math.cos(a)*r);
        }
        path.close();
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float scale = Math.min(bounds.width(), bounds.height())/16f;
        canvas.save();
        canvas.translate(bounds.exactCenterX(),bounds.exactCenterY());
        canvas.scale(scale,scale);
        canvas.drawPath(base,fill);
        canvas.drawPath(accent,detail);
        canvas.restore();
    }
    @Override public void setAlpha(int alpha) { fill.setAlpha(alpha); detail.setAlpha(alpha); invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { fill.setColorFilter(filter); detail.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
