package io.github.yudigaga.taplusbridge.links;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import io.github.yudigaga.taplusbridge.bridge.BridgeContract;
import io.github.yudigaga.taplusbridge.config.RecognitionChannels;
import io.github.yudigaga.taplusbridge.hook.HostPolicy;
import io.github.yudigaga.taplusbridge.recognition.LinkExtractor;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import io.github.yudigaga.taplusbridge.runtime.RuntimeSnapshot;
import io.github.yudigaga.taplusbridge.runtime.ModuleProcessLifecycle;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Same-process, one-use capabilities keep recognized link collections out of exported Intents. */
public final class LinkChoiceRequests {
    public static final int MAX_LINKS = LinkExtractor.MAX_RESULTS, MAX_CHARS = LinkExtractor.MAX_INPUT_LENGTH;
    private static final long TTL = 30_000;
    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();
    private record Entry(long issued, List<String> links, String source, boolean clipboard, boolean shared, String identity, Bundle evidence,
                         ModuleProcessLifecycle.Lease lease) { }
    private LinkChoiceRequests() { }

    public static Intent prepare(Context context, List<String> supplied, String source, boolean clipboard) {
        return prepare(context, supplied, source, clipboard, false);
    }

    public static Intent prepareTools(Context context, String url, String source) {
        Intent chooser = prepare(context, List.of(url), source, false);
        return chooser == null ? null : chooser.setClass(context, LinkToolsActivity.class);
    }

    static Intent prepareShared(Context context, List<String> links) {
        return prepare(context, links, null, false, true);
    }

    private static synchronized Intent prepare(Context context, List<String> supplied, String source, boolean clipboard, boolean shared) {
        return issue(context, supplied, source, clipboard, shared, null);
    }

    public static Intent prepareScene(Context context, List<String> links, String source, boolean clipboard, Bundle values) {
        if (values == null || links == null || !java.util.Set.of("scene_text","scene_ocr","origins").containsAll(values.keySet())) return null;
        Bundle safe = new Bundle();
        int size = 0;
        for (String field : new String[]{"scene_text","scene_ocr"}) {
            if (!values.containsKey(field)) continue;
            if (!(values.get(field) instanceof String text) || text.isBlank() || text.indexOf(0) >= 0) return null;
            size += text.length();
            if (size > MAX_CHARS) return null;
            safe.putString(field,text);
        }
        if (links.isEmpty() && safe.isEmpty()) return null;
        if (values.containsKey("origins")) {
            if (!(values.get("origins") instanceof int[] masks) || masks.length != links.size()) return null;
            int limit = 1 << io.github.yudigaga.taplusbridge.recognition.SceneCandidates.Origin.values().length;
            for (int mask : masks) if (mask < 1 || mask >= limit) return null;
            safe.putIntArray("origins",masks.clone());
        }
        Intent intent = issue(context, links, source, clipboard, false, safe);
        return intent == null ? null : intent.setClass(context, LinkToolsActivity.class);
    }

    private static synchronized Intent issue(Context context, List<String> supplied, String source, boolean clipboard,
                                             boolean shared, Bundle evidence) {
        try {
            List<String> links = evidence != null && supplied.isEmpty() ? List.of() : normalize(supplied);
            if (evidence != null && links.size() != supplied.size()) return null;
            RuntimeSnapshot current = active(context, source, clipboard);
            if (current == null) return null;
            long now = SystemClock.elapsedRealtime();
            ENTRIES.entrySet().removeIf(item -> {
                if (live(item.getValue(), now)) return false;
                item.getValue().lease.close(); return true;
            });
            if (ENTRIES.size() >= 16) return null;
            byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes);
            String token = Base64.encodeToString(bytes, Base64.NO_WRAP | Base64.NO_PADDING | Base64.URL_SAFE);
            ENTRIES.put(token, new Entry(now, links, source, clipboard, shared, current.identity, evidence, ModuleProcessLifecycle.acquire(TTL)));
            new Handler(Looper.getMainLooper()).postDelayed(() -> remove(token), TTL);
            return new Intent().setComponent(new ComponentName(BridgeContract.APP_PACKAGE,
                    BridgeContract.APP_PACKAGE + ".links.LinkChoiceActivity"))
                    .putExtra("token", token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        } catch (RuntimeException malformed) { return null; }
    }

    public static synchronized Bundle consume(Context context, String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) return null;
        Entry entry = ENTRIES.remove(token);
        if (entry != null) entry.lease.close();
        if (!live(entry, SystemClock.elapsedRealtime()) || !isCurrent(context, entry.source, entry.clipboard, entry.identity)) return null;
        Bundle result = new Bundle(); result.putStringArrayList("links", new ArrayList<>(entry.links));
        if (entry.evidence != null) result.putAll(entry.evidence);
        if (entry.source != null) result.putString("source", entry.source);
        if (entry.shared) result.putBoolean("shared", true);
        result.putBoolean("clipboard", entry.clipboard); result.putString("identity", entry.identity);
        return result;
    }

    public static boolean isCurrent(Context context, String source, boolean clipboard, String identity) {
        RuntimeSnapshot current = active(context, source, clipboard);
        return identity != null && current != null && identity.equals(current.identity);
    }

    static List<String> normalize(Object value) {
        if (!(value instanceof List<?> links) || links.isEmpty() || links.size() > MAX_LINKS) throw invalid();
        int chars = 0; LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (Object item : links) {
            if (!(item instanceof String link) || !RouteLink.valid(link)) throw invalid();
            chars += link.length() + (chars == 0 ? 0 : 1); if (chars > MAX_CHARS) throw invalid();
            unique.add(link);
        }
        return List.copyOf(unique);
    }

    private static RuntimeSnapshot active(Context context, String source, boolean clipboard) {
        if (context == null || source != null && !HostPolicy.validPackage(source) || clipboard && source != null) return null;
        try {
            RuntimeSnapshot current = RuntimeSnapshot.current(context);
            if (!current.enabled || !current.recognition || clipboard && !current.channels.enabled(RecognitionChannels.Channel.CLIPBOARD)
                    || source != null && !current.sourceScope.allows(source)) return null;
            return current;
        } catch (RuntimeException unavailable) { return null; }
    }
    private static boolean live(Entry entry, long now) { return entry != null && now >= entry.issued && now - entry.issued < TTL; }
    private static synchronized void remove(String token) {
        Entry entry = ENTRIES.remove(token); if (entry != null) entry.lease.close();
    }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("invalid_link_choices"); }
}
