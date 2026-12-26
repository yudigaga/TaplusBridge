package io.github.yudigaga.taplusbridge.translation;

import android.content.Context;
import android.content.SharedPreferences;

/** A separate private file deliberately bypasses framework configuration publication. */
public final class TranslationStore {
    private final SharedPreferences preferences;
    public TranslationStore(Context context) {
        preferences = context.getSharedPreferences("translation_private", Context.MODE_PRIVATE);
    }
    public TranslationSettings load() {
        if (!preferences.contains("settings")) return TranslationSettings.defaults();
        try { return TranslationSettings.parse(preferences.getString("settings", null)); }
        catch (RuntimeException malformed) { return TranslationSettings.defaults(); }
    }
    public void save(TranslationSettings settings) {
        if (settings == null) throw new IllegalArgumentException("翻译配置无效");
        settings.validate();
        if (!preferences.edit().putString("settings", settings.toJson()).commit())
            throw new IllegalStateException("翻译设置保存失败，请重试");
    }
    public void restorePortable(TranslationSettings portable, Runnable saveSettings) {
        portable.validatePortable();
        String previous = preferences.getString("settings", null);
        TranslationSettings local = load();
        TranslationSettings merged = new TranslationSettings(portable.mode, portable.appComponent, portable.appAction,
                local.endpoint, local.apiKey, portable.model, portable.targetLanguage, portable.systemPrompt);
        String raw = merged.toJson();
        TranslationSettings.parse(raw);
        try {
            if (!preferences.edit().putString("settings", raw).commit()) throw new IllegalStateException("翻译设置保存失败");
            saveSettings.run();
        } catch (RuntimeException failure) {
            if (!preferences.edit().putString("settings", previous).commit())
                throw new IllegalStateException("翻译设置已还原到内存，磁盘保存未确认", failure);
            throw failure;
        }
    }
}
