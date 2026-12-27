package io.github.yudigaga.taplusbridge.hook;

import android.graphics.Bitmap;
import android.graphics.PointF;
import android.graphics.Rect;
import android.os.Bundle;
import java.util.Map;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,manifest=Config.NONE)
public class HostPictureAndroidTest {
    public static class Pick {
        final Bundle image = new Bundle();
        public Object getParams(String job){return Map.of("image_pick_mode",image);}
        public Object getPropertyMap(){return Map.of();}
    }
    @Test public void screenPointIsRelativeToTheDeliveredImageAndExpiresWhenReleased() {
        Pick pick = new Pick();
        Bitmap image=Bitmap.createBitmap(400,200,Bitmap.Config.ARGB_8888);
        pick.image.putParcelable("viewBitmap",image);
        pick.image.putParcelable("view_rect",new Rect(40,60,840,460));
        pick.image.putParcelableArray("touch_points",new PointF[]{new PointF(640,160)});
        var frame=HostPicture.from(pick,true);
        assertEquals(.75f,frame.x(),.0001f);assertEquals(.25f,frame.y(),.0001f);
        assertNull(HostPicture.from(pick,false));
        assertTrue(frame.automaticCodes());
        assertSame(image,frame.ocrRegion(image));
        pick.image.putBoolean("taplus_scope_capture",true);
        HostPicture window=HostPicture.from(pick,false);
        assertFalse(window.automaticCodes());
        Bitmap local=window.ocrRegion(image);
        assertTrue(local.getWidth() < image.getWidth());
        assertTrue(local.getHeight() < image.getHeight());
        assertSame(local,window.ocrRegion(local));
        local.recycle();
        image.recycle();
        assertFalse(frame.usable());
        assertNull(HostPicture.from(pick,true));
    }
    @Test public void untrustedGeometryDoesNotInventAPoint() {
        Pick pick = new Pick();
        pick.image.putParcelable("viewBitmap",Bitmap.createBitmap(8,8,Bitmap.Config.ARGB_8888));
        assertTrue(Float.isNaN(HostPicture.from(pick,true).x()));
        pick.image.putBoolean("taplus_drag",true);
        assertNull(HostPicture.from(pick,true));
    }
}
