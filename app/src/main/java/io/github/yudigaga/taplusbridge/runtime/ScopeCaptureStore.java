package io.github.yudigaga.taplusbridge.runtime;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import io.github.yudigaga.taplusbridge.hook.ScopeCapturePayload;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** One short-lived image or URL, transferred once through the authenticated host Binder. */
public final class ScopeCaptureStore {
    public static final int MAX_BYTES = 8 * 1024 * 1024;
    private final SecureRandom random = new SecureRandom();
    private final java.util.concurrent.ThreadPoolExecutor writer = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new java.util.concurrent.ArrayBlockingQueue<>(1), r -> {
        Thread t = new Thread(r, "TaplusBridge-scope-image"); t.setDaemon(true); return t;
    });
    private CaptureIo.Write sending;
    private final ScheduledExecutorService expiry = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "TaplusBridge-scope-expiry"); t.setDaemon(true); return t;
    });
    private record Entry(String nonce, int owner, String identity, String source, long until,
                         Bundle metadata, String kind, byte[] png, String url, String[] structuredUrls) {}
    private Entry entry;

    public synchronized String issue(int owner, RuntimeSnapshot config, Bundle metadata, byte[] png) {
        return issue(owner, config, metadata, "image", png, null);
    }

    public synchronized String issueText(int owner, RuntimeSnapshot config, Bundle metadata, String url) {
        return issue(owner, config, metadata, "text", null, url);
    }

    public synchronized String issueImage(int owner, RuntimeSnapshot config, Bundle metadata, byte[] png, String url) {
        return issueImage(owner, config, metadata, png, url, null);
    }

    public synchronized String issueImage(int owner, RuntimeSnapshot config, Bundle metadata, byte[] png,
                                          String url, String[] structuredUrls) {
        return issue(owner, config, metadata, "image", png, url, structuredUrls);
    }

    public synchronized String issueResume(int owner, RuntimeSnapshot config, Bundle metadata) {
        return issue(owner, config, metadata, "resume", null, null);
    }

    public synchronized String issueContent(int owner, RuntimeSnapshot config, Bundle metadata, String text, String url) {
        return issueContent(owner, config, metadata, text, url, null);
    }

    public synchronized String issueContent(int owner, RuntimeSnapshot config, Bundle metadata, String text,
                                            String url, String[] structuredUrls) {
        boolean hasText = ScopeCapturePayload.validContent(text);
        if (!hasText && (structuredUrls == null || (text != null && !text.isBlank())))
            throw new IllegalArgumentException("scope_content_invalid");
        Bundle data = new Bundle(metadata);
        if (hasText) data.putString("text", text); else data.remove("text");
        return issue(owner, config, data, "content", null, url, structuredUrls);
    }

    private String issue(int owner, RuntimeSnapshot config, Bundle metadata, String kind, byte[] png, String url) {
        return issue(owner, config, metadata, kind, png, url, null);
    }

    private String issue(int owner, RuntimeSnapshot config, Bundle metadata, String kind, byte[] png, String url,
                         String[] structuredUrls) {
        String source = metadata == null ? null : metadata.getString("source");
        boolean text = "text".equals(kind), image = "image".equals(kind);
        if (owner < 10000 || owner / 100000 != 0 || config == null || !config.enabled
                || (image ? !config.scopeCapture : "content".equals(kind) ? !config.recognition : !config.linkProbeFor(source))
                || !config.sourceScope.managed || !config.sourceScope.allows(source)
                || (url != null && (!config.linkProbeFor(source) || !ScopeCapturePayload.validTextUrl(url)))
                || (text && url == null)
                || (image && (png == null || png.length < 8 || png.length > MAX_BYTES
                        || png[0] != (byte) 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G')))
            throw new IllegalArgumentException("scope_capture_invalid");
        String[] urls = structuredUrls == null ? null : ScopeCapturePayload.checkedStructuredUrls(structuredUrls);
        Bundle data = new Bundle(metadata);
        data.remove(ScopeCapturePayload.STRUCTURED_URLS_KEY);
        byte[] token = new byte[24]; random.nextBytes(token);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(token);
        clear();
        entry = new Entry(nonce, owner, config.identity, source, SystemClock.elapsedRealtime() + 10_000,
                data, kind, image ? png.clone() : null, url, urls);
        expiry.schedule(() -> expire(nonce), 10, TimeUnit.SECONDS);
        return nonce;
    }

    public synchronized Bundle take(int owner, Bundle request, RuntimeSnapshot config) {
        Entry current = entry;
        if (current == null || request == null || owner != current.owner
                || !current.nonce.equals(request.getString("nonce"))) return Bundle.EMPTY;
        entry = null;
        if (SystemClock.elapsedRealtime() >= current.until || config == null || !config.enabled
                || ("image".equals(current.kind) ? !config.scopeCapture
                    : "content".equals(current.kind) ? !config.recognition : !config.linkProbeFor(current.source))
                || !config.identity.equals(current.identity) || !config.sourceScope.managed
                || !config.sourceScope.allows(current.source)) {
            erase(current); return Bundle.EMPTY;
        }
        if (!"image".equals(current.kind)) {
            Bundle result = responseData(current);
            result.putString("kind", current.kind);
            if (current.url != null) result.putString("url", current.url); else result.remove("url");
            result.putInt("bytes", 0); result.remove("fd"); result.putString("scope_identity", current.identity);
            return result;
        }
        ParcelFileDescriptor[] pipe;
        try { pipe = ParcelFileDescriptor.createPipe(); }
        catch (IOException unavailable) { erase(current); return Bundle.EMPTY; }
        try {
            // The Bundle owns the read end until Binder marshals it; the producer owns only its stream.
            sending = new CaptureIo.Write(new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]), current.png);
            writer.execute(sending);
            CaptureIo.expireReadEnd(pipe[0]);
            Bundle result = responseData(current);
            result.putString("scope_identity", current.identity);
            result.putString("kind", "image");
            if (current.url != null) result.putString("url", current.url); else result.remove("url");
            result.putParcelable("fd", pipe[0]); result.putInt("bytes", current.png.length);
            return result;
        } catch (RuntimeException rejected) {
            if (sending != null) { sending.close(); sending = null; }
            erase(current);
            for (var end : pipe) try { end.close(); } catch (IOException ignored) { }
            return Bundle.EMPTY;
        }
    }

    private static Bundle responseData(Entry entry) {
        Bundle result = new Bundle(entry.metadata);
        if (entry.structuredUrls != null)
            result.putStringArray(ScopeCapturePayload.STRUCTURED_URLS_KEY, entry.structuredUrls.clone());
        return result;
    }

    public synchronized void nativeResult(String source) {
        nativeResult(source, true);
    }
    public synchronized void nativeResult(String source, boolean hasValidUrl) {
        if (entry != null && entry.source.equals(source)
                && (hasValidUrl || (entry.structuredUrls == null
                    && !ScopeCapturePayload.validContent(entry.metadata.get("text"))))) clear();
    }
    private synchronized void expire(String nonce) { if (entry != null && entry.nonce.equals(nonce)) clear(); }
    public synchronized void clear() {
        if (sending != null) { writer.remove(sending); sending.close(); sending = null; }
        if (entry != null) erase(entry);
        entry = null;
    }
    private static void erase(Entry entry) {
        if (entry.png != null) java.util.Arrays.fill(entry.png, (byte) 0);
    }
}
