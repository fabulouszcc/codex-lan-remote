package dev.codexlan.remote;

import android.graphics.Typeface;
import android.os.Build;
import java.io.File;

/** Keep Codex text in a neutral sans face even on phones with theme overlays.
 * Use only system-provided fonts and preserve Android's emoji fallback. */
final class TranscriptFont {
    private TranscriptFont() {}
    private static final Typeface BODY=load();
    static Typeface body(){return BODY;}
    private static Typeface load(){
        if(Build.VERSION.SDK_INT>=29)try{return SystemFaces.create();}
        catch(Exception ignored){ /* Optional system fonts vary by device. */ }
        return Typeface.SANS_SERIF;
    }

    @android.annotation.TargetApi(29)
    private static class SystemFaces {
        static Typeface create() throws java.io.IOException {
            File latin=new File("/system/fonts/Roboto-Regular.ttf");
            File chinese=new File("/system/fonts/NotoSansCJK-Regular.ttc");
            if(!latin.isFile()||!chinese.isFile())return Typeface.SANS_SERIF;
            android.graphics.fonts.Font regular=new android.graphics.fonts.Font.Builder(latin).build();
            android.graphics.fonts.Font cjk=new android.graphics.fonts.Font.Builder(chinese).setTtcIndex(2).build();
            return new Typeface.CustomFallbackBuilder(new android.graphics.fonts.FontFamily.Builder(regular).build())
                .addCustomFallback(new android.graphics.fonts.FontFamily.Builder(cjk).build())
                .setSystemFallback("sans-serif").build();
        }
    }
}
