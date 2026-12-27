package io.github.yudigaga.taplusbridge.imaging;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.WindowManager;
import android.widget.Toast;
import io.github.yudigaga.taplusbridge.config.RecognitionChannels;
import io.github.yudigaga.taplusbridge.hook.HostPolicy;
import io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle;
import io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** A one-shot in-process ticket keeps the pipe and image out of activity launch extras. */
public final class HostImageActivity extends Activity {
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final Map<String,Ticket> QUEUE=new HashMap<>();
    private static final long TTL=30_000;
    private static final Set<String> FIELDS=Set.of("source","identity","screenshot","fd","x","y");
    private record Ticket(String source,String identity,boolean screenshot,float x,float y,long began,
                          CompletableFuture<Bitmap> image,ModuleProcessLifecycle.Lease lease) {
        boolean valid(Context context) {
            if (SystemClock.elapsedRealtime()-began >= TTL || !ImageTickets.allowed(context,source)) return false;
            RuntimeSnapshot snapshot=RuntimeSnapshot.current(context);
            return identity.equals(snapshot.identity) && (screenshot ? snapshot.scopeCapture
                    : snapshot.channelsFor(source).enabled(RecognitionChannels.Channel.NATIVE));
        }
    }
    private Ticket ticket;
    private Bitmap ready;
    private boolean foreground;

    public static synchronized Bundle prepare(Context context,Bundle data) throws IOException {
        if (!FIELDS.equals(data.keySet()) || !(data.get("fd") instanceof ParcelFileDescriptor pipe)) return Bundle.EMPTY;
        try (pipe) {
            if (QUEUE.size()>=2 || !(data.get("source") instanceof String source) || !HostPolicy.validTarget(source)
                    || !(data.get("identity") instanceof String identity) || !(data.get("screenshot") instanceof Boolean capture)
                    || !(data.get("x") instanceof Float x) || !(data.get("y") instanceof Float y)
                    || !(Float.isNaN(x) && Float.isNaN(y) || x>=0 && x<=1 && y>=0 && y<=1)) return Bundle.EMPTY;
            if (!ImageTickets.allowed(context,source)) return Bundle.EMPTY;
            RuntimeSnapshot snapshot=RuntimeSnapshot.current(context);
            if (!identity.equals(snapshot.identity) || !(capture ? snapshot.scopeCapture
                    : snapshot.channelsFor(source).enabled(RecognitionChannels.Channel.NATIVE))) return Bundle.EMPTY;
            ParcelFileDescriptor fd=pipe.dup();
            MAIN.postDelayed(() -> close(fd),10_000);
            CompletableFuture<Bitmap> task=CompletableFuture.supplyAsync(() -> {
                try (var input=new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                    return SceneImageInput.read(input);
                } catch (IOException | RuntimeException invalid) { return null; }
            });
            String key=UUID.randomUUID().toString();
            QUEUE.put(key,new Ticket(source,identity,capture,x,y,SystemClock.elapsedRealtime(),task,ModuleProcessLifecycle.acquire(TTL)));
            MAIN.postDelayed(()->take(key),TTL);
            Bundle response=new Bundle();
            response.putParcelable("direct",new Intent(context,HostImageActivity.class).putExtra("token",key)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return response;
        }
    }
    private static void close(ParcelFileDescriptor fd) {
        try { fd.close(); } catch (IOException unavailable) { android.util.Log.w("TaplusBridge","scene pipe close failed"); }
    }
    private static synchronized Ticket take(String key) {
        Ticket pending=QUEUE.remove(key);
        if (pending!=null) pending.lease.close();
        return pending;
    }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ticket=(Ticket)getLastNonConfigurationInstance();
        if (ticket==null && state==null) ticket=take(getIntent().getStringExtra("token"));
        if (ticket==null || !ticket.valid(this)) { finish();return; }
        ticket.image.whenComplete((bitmap,failed)->MAIN.post(()->{
            if (isDestroyed() || isFinishing()) return;
            if (bitmap==null || failed!=null) {
                Toast.makeText(this,"图片已失效，请重新长按",Toast.LENGTH_SHORT).show();
                finish();return;
            }
            ready=bitmap;
            display();
        }));
    }
    @Override public Object onRetainNonConfigurationInstance(){return ticket;}
    @Override protected void onResume(){super.onResume();foreground=true;display();}
    @Override protected void onPause(){foreground=false;super.onPause();}
    private void display(){
        if (!foreground || ready==null || isFinishing()) return;
        if (ticket.valid(this)) startActivity(SceneImageActivity.intent(this,ready,ticket.x,ticket.y,ticket.source));
        finish();
    }
}
