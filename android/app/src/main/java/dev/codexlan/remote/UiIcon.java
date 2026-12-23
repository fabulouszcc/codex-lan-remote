package dev.codexlan.remote;

import android.graphics.*;
import android.graphics.drawable.Drawable;

/** Small vector controls, independent of emoji fonts and screen density. */
final class UiIcon extends Drawable {
    private final String name;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    UiIcon(String name, int color) { this.name = name; paint.setColor(color); paint.setStrokeWidth(1.8f); paint.setStyle(Paint.Style.STROKE); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND); }
    @Override public void draw(Canvas canvas) {
        canvas.save(); canvas.translate(getBounds().left, getBounds().top); canvas.scale(getBounds().width()/24f, getBounds().height()/24f);
        switch (name) {
            case "link":
                canvas.save();canvas.rotate(-45,12,12);
                canvas.drawArc(1,8,9,16,90,180,false,paint);canvas.drawArc(15,8,23,16,-90,180,false,paint);
                line(canvas,5,8,9,8);line(canvas,5,16,9,16);line(canvas,15,8,19,8);line(canvas,15,16,19,16);
                line(canvas,8,12,16,12);canvas.restore();break;
            case "globe":canvas.drawCircle(12,12,9,paint);canvas.drawOval(8,3,16,21,paint);line(canvas,3,12,21,12);break;
            case "external":{
                Path p=new Path();p.moveTo(10,5);p.lineTo(5,5);p.quadTo(3,5,3,7);p.lineTo(3,19);p.quadTo(3,21,5,21);
                p.lineTo(17,21);p.quadTo(19,21,19,19);p.lineTo(19,14);canvas.drawPath(p,paint);
                line(canvas,10,14,21,3);line(canvas,14,3,21,3);line(canvas,21,3,21,10);break;
            }
            case "shield":{
                Path p=new Path();p.moveTo(12,2);p.quadTo(8,5,4,5);p.lineTo(4,11);p.quadTo(4,18,12,22);
                p.quadTo(20,18,20,11);p.lineTo(20,5);p.quadTo(16,5,12,2);canvas.drawPath(p,paint);
                line(canvas,9,12,11,14);line(canvas,11,14,15,10);break;
            }
            case "warning":{
                Path p=new Path();p.moveTo(10.4f,4);p.quadTo(12,1,13.6f,4);p.lineTo(22,18);p.quadTo(23,21,20,21);
                p.lineTo(4,21);p.quadTo(1,21,2,18);p.close();canvas.drawPath(p,paint);
                line(canvas,12,9,12,13);canvas.drawPoint(12,17,paint);break;
            }
            case "help":canvas.drawCircle(12,12,9,paint);canvas.drawArc(9,7,15,12,190,260,false,paint);line(canvas,12,12,12,13);canvas.drawPoint(12,17,paint);break;
            case "info":canvas.drawCircle(12,12,9,paint);line(canvas,12,11,12,16);canvas.drawPoint(12,7.5f,paint);break;
            case "refresh":
                canvas.drawArc(3,3,21,21,200,135,false,paint);line(canvas,20.5f,3,20.5f,8);line(canvas,20.5f,8,15.5f,8);
                canvas.drawArc(3,3,21,21,20,135,false,paint);line(canvas,3.5f,21,3.5f,16);line(canvas,3.5f,16,8.5f,16);break;
            case "trash":
                line(canvas,3,6,21,6);line(canvas,9,3,15,3);line(canvas,5,6,6,21);line(canvas,6,21,18,21);
                line(canvas,18,21,19,6);line(canvas,10,10,10,17);line(canvas,14,10,14,17);break;
            case "bell":{
                Path p=new Path();p.moveTo(4,17);p.quadTo(6,14,6,10);p.cubicTo(6,1,18,1,18,10);
                p.quadTo(18,14,20,17);p.close();canvas.drawPath(p,paint);canvas.drawArc(10,18,14,22,20,140,false,paint);break;
            }
            case "moon":{
                Path p=new Path();p.moveTo(10,3);p.cubicTo(-1,6,2,22,13,21);p.quadTo(19,20,21,14);
                p.cubicTo(13,17,7,10,10,3);canvas.drawPath(p,paint);break;
            }
            case "sun":canvas.drawCircle(12,12,4.5f,paint);canvas.save();for(int i=0;i<8;i++){line(canvas,12,2,12,4);canvas.rotate(45,12,12);}canvas.restore();break;
            case "wifi":
                for(int r:new int[]{14,9,4})canvas.drawArc(12-r,20-r,12+r,20+r,225,90,false,paint);
                canvas.drawPoint(12,20,paint);break;
            case "network":
                canvas.drawCircle(12,5,3,paint);canvas.drawCircle(5,18,3,paint);canvas.drawCircle(19,18,3,paint);
                line(canvas,10.5f,8,6.5f,15);line(canvas,13.5f,8,17.5f,15);line(canvas,8,18,16,18);break;
            case "palette":
                canvas.drawCircle(12,12,9,paint);paint.setStyle(Paint.Style.FILL);canvas.drawArc(3,3,21,21,90,180,true,paint);paint.setStyle(Paint.Style.STROKE);break;
            case "progress":Path loop=new Path();loop.moveTo(12,12);loop.cubicTo(4,0,0,16,7,16);loop.cubicTo(12,16,13,8,17,8);loop.cubicTo(24,8,20,24,12,12);canvas.drawPath(loop,paint);break;
            case "copy": canvas.drawRoundRect(8,8,20,21,2,2,paint);Path copy=new Path();copy.moveTo(15,5);copy.quadTo(15,3,13,3);copy.lineTo(5,3);copy.quadTo(3,3,3,5);copy.lineTo(3,14);copy.quadTo(3,16,5,16);canvas.drawPath(copy,paint);break;
            case "check":line(canvas,4,12,10,18);line(canvas,10,18,20,6);break;
            case "expand":line(canvas,6,9,12,15);line(canvas,12,15,18,9);break;
            case "down":line(canvas,12,4,12,20);line(canvas,5,13,12,20);line(canvas,19,13,12,20);break;
            case "agents":canvas.drawCircle(9,8,3,paint);canvas.drawArc(3,13,15,23,180,180,false,paint);canvas.drawArc(13,5,19,11,270,180,false,paint);canvas.drawArc(12,13,21,23,270,90,false,paint);break;
            case "panel":canvas.drawRoundRect(2,4,22,20,3,3,paint);line(canvas,9,4,9,20);break;
            case "terminal":canvas.drawRoundRect(2,3,22,21,4,4,paint);line(canvas,6,8,10,12);line(canvas,10,12,6,16);line(canvas,13,16,17,16);break;
            case "edit":Path pen=new Path();pen.moveTo(4,20);pen.lineTo(5,15);pen.lineTo(16,4);pen.quadTo(18,2,20,4);pen.quadTo(22,6,20,8);pen.lineTo(9,19);pen.close();canvas.drawPath(pen,paint);line(canvas,14,6,18,10);break;
            case "clock":canvas.drawCircle(12,12,9,paint);line(canvas,12,7,12,12);line(canvas,12,12,15,14);break;
            case "mic":canvas.drawRoundRect(9,3,15,15,3,3,paint);canvas.drawArc(5,5,19,19,0,180,false,paint);line(canvas,12,19,12,22);break;
            case "voice":line(canvas,5,10,5,14);line(canvas,8.5f,6,8.5f,18);line(canvas,12,9,12,15);line(canvas,15.5f,4,15.5f,20);line(canvas,19,10,19,14);break;
            case "plus":line(canvas,12,5,12,19);line(canvas,5,12,19,12);break;
            case "pin":Path pin=new Path();pin.moveTo(8,3);pin.lineTo(16,3);pin.lineTo(15,11);pin.lineTo(19,15);pin.lineTo(5,15);pin.lineTo(9,11);pin.close();canvas.drawPath(pin,paint);line(canvas,12,15,12,22);break;
            case "folder": Path folder=new Path();folder.moveTo(3,7);folder.lineTo(3,5);folder.quadTo(3,3,5,3);folder.lineTo(10,3);folder.lineTo(12,6);folder.lineTo(20,6);folder.quadTo(22,6,22,8);folder.lineTo(20,20);folder.lineTo(3,20);folder.close();canvas.drawPath(folder,paint);line(canvas,3,9,21,9);break;
            case "phone": canvas.drawRoundRect(6,2,18,22,3,3,paint);line(canvas,10,5,14,5);line(canvas,11,19,13,19);break;
            case "desktop": canvas.drawRoundRect(2,3,22,17,2,2,paint);line(canvas,12,17,12,22);line(canvas,7,22,17,22);break;
            case "download": line(canvas,12,3,12,15);line(canvas,7,10,12,15);line(canvas,12,15,17,10);line(canvas,4,16,4,21);line(canvas,4,21,20,21);line(canvas,20,21,20,16);break;
            case "close": line(canvas,6,6,18,18);line(canvas,18,6,6,18);break;
            case "more": for(int i=0;i<3;i++)canvas.drawCircle(5+i*7,12,1,paint);break;
            case "file": Path file=new Path();file.moveTo(7,3);file.lineTo(14,3);file.lineTo(19,8);file.lineTo(19,21);file.lineTo(5,21);file.lineTo(5,3);file.close();canvas.drawPath(file,paint);line(canvas,14,3,14,8);line(canvas,14,8,19,8);line(canvas,8,13,16,13);line(canvas,8,17,14,17);break;
            case "image": canvas.drawRoundRect(3,3,21,21,3,3,paint);canvas.drawCircle(8,8,1.4f,paint);line(canvas,4,18,10,12);line(canvas,10,12,14,16);line(canvas,14,16,17,13);line(canvas,17,13,21,17);break;
            case "images":{
                Path rear=new Path();rear.moveTo(8,6);rear.lineTo(8.2f,4.6f);
                rear.quadTo(8.6f,1.6f,11.8f,2.1f);rear.lineTo(19.4f,3.3f);
                rear.quadTo(22.6f,3.8f,22,7);rear.lineTo(20.8f,14.5f);
                rear.quadTo(20.4f,17.2f,17.2f,17);canvas.drawPath(rear,paint);
                canvas.save();canvas.rotate(-10,9.5f,14);
                canvas.drawRoundRect(2.5f,7,16.5f,21,3.6f,3.6f,paint);
                canvas.drawPoint(11.8f,11.2f,paint);
                Path hills=new Path();hills.moveTo(2.8f,17);hills.lineTo(5.4f,14.7f);
                hills.quadTo(7.1f,13,9,14.8f);hills.lineTo(14.5f,20.1f);
                canvas.drawPath(hills,paint);canvas.restore();break;
            }
            case "book":{
                Path pages=new Path();pages.moveTo(12,21);
                pages.quadTo(7,18.5f,3.7f,18.7f);pages.quadTo(2.5f,18.7f,2.5f,17.4f);
                pages.lineTo(2.5f,6.5f);pages.quadTo(2.5f,5,5.7f,5.6f);
                pages.moveTo(12,21);pages.quadTo(10,17.8f,6.5f,16.2f);
                pages.quadTo(5.7f,15.8f,5.7f,14.9f);pages.lineTo(5.7f,3.7f);
                pages.quadTo(5.7f,2.3f,7,3);pages.quadTo(10,4.5f,12,7.3f);
                pages.quadTo(15.5f,5.2f,20.2f,5.2f);pages.quadTo(21.5f,5.2f,21.5f,6.5f);
                pages.lineTo(21.5f,17.4f);pages.quadTo(21.5f,18.7f,20.2f,18.7f);
                pages.quadTo(16,18.7f,12,21);pages.lineTo(12,7.3f);
                canvas.drawPath(pages,paint);break;
            }
            case "scan": line(canvas,4,9,4,4);line(canvas,4,4,9,4);line(canvas,15,4,20,4);line(canvas,20,4,20,9);line(canvas,20,15,20,20);line(canvas,20,20,15,20);line(canvas,9,20,4,20);line(canvas,4,20,4,15);line(canvas,7,12,17,12);break;
            case "bolt-filled": Path bolt=new Path();bolt.moveTo(13,3);bolt.lineTo(5,13);bolt.lineTo(11,13);bolt.lineTo(9,21);bolt.lineTo(19,10);bolt.lineTo(13,10);bolt.close();paint.setStyle(Paint.Style.FILL);canvas.drawPath(bolt,paint);paint.setStyle(Paint.Style.STROKE);break;
            case "search": canvas.drawCircle(10.5f,10.5f,6.5f,paint);line(canvas,15.5f,15.5f,20,20);break;
            case "bolt": line(canvas,13,3,5,13); line(canvas,5,13,11,13); line(canvas,11,13,9,21); line(canvas,9,21,19,10); line(canvas,19,10,13,10); line(canvas,13,10,13,3); break;
            case "reset": canvas.drawArc(4,4,20,20,-145,310,false,paint); line(canvas,4,4,4,10); line(canvas,4,10,10,10); break;
            case "menu": line(canvas,4,7,20,7); line(canvas,4,12,16,12); line(canvas,4,17,20,17); break;
            case "send": line(canvas,12,19,12,5); line(canvas,6,11,12,5); line(canvas,12,5,18,11); break;
            case "stop": paint.setStyle(Paint.Style.FILL);canvas.drawRoundRect(5,5,19,19,2,2,paint);paint.setStyle(Paint.Style.STROKE); break;
            case "back": line(canvas,19,12,5,12); line(canvas,5,12,11,6); line(canvas,5,12,11,18); break;
            case "settings": canvas.drawCircle(12,12,4,paint); canvas.drawCircle(12,12,8,paint); for(int i=0;i<8;i++){double a=i*Math.PI/4; line(canvas,12+(float)Math.cos(a)*8,12+(float)Math.sin(a)*8,12+(float)Math.cos(a)*10,12+(float)Math.sin(a)*10);} break;
            case "chevron":
            default: line(canvas,9,6,15,12); line(canvas,15,12,9,18);
        }
        canvas.restore();
    }
    private void line(Canvas c,float x,float y,float a,float b){c.drawLine(x,y,a,b,paint);}
    @Override public void setAlpha(int alpha){paint.setAlpha(alpha);invalidateSelf();}
    @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);}
    @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
}
