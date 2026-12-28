package io.github.yudigaga.taplusbridge.imaging;

import static org.junit.Assert.*;

import android.content.ClipData;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.WindowManager;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.config.SourceScopePolicy;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class SceneImageAndroidTest {
    private Context context;
    private Bitmap bitmap;

    @Before public void setup() {
        context = RuntimeEnvironment.getApplication();
        context.getSharedPreferences("config", 0).edit().clear().commit();
        bitmap = Bitmap.createBitmap(64, 96, Bitmap.Config.ARGB_8888);
    }

    @Test @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    public void hostPipeDeliversTheOriginalDimensionsAndOnlyOnce() throws Exception {
        var file = java.io.File.createTempFile("sample", ".png", context.getCacheDir());
        try (var out = new java.io.FileOutputStream(file)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        }
        var data = new android.os.Bundle();
        data.putString("source","example.allowed");
        data.putString("identity",io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot.current(context).identity);
        data.putFloat("x",.25f); data.putFloat("y",.75f);
        data.putBoolean("screenshot",false);
        data.putParcelable("fd",android.os.ParcelFileDescriptor.open(file,android.os.ParcelFileDescriptor.MODE_READ_ONLY));
        Intent launch = HostImageActivity.prepare(context,data).getParcelable("direct");
        assertNotNull(launch);
        assertEquals(Set.of("token"),launch.getExtras().keySet());
        try (var controller=org.robolectric.Robolectric.buildActivity(HostImageActivity.class,launch).setup()) {
            assertEquals(0, controller.get().getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
            org.robolectric.shadows.ShadowActivity owner=org.robolectric.shadow.api.Shadow.extract(controller.get());
            Intent next=null;
            for (int i=0;i<200 && next==null;i++) {
                org.robolectric.shadows.ShadowLooper.idleMainLooper();
                next=owner.getNextStartedActivity();
                if (next==null) Thread.sleep(10);
            }
            assertNotNull(next);
            assertEquals(SceneImageActivity.class.getName(),next.getComponent().getClassName());
            var image=ImageTickets.take(context,next.getStringExtra("token"));
            assertEquals(64,image.bitmap().getWidth());
            assertEquals(96,image.bitmap().getHeight());
            assertEquals(.25f,image.x(),0f);
            assertEquals(.75f,image.y(),0f);
        }
        try (var replay=org.robolectric.Robolectric.buildActivity(HostImageActivity.class,launch).create()) {
            assertTrue(replay.get().isFinishing());
        }
    }

    @Test public void invalidSourceAndStaleCaptureCannotHandOffAnImage() throws Exception {
        var data=new android.os.Bundle();
        data.putString("source","example.allowed");
        data.putString("identity","old");
        data.putFloat("x",.25f);data.putFloat("y",.75f);data.putBoolean("screenshot",true);
        for (boolean current : new boolean[]{false,true}) {
            if(current)data.putString("identity",io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot.current(context).identity);
            var pipe=android.os.ParcelFileDescriptor.createPipe();
            try (var writer=pipe[1]){
                data.putParcelable("fd",pipe[0]);
                assertTrue(HostImageActivity.prepare(context,data).isEmpty());
            }
        }
    }

    @Test public void imageRecognitionAllowsScreenshotsOnTheModuleWindow() {
        Intent request = SceneImageActivity.intent(context, bitmap, .25f, .75f, "example.allowed");
        try (var controller = org.robolectric.Robolectric.buildActivity(SceneImageActivity.class, request).create()) {
            assertFalse(controller.get().isFinishing());
            assertEquals(0, controller.get().getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    @Test public void onlyAnOpaqueSingleUseTokenCrossesTheActivityBoundary() {
        Intent request = SceneImageActivity.intent(context, bitmap, .25f, .75f, "example.allowed");
        assertEquals(Set.of("token"), request.getExtras().keySet());
        assertNull(request.getData());
        String token = request.getStringExtra("token");
        var image = ImageTickets.take(context, token);
        assertSame(bitmap, image.bitmap());
        assertEquals(.25f, image.x(), 0f);
        assertEquals(.75f, image.y(), 0f);
        assertEquals("example.allowed", image.source());
        assertNull(ImageTickets.take(context, token));
    }

    @Test public void scopeAndExpirationAreCheckedWhenConsumed() {
        String token = SceneImageActivity.intent(context, bitmap, .5f, .2f, "example.app").getStringExtra("token");
        new ConfigStore(context).saveSourceScope(SourceScopePolicy.Mode.WHITELIST, List.of(), List.of("example.other"));
        assertNull(ImageTickets.take(context, token));
        token = SceneImageActivity.intent(context, bitmap, .5f, .2f).getStringExtra("token");
        ShadowSystemClock.advanceBy(Duration.ofSeconds(31));
        assertNull(ImageTickets.take(context, token));
    }

    @Test public void lockAndCapacityApplyToUnconsumedImages() {
        String first = SceneImageActivity.intent(context, bitmap, .1f, .2f).getStringExtra("token");
        String second = SceneImageActivity.intent(context, bitmap, .3f, .4f).getStringExtra("token");
        String third = SceneImageActivity.intent(context, bitmap, .5f, .6f).getStringExtra("token");
        assertNull(ImageTickets.take(context, first));
        assertNotNull(ImageTickets.take(context, second));
        var keyguard = context.getSystemService(android.app.KeyguardManager.class);
        org.robolectric.shadow.api.Shadow.<org.robolectric.shadows.ShadowKeyguardManager>extract(keyguard).setKeyguardLocked(true);
        try { assertNull(ImageTickets.take(context, third)); }
        finally { org.robolectric.shadow.api.Shadow.<org.robolectric.shadows.ShadowKeyguardManager>extract(keyguard).setKeyguardLocked(false); }
        assertNull(ImageTickets.take(context, third));
    }

    @Test public void shareTakesOneReadGrantedExternalImageOnly() {
        Uri uri = Uri.parse("content://example.external/file");
        context = new ContextWrapper(context) {
            @Override public int checkUriPermission(Uri target, int pid, int uid, int flags) {
                return uri.equals(target) && flags == Intent.FLAG_GRANT_READ_URI_PERMISSION
                        ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
            }
        };
        Intent share = new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri);
        assertNull(SceneImageInput.sharedUri(context, share));
        share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        assertEquals(uri, SceneImageInput.sharedUri(context, share));
        share.putExtra(Intent.EXTRA_STREAM, Uri.parse("content://example.external/denied"));
        assertNull(SceneImageInput.sharedUri(context, share));
        share.putExtra(Intent.EXTRA_STREAM, uri);
        share.setType("text/plain");
        assertNull(SceneImageInput.sharedUri(context, share));
        share.setType("image/png");
        share.setClipData(ClipData.newRawUri("extra", Uri.parse("content://other/image")));
        assertNull(SceneImageInput.sharedUri(context, share));
        share.setClipData(null);
        share.putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///data/file.png"));
        assertNull(SceneImageInput.sharedUri(context, share));
        share.putExtra(Intent.EXTRA_STREAM, Uri.parse("content://" + context.getPackageName() + ".drag.images/t/image.png"));
        assertNull(SceneImageInput.sharedUri(context, share));
    }
}
