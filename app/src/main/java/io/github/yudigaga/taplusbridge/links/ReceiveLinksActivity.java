package io.github.yudigaga.taplusbridge.links;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;
import io.github.yudigaga.taplusbridge.recognition.LinkExtractor;
import java.util.List;

/** External shares supply text only. Only an in-process choice can select a target. */
public final class ReceiveLinksActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            if (state != null) return;
            Intent send = getIntent();
            if (!Intent.ACTION_SEND.equals(send.getAction()) || !"text/plain".equalsIgnoreCase(send.getType())
                    || send.hasExtra(Intent.EXTRA_STREAM)) {
                message("请分享包含链接的纯文本");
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
            List<String> links;
            try {
                links = LinkExtractor.sharedText(text.toString());
            } catch (IllegalArgumentException overflow) {
                message("address_too_long".equals(overflow.getMessage())
                        ? "单条链接超过 8192 个字符，请检查后重新分享" : "一次最多分享 64 条链接，请分批分享");
                return;
            }
            if (links.isEmpty()) {
                message("分享内容中没有可用的网页、磁力或电驴链接");
                return;
            }
            Intent chooser = LinkChoiceRequests.prepareShared(this, links);
            if (chooser == null) {
                message("暂时无法选择链接，请检查应用流转和识别增强设置");
                return;
            }
            startActivity(chooser);
        } catch (android.os.BadParcelableException malformed) {
            message("无法读取分享内容");
        } finally {
            finish();
        }
    }

    private void message(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
