package io.github.yudigaga.taplusbridge.links;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.activity.ComponentActivity;
import io.github.yudigaga.taplusbridge.bridge.LaunchPlanner;
import io.github.yudigaga.taplusbridge.bridge.BridgeProvider;
import io.github.yudigaga.taplusbridge.browser.BrowserApps;
import io.github.yudigaga.taplusbridge.browser.BrowserStore;
import io.github.yudigaga.taplusbridge.config.ConfigStore;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import io.github.yudigaga.taplusbridge.ui.TransitActivity;
import io.github.yudigaga.taplusbridge.R;
import io.github.yudigaga.taplusbridge.ui.LinkToolsUi;
import io.github.yudigaga.taplusbridge.ui.SettingsController;

/** Only the one-use, locally issued request supplies addresses to this foreground screen. */
public final class LinkToolsActivity extends ComponentActivity {
    private record Session(Bundle data, long began) {}
    private Session session;
    private SettingsController controller;

    public static Intent destination(Context context, String url, String source) {
        if (!RouteLink.validHttp(url)) return null;
        ConfigStore config=new ConfigStore(context);
        if (!config.enabled() || !config.recognitionEnabled() || source!=null && !config.sourceScope().allows(source)) return null;
        Bundle request=new Bundle();
        request.putString("url",url);
        request.putString("source",source);
        request.putBoolean("ephemeral",true);
        var decision=LaunchPlanner.planWithReason(context,request);
        if (decision.plan()!=null) {
            Intent direct=LaunchPlanner.directIfReady(context,decision.plan());
            if (direct!=null) return direct;
            String token=BridgeProvider.issueDrag(context,request);
            return token==null ? null : new Intent(context,TransitActivity.class).putExtra("token",token);
        }
        if (!"no_match".equals(decision.reason())) return null;
        String browser=new BrowserStore(context).selectedPackage();
        String link=config.queryCleanup().clean(url);
        return browser.isEmpty() ? new Intent(Intent.ACTION_VIEW,android.net.Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)
                : BrowserApps.viewIntent(context,link,browser);
    }

    public static void openText(Context context, String text, String source) {
        if (text == null || text.isBlank()) return;
        Bundle body = new Bundle();
        body.putString("scene_ocr", text);
        Intent intent = LinkChoiceRequests.prepareScene(context, java.util.List.of(), source, false, body);
        if (intent != null) context.startActivity(intent);
        else Toast.makeText(context, "文字过长或当前识别不可用", Toast.LENGTH_SHORT).show();
    }

    public static void open(Context context, String url, String source) {
        Intent tools = LinkChoiceRequests.prepareTools(context, url, source);
        if (tools == null) {
            Toast.makeText(context, "链接工具不可用，请检查应用流转和识别增强设置", Toast.LENGTH_SHORT).show();
            return;
        }
        context.startActivity(tools);
    }

    @Override protected void onCreate(Bundle state) {
        setTheme(R.style.DragTheme);
        super.onCreate(state);
        session = (Session) getLastCustomNonConfigurationInstance();
        if (session == null && state == null) {
            Bundle data = LinkChoiceRequests.consume(this, getIntent().getStringExtra("token"));
            if (data != null) session = new Session(data, SystemClock.elapsedRealtime());
        }
        if (!current()) { finish(); return; }
        controller = new SettingsController(this);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        LinkToolsUi.install(this, controller, session.data);
    }

    public boolean current() {
        if (session == null || SystemClock.elapsedRealtime() - session.began >= 300_000) return false;
        Bundle data = session.data;
        return LinkChoiceRequests.isCurrent(this, data.getString("source"), data.getBoolean("clipboard"), data.getString("identity"));
    }

    @Override public Object onRetainCustomNonConfigurationInstance() { return session; }
    @Override protected void onResume() { super.onResume(); if (!current()) finish(); }
    @Override protected void onDestroy() { if (controller != null) controller.close(); super.onDestroy(); }
}
