package io.github.yudigaga.taplusbridge.links;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;
import io.github.yudigaga.taplusbridge.recognition.LinkExtractor;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import io.github.yudigaga.taplusbridge.recognition.SceneCandidates;
import io.github.yudigaga.taplusbridge.recognition.SceneEntities;
import java.util.List;
import java.util.concurrent.ForkJoinPool;

/** External shares supply text only. Only an in-process choice can select a target. */
public final class ReceiveLinksActivity extends Activity {
    private boolean resumed;
    private Runnable pending;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        boolean scanning = false;
        try {
            if (state != null) return;
            Intent send = getIntent();
            if (!Intent.ACTION_SEND.equals(send.getAction()) || !"text/plain".equalsIgnoreCase(send.getType())
                    || send.hasExtra(Intent.EXTRA_STREAM)) {
                message("请分享纯文本");
                return;
            }
            CharSequence text = send.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if (text == null || text.length() == 0) {
                message("分享内容为空");
                return;
            }
            if (text.length() > LinkExtractor.MAX_INPUT_LENGTH) {
                message("分享内容过长，请分段分享");
                return;
            }
            String raw = text.toString();
            List<String> links;
            try {
                links = LinkExtractor.sharedText(raw);
            } catch (IllegalArgumentException overflow) {
                message("address_too_long".equals(overflow.getMessage())
                        ? "单条链接超过 8192 个字符，请检查后重新分享" : "一次最多分享 " + LinkExtractor.MAX_RESULTS + " 条链接，请分批分享");
                return;
            }
            if (links.size() > 1 || links.size() == 1 && !RouteLink.validHttp(links.get(0))) {
                choose(links, null);
            } else if (links.size() == 1 && raw.trim().equals(links.get(0))) {
                choose(links, SceneEntities.isCloudShare(links.get(0)) ? raw : null);
            } else if (SceneEntities.mayContain(raw)) {
                ForkJoinPool.commonPool().execute(() -> {
                    boolean found = !SceneEntities.extract(raw).isEmpty();
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        pending = () -> choose(links, found ? raw : null);
                        deliver();
                    });
                });
                scanning = true;
            } else {
                choose(links, null);
            }
        } catch (android.os.BadParcelableException malformed) {
            message("无法读取分享内容");
        } finally {
            if (!scanning) finish();
        }
    }

    @Override protected void onResume() { super.onResume(); resumed = true; deliver(); }
    @Override protected void onPause() { resumed = false; super.onPause(); }

    private void deliver() {
        if (!resumed || pending == null || isFinishing() || isDestroyed()) return;
        Runnable choice = pending;
        pending = null;
        choice.run();
        finish();
    }

    private void choose(List<String> links, String text) {
        Intent chooser = null;
        if (text != null) {
            Bundle content = new Bundle();
            content.putString("scene_text", text);
            int[] origins = new int[links.size()];
            java.util.Arrays.fill(origins, 1 << SceneCandidates.Origin.SHARED.ordinal());
            content.putIntArray("origins", origins);
            chooser = LinkChoiceRequests.prepareScene(this, links, null, false, content);
        }
        if (chooser == null && !links.isEmpty()) chooser = LinkChoiceRequests.prepareShared(this, links);
        if (chooser != null) startActivity(chooser);
        else if (links.isEmpty() && text == null) message("分享内容中没有识别到可用信息");
        else message("暂时无法识别，请检查应用流转和识别增强设置");
    }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
