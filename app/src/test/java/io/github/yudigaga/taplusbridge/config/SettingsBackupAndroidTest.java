package io.github.yudigaga.taplusbridge.config;

import static org.junit.Assert.*;

import android.content.Context;
import io.github.yudigaga.taplusbridge.browser.BrowserStore;
import io.github.yudigaga.taplusbridge.rules.RuleRepository;
import io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot;
import io.github.yudigaga.taplusbridge.translation.TranslationSettings;
import io.github.yudigaga.taplusbridge.translation.TranslationStore;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class SettingsBackupAndroidTest {
    private Context context;
    private ConfigStore config;
    private SettingsBackup backup;
    private RuleRepository rules;

    @Before public void setUp() {
        context = RuntimeEnvironment.getApplication();
        for (String name : List.of("config", RuleRepository.PREFS, "taplus_bridge_browser", "translation_private"))
            context.getSharedPreferences(name, 0).edit().clear().commit();
        config = new ConfigStore(context);
        rules = new RuleRepository(context);
        backup = new SettingsBackup(context);
    }

    private String populate() {
        rules.saveManualRule(-1, "com.example.source", "reader.example", "com.example.reader", "none", "备注");
        rules.setTargetEnabled("com.example.other", false);
        config.saveSourceScope(SourceScopePolicy.Mode.WHITELIST, Set.of("com.example.blocked"),
                Set.of("com.example.source"), true, true);
        config.setDragSettings(new DragSettings(true, "rules", "lens", "copy", "share", true,
                List.of("com.example.share/.ShareActivity"), 521, 617));
        config.setResultWindowSettings(new ResultWindowSettings(true, new ResultWindowSettings.Placement(350, 570, 8, 22)));
        config.setQueryCleanup(QueryCleanup.fromEditor(true, "reader.example extra"));
        config.setAppPolicies(AppPolicies.empty().with("com.example.reader", new AppPolicies.Overrides(false, true, 500, 600)));
        config.setRecognitionChannel(RecognitionChannels.Channel.ASSIST, false);
        config.setNativeEnabled(false);
        config.setCloudLinkHandoffEnabled(false);
        assertTrue(new BrowserStore(context).save("com.example.browser"));
        new TranslationStore(context).save(new TranslationSettings(TranslationSettings.Mode.AI, "", "",
                "https://translator.example/api?key=local-only", "synthetic-secret", "test-model", "粤语", "翻译"));
        context.getSharedPreferences("config", 0).edit().putString("debug", "synthetic-private").commit();
        return backup.exportJson();
    }

    @Test public void existingBackupsMigrateAndNewDirectionsAndExceptionsRoundTrip() throws Exception {
        var legacy = new JSONObject(backup.exportJson());
        legacy.put("cleanup", new JSONObject().put("enabled", true).put("schema", 1).put("rules", "reader.example affiliate"));
        backup.restore(backup.preview(legacy.toString()));
        assertEquals("reader.example affiliate", config.queryCleanup().editorText());
        config.setQueryCleanup(QueryCleanup.fromEditor(true,"reader.example affiliate","secure.example"));
        config.setAppPolicies(AppPolicies.empty().with("com.example.reader",
                new AppPolicies.Overrides(null,null,null,null,java.util.Map.of("up","copy_clean"))));
        String extended = backup.exportJson();
        backup.restore(backup.preview(legacy.toString()));
        backup.restore(backup.preview(extended));
        assertEquals("copy_clean", config.getDragSettings("com.example.reader").up);
        assertEquals("secure.example", config.queryCleanup().exceptionsText());
    }

    @Test public void linkToolsRoundTripAndEarlierBackupsDefaultToEnabled() throws Exception {
        var legacy = new JSONObject(backup.exportJson());
        assertEquals(Boolean.TRUE, legacy.remove(ConfigStore.LINK_TOOLS_KEY));
        config.setLinkToolsEnabled(false);
        String disabled = backup.exportJson();
        assertEquals(Boolean.FALSE, new JSONObject(disabled).get(ConfigStore.LINK_TOOLS_KEY));
        var enable = backup.preview(legacy.toString());
        assertTrue(enable.summary().contains("链接工具 → 开启"));
        assertFalse(config.linkToolsEnabled());
        backup.restore(enable);
        assertTrue(config.linkToolsEnabled());
        var disable = backup.preview(disabled);
        assertTrue(disable.summary().contains("链接工具 → 关闭"));
        backup.restore(disable);
        assertFalse(config.linkToolsEnabled());
        assertTrue(config.recognitionEnabled());
        assertEquals(disabled, backup.exportJson());
    }

    @Test public void cleanupBackupRestoresAutomaticOnlyAndExplicitlyDisabledCustomRules() throws Exception {
        String automatic = backup.exportJson();
        assertEquals("", new JSONObject(automatic).getJSONObject("cleanup").getString("rules"));
        config.setQueryCleanup(QueryCleanup.fromEditor(false, "reader.example extra"));
        String disabled = backup.exportJson();
        String link = "https://reader.example/?extra=1&fbclid=2";
        backup.restore(backup.preview(automatic));
        assertTrue(config.queryCleanup().enabled());
        assertEquals("", config.queryCleanup().editorText());
        assertEquals("https://reader.example/?extra=1", config.queryCleanup().clean(link));
        backup.restore(backup.preview(disabled));
        assertFalse(config.queryCleanup().enabled());
        assertEquals("reader.example extra", config.queryCleanup().editorText());
        assertEquals(link, config.queryCleanup().clean(link));
    }

    @Test public void previewIsReadOnlyAndRestoreRoundTripsOnlyPortableChoices() throws Exception {
        String original = backup.exportJson();
        String full = populate();
        String identity = RuntimeSnapshot.parse(RuntimeSnapshot.from(context)).identity;
        for (String excluded : List.of("synthetic-secret", "synthetic-private", "local-only", "apiKey",
                "online_primary", "online_backup", "endpoint", "authorization"))
            assertFalse(excluded, full.contains(excluded));
        var online = rules.onlineState();
        backup.restore(backup.preview(original));
        assertEquals(original, backup.exportJson());
        context.getSharedPreferences("translation_private", 0).edit().clear().commit();
        var preview = backup.preview(full);
        assertTrue(preview.summary().contains("com.example.reader"));
        assertTrue(preview.summary().contains("com.example.browser"));
        assertTrue(preview.summary().contains("密钥"));
        assertEquals(original, backup.exportJson());
        backup.restore(preview);
        assertEquals(full, backup.exportJson());
        assertEquals("https://reader.example/", config.queryCleanup().clean("https://reader.example/?extra=1&fbclid=2"));
        assertEquals(online.checksum, rules.onlineState().checksum);
        assertEquals(Set.of("com.example.other"), rules.disabledTargets());
        assertEquals("", new TranslationStore(context).load().apiKey);
        RuntimeSnapshot snapshot = RuntimeSnapshot.parse(RuntimeSnapshot.from(context));
        assertEquals(identity, snapshot.identity);
        assertEquals(521, snapshot.drag.recognitionDelayMillis);
        assertFalse(snapshot.channels.enabled(RecognitionChannels.Channel.ASSIST));
        assertTrue(snapshot.sourceScope.allows("com.example.source"));
        assertFalse(snapshot.sourceScope.allows("com.example.blocked"));
        assertFalse(new ConfigStore(context).nativeEnabled());
    }

    @Test public void malformedUnsupportedAndStaleFilesCannotReplaceSettings() throws Exception {
        String original = backup.exportJson();
        String full = populate();
        for (String bad : List.of(original + "junk", "{bad}", new JSONObject(original).put("version", 2).toString(),
                new JSONObject(original).put("apiKey", "injected").toString(),
                new JSONObject(original).put(ConfigStore.LINK_TOOLS_KEY, "false").toString(),
                new JSONObject(original).put(ConfigStore.LINK_TOOLS_KEY, JSONObject.NULL).toString(),
                new JSONObject(original).put("browser", "invalid").toString(),
                original.replace("\"version\":1", "\"version\":1,\"version\":1"),
                original.replace("\"enabled\":true", "\"enabled\":1"))) {
            assertThrows(IllegalArgumentException.class, () -> backup.preview(bad));
            assertEquals(full, backup.exportJson());
        }
        var preview = backup.preview(original);
        config.setEnabled(false);
        assertThrows(IllegalStateException.class, () -> backup.restore(preview));
        assertFalse(config.enabled());
        assertEquals(1, rules.manualRules().size());
    }

    @Test public void rejectedFinalCommitRestoresRulesBrowserTranslationAndConfiguration() {
        String original = backup.exportJson();
        String full = populate();
        PreferenceCommitContext controlled = new PreferenceCommitContext(context);
        SettingsBackup target = new SettingsBackup(controlled);
        var preview = target.preview(original);
        controlled.reject = true;
        assertThrows(IllegalStateException.class, () -> target.restore(preview));
        assertEquals(full, backup.exportJson());
        assertEquals("synthetic-secret", new TranslationStore(context).load().apiKey);
        assertEquals(0, controlled.broadcasts);
    }
}
