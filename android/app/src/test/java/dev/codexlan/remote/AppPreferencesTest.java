package dev.codexlan.remote;

import org.junit.Test;
import static org.junit.Assert.*;

public final class AppPreferencesTest {
    @Test public void solarRequiresSavedCoordinatesAndTakesPriorityOverManualMode() {
        assertEquals("浅色",PreferenceValues.appearance("light",true,false));
        assertEquals("深色",PreferenceValues.appearance("dark",false,true));
        assertEquals("日出日落",PreferenceValues.appearance("light",true,true));
        assertEquals("日出日落",PreferenceValues.appearance("dark",true,true));
    }

    @Test public void customLocationAcceptsSignedDecimalAndRejectsOutOfRangeOrMalformedInput() {
        assertEquals(-31.23,PreferenceValues.coordinate(" -31,23 ",90),0);
        assertEquals(90,PreferenceValues.coordinate("+90",90),0);
        assertEquals(-180,PreferenceValues.coordinate("-180",180),0);
        assertEquals(0.5,PreferenceValues.coordinate(".5",90),0);
        for(String value:new String[]{"","NaN","Infinity","-90.01","91","0x1p1","1.2.3","12d","1e-2"})
            assertTrue(value,Double.isNaN(PreferenceValues.coordinate(value,90)));
        assertTrue(Double.isNaN(PreferenceValues.coordinate("180.0001",180)));
    }

    @Test public void channelStateDoesNotShowAnEnabledChannelWhileAllNotificationsAreBlocked() {
        assertEquals("总开关已关",PreferenceValues.channelStatus(false,4));
        assertEquals("尚未使用",PreferenceValues.channelStatus(true,null));
        assertEquals("已关闭",PreferenceValues.channelStatus(true,0));
        assertEquals("已开启",PreferenceValues.channelStatus(true,2));
        assertEquals("已开启",PreferenceValues.channelStatus(true,4));
    }
}
