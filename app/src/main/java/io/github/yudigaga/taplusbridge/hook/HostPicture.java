package io.github.yudigaga.taplusbridge.hook;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PointF;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import io.github.yudigaga.taplusbridge.runtime.BridgeTransport;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A host-owned bitmap is copied out only when its own foreground image action is tapped. */
final class HostPicture {
    private final WeakReference<Bitmap> reference;
    private final float x, y;
    private final boolean screenshot;
    private final long since = SystemClock.elapsedRealtime();
    private static final ExecutorService IO = new ThreadPoolExecutor(0,1,10,TimeUnit.SECONDS,new LinkedBlockingQueue<>(),task -> {
        Thread thread = new Thread(task, "TaplusBridge-ImageTransfer");
        thread.setDaemon(true);
        return thread;
    });

    private HostPicture(Bitmap bitmap, float x, float y, boolean screenshot) {
        reference=new WeakReference<>(bitmap);
        this.x=x;this.y=y;this.screenshot=screenshot;
    }
    float x(){return x;}
    float y(){return y;}
    boolean automaticCodes(){return !screenshot && usable();}
    Bitmap ocrRegion(Bitmap bitmap) {
        if (!screenshot || !usable() || bitmap!=reference.get() || !Float.isFinite(x) || !Float.isFinite(y))
            return bitmap;
        int w=bitmap.getWidth(), h=bitmap.getHeight();
        int width=Math.min(w,Math.max(48,Math.round(w*.78f)));
        int height=Math.min(h,Math.max(48,Math.min(Math.round(w*.28f),Math.round(h*.24f))));
        int left=Math.min(w-width,Math.max(0,Math.round(w*x)-width/2));
        int top=Math.min(h-height,Math.max(0,Math.round(h*y)-height/2));
        return Bitmap.createBitmap(bitmap,left,top,width,height);
    }
    void scan(java.util.function.Consumer<java.util.List<String>> complete) {
        if (!automaticCodes()) return;
        IO.execute(() -> {
            Bitmap image=reference.get();
            if (image==null || !usable()) return;
            try {
                var links=new java.util.LinkedHashSet<String>();
                for (var hit:io.github.yudigaga.taplusbridge.imaging.SceneCodes.scan(image,x,y)) {
                    if (io.github.yudigaga.taplusbridge.recognition.RouteLink.valid(hit.text())) links.add(hit.text());
                }
                if (usable() && !links.isEmpty()) complete.accept(java.util.List.copyOf(links));
            } catch (RuntimeException unavailable) {
                android.util.Log.w("TaplusBridge","image code scan unavailable");
            }
        });
    }
    boolean usable(){
        Bitmap bitmap=reference.get();
        return bitmap!=null && !bitmap.isRecycled() && SystemClock.elapsedRealtime()-since<30_000;
    }

    @SuppressWarnings("deprecation")
    static HostPicture from(Object result, boolean nativeEnabled) {
        if (result==null || "1".equals(RecognitionPolicy.properties(result).get("isedittext"))) return null;
        try {
            Object params=result.getClass().getMethod("getParams",String.class).invoke(result,"image_pick");
            if (!(params instanceof Map<?,?> values) || !(values.get("image_pick_mode") instanceof Bundle body)
                    || body.getBoolean("taplus_drag") || !(body.get("viewBitmap") instanceof Bitmap bitmap)
                    || bitmap.isRecycled() || (long)bitmap.getWidth()*bitmap.getHeight()>16_000_000) return null;
            boolean screenshot=body.getBoolean("taplus_scope_capture");
            if (!nativeEnabled && !screenshot) return null;
            float x=Float.NaN,y=Float.NaN;
            if (body.get("view_rect") instanceof Rect rect && !rect.isEmpty()
                    && body.get("touch_points") instanceof android.os.Parcelable[] points
                    && points.length>0 && points[0] instanceof PointF point
                    && point.x>=rect.left && point.y>=rect.top && point.x<rect.right && point.y<rect.bottom) {
                x=(point.x-rect.left)/rect.width(); y=(point.y-rect.top)/rect.height();
            }
            return new HostPicture(bitmap,x,y,screenshot);
        } catch (ReflectiveOperationException | RuntimeException unavailable) { return null; }
    }

    @SuppressWarnings("deprecation")
    Intent handoff(Context context, String source, String identity) {
        Bitmap image=reference.get();
        if (!usable() || image==null || !HostPolicy.validTarget(source) || identity==null) return null;
        try {
            ParcelFileDescriptor[] pipe=ParcelFileDescriptor.createPipe();
            boolean sent=false;
            try (ParcelFileDescriptor input=pipe[0]) {
                Bundle request=new Bundle();
                request.putParcelable("fd",input);
                request.putString("source",source);
                request.putString("identity",identity);
                request.putBoolean("screenshot",screenshot);
                request.putFloat("x",x); request.putFloat("y",y);
                Bundle reply=BridgeTransport.call(context,"scene_image",request);
                Intent destination=reply==null?null:reply.getParcelable("direct");
                if (destination==null) return null;
                IO.execute(() -> encode(image,pipe[1]));
                sent=true;
                return destination;
            } finally {
                if (!sent) pipe[1].close();
            }
        } catch (IOException | RuntimeException unavailable) { return null; }
    }
    private static void encode(Bitmap image, ParcelFileDescriptor output) {
        Bitmap frame=image;
        try (var stream=new ParcelFileDescriptor.AutoCloseOutputStream(output)) {
            if (image.isRecycled()) return;
            double scale=Math.min(1d,Math.sqrt(4_000_000d/((double)image.getWidth()*image.getHeight())));
            if (scale<1) frame=Bitmap.createScaledBitmap(image, Math.max(1,(int)(image.getWidth()*scale)),
                    Math.max(1,(int)(image.getHeight()*scale)),true);
            frame.compress(Bitmap.CompressFormat.PNG,100,stream);
        } catch (IOException | RuntimeException interrupted) {
            android.util.Log.w("TaplusBridge","scene image transfer interrupted");
        } finally {
            if (frame!=image) frame.recycle();
        }
    }
}
