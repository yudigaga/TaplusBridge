package io.github.yudigaga.taplusbridge.recognition;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.yudigaga.taplusbridge.runtime.BridgeTransport;
import java.util.ArrayList;
import java.util.Set;

/** A single bounded numeric record survives the module's normal idle exit. */
public final class RecognitionReport {
    public static final int NATIVE = 1, ASSIST = 2, OCR = 4, SERVER = 8, SEGMENT = 16, PROBE = 32, CLIPBOARD = 64;
    public static final int CAPTURE = 1, NO_STRUCTURE = 2, NO_SELECTION = 3, GAP = 4, UNMATCHED = 5,
            CARDS = 6, TIMEOUT = 7, WINDOW = 8;
    public static final String NONE = "最近 5 分钟内没有识别记录";
    private static final long TTL = 300_000L;
    private static final String[] NAMES = {"原生", "页面结构", "OCR", "服务端", "分词", "补点", "剪贴板"};
    private static final String[] STAGES = {"", "已采集", "未获得页面结构", "未命中可用内容",
            "触点位于卡片间隙，已忽略相邻卡片链接", "规则未命中可用目标", "结果卡片已生成", "页面结构响应超时", "页面窗口不可用"};
    private static final Set<String> KEYS = Set.of("began", "sampled", "channels", "links", "stage");
    private RecognitionReport() {}

    public static void send(Context context, String method, Bundle values) {
        if (context == null) return;
        android.os.AsyncTask.THREAD_POOL_EXECUTOR.execute(() -> {
            try { BridgeTransport.call(context, method, values); }
            catch (RuntimeException unavailable) {
                android.util.Log.w("TaplusBridge", "recognition diagnostic unavailable");
            }
        });
    }

    public static Bundle event(long began, int channels, int links, int stage) {
        Bundle data = new Bundle();
        data.putLong("began", began);
        data.putLong("sampled", SystemClock.elapsedRealtime());
        data.putInt("channels", channels);
        data.putInt("links", links);
        data.putInt("stage", stage);
        return data;
    }

    private static SharedPreferences store(Context context) {
        return context.getSharedPreferences("recognition_last", Context.MODE_PRIVATE);
    }

    public static synchronized void save(Context context, Bundle event) {
        if (event == null || !KEYS.equals(event.keySet())
                || !(event.get("began") instanceof Long began) || !(event.get("sampled") instanceof Long sampled)
                || !(event.get("channels") instanceof Integer channels) || !(event.get("links") instanceof Integer links)
                || !(event.get("stage") instanceof Integer stage)) return;
        long now = SystemClock.elapsedRealtime();
        if (began < 0 || began > sampled || sampled > now || now - began > TTL || channels < 1 || channels >= 128
                || links < 0 || links > LinkExtractor.MAX_RESULTS || stage < 1 || stage >= STAGES.length) return;
        SharedPreferences prefs = store(context);
        if (fresh(prefs, now)) {
            long previous = prefs.getLong("began", -1);
            if (previous > began || previous == began && prefs.getLong("sampled", -1) > sampled) return;
        }
        prefs.edit().putLong("began", began).putLong("sampled", sampled)
                .putLong("wall", System.currentTimeMillis()).putInt("channels", channels)
                .putInt("links", links).putInt("stage", stage).apply();
    }

    private static boolean fresh(SharedPreferences prefs, long now) {
        long age = now - prefs.getLong("sampled", -TTL);
        long wallAge = System.currentTimeMillis() - prefs.getLong("wall", 0);
        return age >= 0 && age < TTL && wallAge >= 0 && wallAge < TTL;
    }

    public static synchronized String describe(Context context) {
        SharedPreferences prefs = store(context);
        if (!fresh(prefs, SystemClock.elapsedRealtime())) {
            if (prefs.contains("sampled")) prefs.edit().clear().apply();
            return NONE;
        }
        int channels = prefs.getInt("channels", 0);
        var names = new ArrayList<String>();
        for (int i = 0; i < NAMES.length; i++) if ((channels & (1 << i)) != 0) names.add(NAMES[i]);
        return STAGES[prefs.getInt("stage", 0)] + "\n" + String.join("、", names)
                + "\n" + (prefs.getInt("links", 0) == LinkExtractor.MAX_RESULTS ? "已达上限，请分批处理 · " : "")
                + prefs.getInt("links", 0) + " 条链接 · "
                + (prefs.getLong("sampled", 0) - prefs.getLong("began", 0)) + " 毫秒";
    }
}
