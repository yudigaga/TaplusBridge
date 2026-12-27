package io.github.yudigaga.taplusbridge.links;

import android.app.Activity;
import android.content.Intent;
import android.os.SystemClock;
import androidx.activity.ComponentActivity;
import io.github.yudigaga.taplusbridge.recognition.BatchLinks;
import io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle;
import io.github.yudigaga.taplusbridge.ui.DragMenuUi;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** In-memory progress only. No callback, context or payload is saved in an Activity bundle. */
public final class DownloadBatches implements AutoCloseable {
    private static final int TRANSIT = 115;
    private final List<List<String>> batches;
    private int index;
    private boolean waiting, transit;
    private ModuleProcessLifecycle.Lease handoff;
    public final String target;

    public DownloadBatches(List<String> selected, String target) {
        this.target = target;
        batches = BatchLinks.split(selected);
    }

    public boolean multiple() { return batches.size() > 1; }
    public List<String> current() { return batches.get(index); }
    public List<String> remaining() {
        List<String> links = new ArrayList<>();
        for (int i = index; i < batches.size(); i++) links.addAll(batches.get(i));
        return List.copyOf(links);
    }

    public void confirm(ComponentActivity activity, Runnable send, Runnable edit, Consumer<List<String>> copy) {
        if (waiting) return;
        int shown = index;
        List<String> labels = new ArrayList<>();
        labels.add("在 115 中添加 " + current().size() + " 条\n"
                + (index + 1 == batches.size() ? "最后一批" : "处理完本批后返回，继续下一批"));
        if (index == 0) labels.add("返回链接选择");
        labels.add("复制剩余链接\n共 " + remaining().size() + " 条");
        DragMenuUi.showActions(activity, "第 " + (index + 1) + " / " + batches.size() + " 批", labels, choice -> {
            if (waiting || index != shown || activity.isFinishing() || activity.isDestroyed()) return;
            if (choice == 0) send.run();
            else if (index == 0 && choice == 1) edit.run();
            else copy.accept(remaining());
        });
    }

    @SuppressWarnings("deprecation")
    public void launch(ComponentActivity activity, Intent intent, boolean viaTransit, long deadline) {
        if (index + 1 == batches.size()) {
            activity.startActivity(intent);
            activity.finish();
            return;
        }
        if (viaTransit) activity.startActivityForResult(intent, TRANSIT);
        else activity.startActivity(intent);
        transit = viaTransit;
        waiting = true;
        // The module retires its process three seconds after the last foreground Activity stops.
        handoff = ModuleProcessLifecycle.acquire(Math.max(1, deadline - SystemClock.elapsedRealtime()));
        if (!viaTransit) index++;
    }

    public void result(int requestCode, int resultCode) {
        if (requestCode != TRANSIT || !transit) return;
        transit = false;
        if (resultCode == Activity.RESULT_OK) index++;
    }

    public boolean returned() {
        if (!waiting || transit) return false;
        waiting = false;
        close();
        return true;
    }

    @Override public void close() {
        if (handoff != null) { handoff.close(); handoff = null; }
    }
}
