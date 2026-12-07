package io.github.yudigaga.taplusbridge.config;

import android.content.Context;
import android.graphics.Rect;
import android.view.Surface;
import io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class ResultWindowSettingsAndroidTest {
    private Context context;

    @Before public void clearSettings() {
        context = RuntimeEnvironment.getApplication();
        assertTrue(context.getSharedPreferences("config", 0).edit().clear().commit());
    }

    @Test public void defaultKeepsSingleTapNormal() {
        ResultWindowSettings settings = new ConfigStore(context).getResultWindowSettings();
        assertFalse(settings.swapGestures());
    }

    @Test public void keepsTheGestureFromRecentPresetsAndSerializesOnlyThatPreference() {
        String recentPreset = "{\"swapGestures\":true,\"initialBounds\":{"
                + "\"width\":100,\"height\":65,\"x\":100,\"y\":20}}";
        assertTrue(context.getSharedPreferences("config", 0).edit()
                .putString(ResultWindowSettings.KEY, recentPreset)
                .commit());

        ResultWindowSettings settings = new ConfigStore(context).getResultWindowSettings();
        assertTrue(settings.swapGestures());
        assertEquals("{\"swapGestures\":true}", settings.toJson());
    }

    @Test public void savesInitialBoundsAlongsideTheGesture() {
        ConfigStore store = new ConfigStore(context);
        ResultWindowSettings saved = new ResultWindowSettings(true,
                new ResultWindowSettings.Placement(1500, 2150, 220, 530));
        store.setResultWindowSettings(saved);
        ResultWindowSettings reloaded = new ConfigStore(context).getResultWindowSettings();
        assertEquals(saved, reloaded);
        assertEquals(new Rect(220, 530, 1720, 2680), reloaded.placement().bounds());
    }

    @Test public void scriptDefaultsUseExactScreenPixelsForAllFourRotations() {
        Rect portrait = new Rect(200, 400, 1700, 2900);
        Rect landscape = new Rect(150, 80, 1450, 2247);
        assertEquals(portrait, ResultWindowSettings.Placement.scriptDefault(Surface.ROTATION_0).bounds());
        assertEquals(portrait, ResultWindowSettings.Placement.scriptDefault(Surface.ROTATION_180).bounds());
        assertEquals(landscape, ResultWindowSettings.Placement.scriptDefault(Surface.ROTATION_90).bounds());
        assertEquals(landscape, ResultWindowSettings.Placement.scriptDefault(Surface.ROTATION_270).bounds());
    }

    @Test public void editsChangeOnlyTheirOwnPixels() {
        assertEquals(new Rect(200, 400, 1800, 2900),
                new ResultWindowSettings.Placement(1600, 2500, 200, 400).bounds());
        assertEquals(new Rect(200, 400, 1700, 3100),
                new ResultWindowSettings.Placement(1500, 2700, 200, 400).bounds());
        assertEquals(new Rect(320, 400, 1820, 2900),
                new ResultWindowSettings.Placement(1500, 2500, 320, 400).bounds());
        assertEquals(new Rect(200, 80, 1700, 2580),
                new ResultWindowSettings.Placement(1500, 2500, 200, 80).bounds());
    }

    @Test public void savingTheGestureDoesNotAlterDragOrRecognition() {
        ConfigStore store = new ConfigStore(context);
        store.setRecognitionEnabled(false);
        String runtimeBefore = RuntimeSnapshot.from(context);
        ResultWindowSettings saved = new ResultWindowSettings(true);
        store.setResultWindowSettings(saved);

        ConfigStore reloaded = new ConfigStore(context);
        assertEquals(saved, reloaded.getResultWindowSettings());
        assertEquals(runtimeBefore, RuntimeSnapshot.from(context));
    }
}
