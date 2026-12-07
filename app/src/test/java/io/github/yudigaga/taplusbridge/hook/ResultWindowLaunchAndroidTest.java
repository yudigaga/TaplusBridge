package io.github.yudigaga.taplusbridge.hook;

import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ResolveInfo;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.Surface;
import android.view.WindowInsets;
import android.view.WindowMetrics;
import io.github.yudigaga.taplusbridge.config.ResultWindowGeometry;
import io.github.yudigaga.taplusbridge.config.ResultWindowSettings.Placement;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class ResultWindowLaunchAndroidTest {
    @Test public void serializesOnlyTheApprovedFreeformOptionsWithoutCustomBoundsOnce() {
        Intent approved = target();
        ResultWindowLaunch launch = new ResultWindowLaunch(approved);
        assertFalse(launch.begin(new Intent(approved)));
        assertTrue(launch.begin(approved));

        ActivityOptions options = ActivityOptions.makeBasic();
        launch.prepareMode(options);
        assertNull(options.getLaunchBounds());
        confirmFreeformMode(launch, options);
        assertThrows(IllegalStateException.class, () -> launch.beforeSerialize(ActivityOptions.makeBasic()));
        launch.beforeSerialize(options);
        Bundle bundle = options.toBundle();
        assertEquals(5, bundle.getInt("android.activity.windowingMode"));
        assertFalse(bundle.containsKey("android:activity.launchBounds"));
        launch.serialized();

        assertTrue(launch.hasSerialized());
        assertFalse(launch.begin(approved));
        assertThrows(IllegalStateException.class, () -> launch.beforeSerialize(options));
    }

    @Test public void sliderAreaAccountsForStableSystemBarsAndCutouts() {
        WindowInsets insets = new WindowInsets.Builder()
                .setInsetsIgnoringVisibility(WindowInsets.Type.systemBars(), Insets.of(0, 35, 10, 22))
                .setInsetsIgnoringVisibility(WindowInsets.Type.displayCutout(), Insets.of(25, 60, 0, 0))
                .build();
        WindowMetrics metrics = new WindowMetrics(new Rect(10, 20, 1010, 2020), insets);
        Rect usable = ResultWindowGeometry.usableBounds(metrics);
        assertEquals(new Rect(35, 80, 1000, 1998), usable);
    }

    @Test public void scriptRequestSerializesUnchangedEvenWhenItExtendsBeyondTheDisplay() {
        Rect bounds = Placement.scriptDefault(Surface.ROTATION_0).bounds();
        Intent approved = target();
        ResultWindowLaunch launch = new ResultWindowLaunch(approved, bounds);
        assertTrue(launch.begin(approved));
        ActivityOptions options = ActivityOptions.makeBasic();
        launch.prepareMode(options);
        confirmFreeformMode(launch, options);
        launch.beforeSerialize(options);
        assertEquals(new Rect(200, 400, 1700, 2900), options.toBundle().getParcelable("android:activity.launchBounds"));

        options.setLaunchBounds(new Rect(200, 400, 1440, 2900));
        assertThrows(IllegalStateException.class, () -> launch.beforeSerialize(options));
    }

    @Test public void noConfirmedModeBlocksSerialization() {
        Intent approved = target();
        ResultWindowLaunch launch = new ResultWindowLaunch(approved);
        assertTrue(launch.begin(approved));
        ActivityOptions options = ActivityOptions.makeBasic();
        launch.prepareMode(options);
        assertThrows(IllegalStateException.class, () -> launch.modeSet(ActivityOptions.makeBasic()));
        assertThrows(IllegalStateException.class, () -> launch.beforeSerialize(options));
        assertFalse(launch.hasSerialized());
    }

    @Test public void boundsProvidedByTheHostOptionsArePreserved() {
        Intent approved = target();
        ResultWindowLaunch launch = new ResultWindowLaunch(approved);
        assertTrue(launch.begin(approved));
        Rect nativeBounds = new Rect(50, 60, 750, 800);
        ActivityOptions options = ActivityOptions.makeBasic().setLaunchBounds(nativeBounds);
        launch.prepareMode(options);
        confirmFreeformMode(launch, options);
        launch.beforeSerialize(options);
        assertEquals(nativeBounds, options.getLaunchBounds());
    }

    @Test public void mutatedOutcomeCannotUseTheAlreadyApprovedIntent() {
        Intent approved = target();
        ResultWindowLaunch launch = new ResultWindowLaunch(approved);
        approved.setComponent(new ComponentName("com.example.other", "com.example.other.Main"));
        assertFalse(launch.begin(approved));
    }

    @Test public void onlyTheResolvedExternalComponentCanBePinned() {
        Intent source = new Intent(Intent.ACTION_VIEW).setPackage("com.example.destination");
        ComponentName component = new ComponentName("com.example.destination", "com.example.destination.Main");
        Intent pinned = HostResultWindowHooks.pinTarget(source, component);
        assertNotNull(pinned);
        assertEquals(component, pinned.getComponent());
        assertNull(source.getComponent());
        assertNull(HostResultWindowHooks.pinTarget(source,
                new ComponentName("com.example.other", "com.example.other.Main")));
        assertNull(HostResultWindowHooks.pinTarget(new Intent(Intent.ACTION_VIEW),
                new ComponentName(HostPolicy.MODULE_PACKAGE, HostPolicy.MODULE_PACKAGE + ".ui.TransitActivity")));
    }

    @Test public void syntheticChooserIsNotAnActualHandler() {
        ResolveInfo app = new ResolveInfo();
        app.activityInfo = new ActivityInfo();
        app.activityInfo.packageName = "com.example.destination";
        app.activityInfo.name = "com.example.destination.Main";
        assertTrue(HostResultWindowHooks.isListedHandler(
                new ComponentName(app.activityInfo.packageName, app.activityInfo.name), List.of(app)));
        assertFalse(HostResultWindowHooks.isListedHandler(
                new ComponentName("com.example.rom", "com.example.rom.Choose"), List.of(app)));
    }

    private static Intent target() {
        return new Intent(Intent.ACTION_MAIN)
                .setComponent(new ComponentName("com.example.destination", "com.example.destination.Main"));
    }

    public static Rect boundsInLaunchOptions(Rect bounds) {
        Intent approved = target();
        ResultWindowLaunch launch = new ResultWindowLaunch(approved, bounds);
        assertTrue(launch.begin(approved));
        ActivityOptions options = ActivityOptions.makeBasic();
        launch.prepareMode(options);
        confirmFreeformMode(launch, options);
        launch.beforeSerialize(options);
        return options.toBundle().getParcelable("android:activity.launchBounds");
    }

    static void confirmFreeformMode(ResultWindowLaunch launch, ActivityOptions options) {
        ReflectionHelpers.callInstanceMethod(options, "setLaunchWindowingMode",
                ReflectionHelpers.ClassParameter.from(int.class, 5));
        launch.modeSet(options);
    }
}
