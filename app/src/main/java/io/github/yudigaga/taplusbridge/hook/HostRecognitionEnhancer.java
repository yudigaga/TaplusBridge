package io.github.yudigaga.taplusbridge.hook;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Spanned;
import android.text.style.URLSpan;
import android.view.View;
import android.widget.TextView;
import io.github.yudigaga.taplusbridge.bridge.BridgeContract;
import io.github.yudigaga.taplusbridge.recognition.LinkExtractor;
import io.github.yudigaga.taplusbridge.recognition.SceneCandidates;
import io.github.yudigaga.taplusbridge.recognition.SceneCandidates.Origin;
import io.github.yudigaga.taplusbridge.recognition.SceneEntities;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import io.github.yudigaga.taplusbridge.runtime.BridgeTransport;
import io.github.yudigaga.taplusbridge.config.RecognitionChannels;
import io.github.yudigaga.taplusbridge.config.RecognitionChannels.Channel;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import java.util.function.BiConsumer;

/** Local links join the host's existing cards; no destination is inferred from a title. */
public final class HostRecognitionEnhancer {
    private static final int MAX_METADATA_NODES = 128;
    private static final long PREVIEW_TTL_NANOS = 1_000_000_000L;
    private final Class<?> modelClass;
    private final Constructor<?> modelConstructor;
    private final Field title;
    private final Field category;
    private final Field detailUrl;
    private final Field packageName;
    private final Field intent;
    private final LinkedHashSet<String> links = new LinkedHashSet<>();
    private final Set<String> probeLinks = new LinkedHashSet<>();
    private List<String> structuredPreview = List.of();
    private static final Map<Object, LinkCard> LINK_CARDS = Collections.synchronizedMap(new WeakHashMap<>());
    // Clipboard and long-press models are bound by the same host hook. A second bind must read the new choice.
    private static final Map<Object, CachedPreview> FIRST_BROWSER_BINDS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Set<Object> OWNED_LINK_CARDS = Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));
    private final Set<Object> ownedCards = Collections.newSetFromMap(new WeakHashMap<>());
    private final SceneCandidates evidence = new SceneCandidates();
    private boolean directHit;
    private String sceneText = "", sceneOcr = "";
    private HostPicture picture;
    private List<String> codeUrls = List.of();
    public record LinkCard(List<String> links, String source, boolean clipboard, boolean tools,
                           Bundle evidence, HostPicture picture, String identity) {
        LinkCard(List<String> links, String source, boolean clipboard, boolean tools) {
            this(links,source,clipboard,tools,null,null,null);
        }
    }

    public static LinkCard linkCard(Object model) { return LINK_CARDS.get(model); }
    public static boolean isOwnedLinkCard(Object model) { return OWNED_LINK_CARDS.contains(model); }
    public static List<String> batchLinks(Object model) {
        LinkCard card = linkCard(model); return card == null ? List.of() : card.links();
    }
    private record PreviewKey(boolean local, boolean clipboard, String source, String url, String candidate) { }
    private final Map<PreviewKey, CachedPreview> previews = new LinkedHashMap<>();
    private String previewIdentity;
    private final Map<Object, Drawable> boundIcons = Collections.synchronizedMap(new WeakHashMap<>());
    private final Map<Object, String> boundTargets = Collections.synchronizedMap(new WeakHashMap<>());
    private final Set<String> reported = new LinkedHashSet<>();
    private long pickStartedNanos;
    private int performanceEvents;
    private int sourceEvents;
    private final Set<String> sourceChannels = new LinkedHashSet<>();
    private volatile Consumer<String> reporter = ignored -> { };
    private static final Set<String> DIAGNOSTIC_STAGES = Set.of("capture_text", "capture_catcher",
            "capture_image", "capture_clipboard", "capture_ocr", "capture_recommendation", "capture_segment",
            "publish_server", "publish_local", "bind_ner", "bind_recommend", "resolve",
            "apply_card", "icon", "icon_guard");
    private static final Set<String> DIAGNOSTIC_OUTCOMES = Set.of("reached", "success", "skipped",
            "unsupported", "empty", "none", "failed", "icon_requested", "icon_failed",
            "icon_displayed", "fields_missing", "captured", "published");
    private static final Set<String> DIAGNOSTIC_REASONS = Set.of("disabled", "recognition_disabled",
            "no_match", "ambiguous", "target_missing", "invalid_request", "unsupported_host",
            "unauthorized", "unknown", "empty_response", "invalid_preview", "exception", "resolved");
    private static final Set<String> PERF_OUTCOMES = Set.of("cache_hit", "success", "none", "failed");

    /** Optional process-local diagnostics: only fixed stages, counts, packages, and exception classes. */
    public void setReporter(Consumer<String> reporter) {
        this.reporter = reporter == null ? ignored -> { } : reporter;
    }

    void diagnostic(String stage, String outcome, String target, int input, int output,
                    Class<?> error, String reason) {
        if (!DIAGNOSTIC_STAGES.contains(stage) || !DIAGNOSTIC_OUTCOMES.contains(outcome)) return;
        String safeTarget = HostPolicy.validTarget(target) ? target : "none";
        int captured = capturedLinks().size();
        String key = stage + '/' + outcome + '/' + safeTarget;
        synchronized (reported) {
            if (reported.size() >= 64 || !reported.add(key)) return;
        }
        StringBuilder message = new StringBuilder("recognition stage=").append(stage)
                .append(" outcome=").append(outcome).append(" target=").append(safeTarget)
                .append(" input=").append(Math.max(0, Math.min(131072, input)))
                .append(" output=").append(Math.max(0, Math.min(131072, output)))
                .append(" captured=").append(captured);
        if (stage.startsWith("publish_")) message.append(" server=").append(Math.max(0, input))
                .append(" local=").append(Math.max(0, output - input)).append(" total=").append(Math.max(0, output));
        if (reason != null) message.append(" reason=")
                .append(DIAGNOSTIC_REASONS.contains(reason) ? reason : "unknown");
        if (error != null) {
            String name = error.getName();
            message.append(Throwable.class.isAssignableFrom(error) ? " exception=" : " class=")
                    .append(name.length() <= 256 && name.matches("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*")
                    ? name : "Throwable");
        }
        try { reporter.accept(message.toString()); }
        catch (RuntimeException ignored) { }
    }

    private void performance(String stage, long startedNanos, String outcome) {
        String safeOutcome = PERF_OUTCOMES.contains(outcome) ? outcome : "failed";
        long elapsedMicros = Math.max(0, (System.nanoTime() - startedNanos) / 1_000L);
        synchronized (reported) {
            if (performanceEvents >= 64) return;
            performanceEvents++;
        }
        try { reporter.accept("recognition perf stage=" + stage + " elapsed_us=" + elapsedMicros + " outcome=" + safeOutcome); }
        catch (RuntimeException ignored) { }
    }

    public HostRecognitionEnhancer(ClassLoader loader) throws ReflectiveOperationException {
        this(loader.loadClass("com.miui.contentextension.data.recognition.TextRecommendationInfo"));
    }

    HostRecognitionEnhancer(Class<?> model) throws ReflectiveOperationException {
        modelClass = model;
        modelConstructor = model.getDeclaredConstructor();
        modelConstructor.setAccessible(true);
        title = stringField(model, "title");
        category = stringField(model, "cat");
        detailUrl = stringField(model, "detailUrl");
        packageName = stringField(model, "packageName");
        intent = stringField(model, "intent");
    }

    synchronized void previewPolicy(String identity) {
        if (identity == null || identity.isBlank() || !identity.equals(previewIdentity)) {
            invalidatePreviews();
            previewIdentity = identity;
        }
    }

    synchronized void invalidatePreviews() {
        synchronized (previews) { previews.clear(); }
        for (Object card : ownedCards) FIRST_BROWSER_BINDS.remove(card);
        boundIcons.clear();
        boundTargets.clear();
    }

    public synchronized void clear() {
        invalidatePreviews();
        previewIdentity = null;
        for (Object card : ownedCards) LINK_CARDS.remove(card);
        ownedCards.clear();
        links.clear();
        probeLinks.clear();
        structuredPreview = List.of();
        evidence.clear();
        directHit=false; sceneText=sceneOcr=""; picture=null; codeUrls=List.of();
        pickStartedNanos = 0;
        synchronized (reported) {
            reported.clear();
            performanceEvents = 0;
            sourceEvents = 0;
            sourceChannels.clear();
        }
    }

    public synchronized void beginPick() { pickStartedNanos = System.nanoTime(); }

    /** Only the explicit current selection can provide context for a tools request. */
    public synchronized void captureText(String text) {
        captureText(text, "native");
    }

    public synchronized void captureText(String text, String channel) {
        if (channel == null || !Set.of("native", "assist", "ocr", "server", "clipboard", "probe").contains(channel)) return;
        if ("clipboard".equals(channel)) selectedText(text);
        if ("ocr".equals(channel) && text!=null && text.length()<=LinkExtractor.MAX_INPUT_LENGTH)
            sceneOcr=text;
        List<String> found = "ocr".equals(channel)
                ? io.github.yudigaga.taplusbridge.recognition.OcrLinks.read(text,false).literal()
                : LinkExtractor.extract(text);
        captureLinks(found, channel, text == null ? 0 : text.length());
    }

    synchronized void selectedText(String value) {
        sceneText = SceneEntities.mayContain(value) && value.indexOf(0)<0 && !value.stripLeading().startsWith("<")
                ? value : "";
    }
    synchronized void picture(HostPicture frame) { picture=frame; codeUrls=List.of(); }
    synchronized Bitmap ocrRegion(Bitmap bitmap) { return picture==null ? bitmap : picture.ocrRegion(bitmap); }
    synchronized boolean scanned(HostPicture frame,List<String> urls) {
        if (frame==null || frame!=picture || !frame.usable()) return false;
        codeUrls=List.copyOf(urls);
        return !urls.isEmpty();
    }
    synchronized boolean hasSceneContent() {
        return hasPreviewLinks() || !sceneText.isEmpty() || !sceneOcr.isBlank() || picture!=null && picture.usable();
    }

    private void captureLinks(List<String> found, String channel, int inputLength) {
        if (!found.isEmpty()) evidence.addAll(found, switch(channel) {
            case "assist" -> Origin.ASSIST;
            case "clipboard" -> Origin.CLIPBOARD;
            case "probe" -> Origin.PROBE;
            case "server" -> Origin.SERVER;
            case "ocr" -> Origin.OCR;
            default -> Origin.NATIVE;
        });
        int previousSize = links.size();
        for (String url : found) {
            if (links.size() >= LinkExtractor.MAX_RESULTS) break;
            links.add(url);
        }
        if (!found.isEmpty()) {
            boolean first = sourceChannels.add(channel);
            // Reserve one event for every source so repeated server results cannot hide late OCR evidence.
            if (sourceEvents < 32 && (first || sourceEvents < 32 - (6 - sourceChannels.size()))) {
                sourceEvents++;
                try { reporter.accept("recognition source stage=links channel=" + channel + " found=" + found.size()
                        + " added=" + (links.size() - previousSize) + " total=" + links.size()); }
                catch (RuntimeException ignored) { }
            }
        }
        diagnostic("capture_text", links.isEmpty() ? "empty" : "captured", null,
                inputLength, links.size(), null, null);
        if (previousSize == 0 && !links.isEmpty() && pickStartedNanos > 0)
            performance("pick_to_url", pickStartedNanos, "success");
    }

    public synchronized List<String> capturedLinks() { return new ArrayList<>(links); }

    synchronized void replaceStructuredPreview(List<String> urls) { replaceStructuredPreview(urls,false); }
    synchronized void replaceStructuredPreview(List<String> urls, boolean direct) {
        structuredPreview = List.copyOf(urls);
        directHit=direct && !urls.isEmpty();
    }

    synchronized boolean hasPreviewLinks() { return !structuredPreview.isEmpty() || !links.isEmpty(); }
    public synchronized int previewCount() { return structuredPreview.isEmpty() ? links.size() : structuredPreview.size(); }

    private record PreviewLinks(List<String> urls, boolean structured) { }

    private synchronized PreviewLinks previewLinks(boolean clipboard) {
        return clipboard || structuredPreview.isEmpty()
                ? new PreviewLinks(capturedLinks(), false) : new PreviewLinks(structuredPreview, true);
    }

    private static boolean addLinks(Set<String> links, String text) {
        return addLinks(links, LinkExtractor.extract(text));
    }

    private static boolean addLinks(Set<String> links, List<String> found) {
        for (String url : found) {
            if (links.size() >= LinkExtractor.MAX_RESULTS) break;
            links.add(url);
        }
        return !found.isEmpty();
    }

    /** Existing server URL cards also end the need to simulate a click on the original source. */
    public synchronized void captureRecommendationLinks(List<?> recommendations) {
        if(recommendations==null)return;
        Set<String> found = new LinkedHashSet<>();
        for(Object info:recommendations)if(modelClass.isInstance(info) && !HostCaptureAction.isAction(info)) {
            String url = read(detailUrl,info);
            if (RouteLink.valid(url)) found.add(url); else addLinks(found, url);
            Intent candidate=nativeCandidate(info);
            if (candidate != null && RouteLink.valid(candidate.getDataString())) found.add(candidate.getDataString());
        }
        captureLinks(List.copyOf(found), "server", found.stream().mapToInt(String::length).sum());
    }

    public synchronized void captureProbeUrl(String url) {
        if (!RouteLink.valid(url)) return;
        captureLinks(List.of(url), "probe", url.length()); probeLinks.add(url);
    }
    public synchronized boolean isProbeRecommendation(Object info) {
        return modelClass.isInstance(info) && probeLinks.contains(read(detailUrl, info));
    }

    /** ContentCatcher supplies richer pick_mode metadata on some ROM/app combinations. */
    public void capture(Object catcherResult) {
        capture(catcherResult, RecognitionChannels.defaults());
    }

    public void capture(Object catcherResult, RecognitionChannels channels) {
        if (catcherResult == null) return;
        captureChannels(catcherResult, channels, (urls, channel) -> {
            synchronized (this) {
                if (channel == null) addLinks(links, urls);
                else if ("probe".equals(channel)) captureProbeUrl(urls.get(0));
                else captureLinks(urls, channel, urls.stream().mapToInt(String::length).sum());
            }
        }, this::reportPickEvidence);
        diagnostic("capture_catcher", "captured", null, 0, capturedLinks().size(), null, null);
    }

    /** Shares the recognition scanner without requiring the host's recommendation model. */
    static List<String> catcherLinks(Object catcherResult) {
        return catcherLinks(catcherResult, RecognitionChannels.defaults());
    }

    static List<String> catcherLinks(Object catcherResult, RecognitionChannels channels) {
        Set<String> found = new LinkedHashSet<>();
        captureChannels(catcherResult, channels, (text, channel) -> addLinks(found, text), null);
        return new ArrayList<>(found);
    }

    private static void captureChannels(Object result, RecognitionChannels channels, BiConsumer<List<String>, String> capture,
                                        Consumer<String> pickEvidence) {
        boolean forwarded = RecognitionPolicy.marked(result, "taplus_drag");
        Map<?, ?> properties = RecognitionPolicy.properties(result);
        if ((forwarded || channels.enabled(Channel.ASSIST)) && properties.get("taplus_scope_text") instanceof String text)
            capture.accept(LinkExtractor.extract(text), forwarded ? null : "assist");
        if (properties.get("taplus_scope_link_url") instanceof String url && ScopeCapturePayload.validTextUrl(url))
            capture.accept(List.of(url), forwarded ? null : "probe");
        if (forwarded) {
            try { capture.accept(LinkExtractor.extract(HostScopeCaptureHooks.nativeText(result)), null); }
            catch (ReflectiveOperationException | RuntimeException ignored) { }
        } else if (channels.enabled(Channel.NATIVE)) {
            Set<String> found = new LinkedHashSet<>();
            if (properties.get("taplus_native_text") instanceof String text) addLinks(found, text);
            Consumer<Object> scan = payload -> scanPayload(payload, text -> addLinks(found, text));
            catcherPayloads(result, pickEvidence == null ? scan : payload -> scanNativePick(payload, found, pickEvidence),
                    scan, ignored -> { });
            capture.accept(List.copyOf(found), "native");
        }
    }

    private void reportPickEvidence(String evidence) {
        synchronized (reported) {
            if (reported.size() >= 64 || !reported.add(evidence)) return;
        }
        try { reporter.accept(evidence); }
        catch (RuntimeException ignored) { }
    }

    private static void scanNativePick(Object payload, Set<String> links, Consumer<String> evidence) {
        CharSequence acquired = null;
        int acquiredLength = -1;
        boolean scopeCapture = false;
        try {
            Object raw = payload instanceof Map<?, ?> map ? map.get("pick_mode") : null;
            scopeCapture = raw instanceof Bundle bundle && bundle.getBoolean("taplus_scope_capture");
            if (!scopeCapture) {
                Object supplied = raw instanceof Bundle bundle ? bundle.get("viewContent")
                        : raw instanceof Map<?, ?> map ? map.get("viewContent") : raw;
                if (supplied instanceof CharSequence text) {
                    acquired = text;
                    acquiredLength = text.length();
                }
            }
        } catch (RuntimeException unavailable) {
            // Unreadable diagnostic metadata cannot suppress ordinary extraction.
        }
        if (scopeCapture) {
            scanPayload(payload, text -> addLinks(links, text));
            return;
        }
        CharSequence selected = acquired;
        boolean[] selectedScanned = {false};
        boolean[] selectedUrl = {false};
        scanPayloadWithOrigin(payload, (candidate, origin) -> {
            boolean found = addLinks(links, candidate);
            if (selected != null && origin == selected) {
                selectedScanned[0] = true;
                selectedUrl[0] |= found;
            }
        });
        String acquiredChars = acquiredLength < 0 ? "unknown" : Integer.toString(acquiredLength);
        String hasUrl = selectedScanned[0] && (selectedUrl[0]
                || acquiredLength >= 0 && acquiredLength <= LinkExtractor.MAX_INPUT_LENGTH)
                ? Boolean.toString(selectedUrl[0]) : "unknown";
        evidence.accept("recognition pick_evidence source=host_text_pick acquired_chars=" + acquiredChars
                + " visible_chars=unknown full_chars=unknown input_url=" + hasUrl);
    }

    private static void catcherPayloads(Object catcherResult, Consumer<Object> textPick, Consumer<Object> capture,
                                        Consumer<Class<?>> failure) {
        if (catcherResult == null) return;
        try {
            Method params = catcherResult.getClass().getMethod("getParams", String.class);
            textPick.accept(params.invoke(catcherResult, "text_pick"));
            capture.accept(params.invoke(catcherResult, "image_pick"));
            try {
                Method properties = catcherResult.getClass().getMethod("getPropertyMap");
                capture.accept(properties.invoke(catcherResult));
            } catch (NoSuchMethodException ignored) { }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Missing structured metadata is not a reason to invent a destination.
            failure.accept(ignored.getClass());
        }
        // ContentCatcher may return results under a job tag other than text_pick/image_pick.
        // This SDK container is optional; inspect only its bounded Map payload and keep
        // the existing pick-mode capture useful when the SDK method is absent or fails.
        try {
            Method results = catcherResult.getClass().getMethod("getResults");
            Object payload = results.invoke(catcherResult);
            if (payload instanceof Map<?, ?>) capture.accept(payload);
        } catch (NoSuchMethodException ignored) {
            // Keep the existing getParams/getPropertyMap path if this optional method is absent.
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            failure.accept(ignored.getClass());
        }
    }

    /** Only scalar strings and bounded containers are inspected; arbitrary message objects are not walked. */
    public void capturePayload(Object payload) {
        scanPayload(payload, urls -> {
            synchronized (this) { captureLinks(urls, "native", urls.stream().mapToInt(String::length).sum()); }
        });
    }

    private static void scanPayload(Object payload, Consumer<List<String>> capture) {
        scanPayloadWithOrigin(payload, (value, ignored) -> capture.accept(value));
    }

    private static void scanPayloadWithOrigin(Object payload, BiConsumer<List<String>, CharSequence> capture) {
        Set<Object> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        int[] budget = {MAX_METADATA_NODES};
        scanPayload(payload, capture, visited, budget, 0);
    }

    @SuppressWarnings("deprecation")
    private static void scanPayload(Object payload, BiConsumer<List<String>, CharSequence> capture, Set<Object> visited,
                                    int[] budget, int depth) {
        if (payload == null || depth > 5 || budget[0]-- <= 0) return;
        if (payload instanceof CharSequence text) {
            if (payload instanceof Spanned spanned) {
                URLSpan[] spans = spanned.getSpans(0, spanned.length(), URLSpan.class);
                for (int i = 0; i < Math.min(spans.length, MAX_METADATA_NODES); i++) {
                    String address = spans[i].getURL();
                    if (RouteLink.valid(address)) capture.accept(List.of(address), text);
                }
            }
            capture.accept(LinkExtractor.extract(text.toString()), text);
            return;
        }
        if (!visited.add(payload)) return;
        if (payload instanceof Uri uri) {
            if (RouteLink.valid(uri.toString())) capture.accept(List.of(uri.toString()), null);
        } else if (payload instanceof Intent capturedIntent) {
            scanPayload(capturedIntent.getData(), capture, visited, budget, depth + 1);
            scanPayload(capturedIntent.getExtras(), capture, visited, budget, depth + 1);
        } else if (payload instanceof Bundle bundle) {
            if (bundle.getBoolean("taplus_scope_capture") || bundle.getBoolean("taplus_drag")) return;
            for (String key : bundle.keySet()) {
                if (budget[0] <= 0) break;
                // An image thumbnail URL is not the shared card's landing page.
                if (!key.startsWith("taplus_") && !imageMetadata(key)) {
                    try { scanPayload(bundle.get(key), capture, visited, budget, depth + 1); }
                    catch (RuntimeException ignored) { }
                }
            }
        } else if (payload instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (budget[0] <= 0) break;
                if (!String.valueOf(entry.getKey()).startsWith("taplus_") && !imageMetadata(String.valueOf(entry.getKey())))
                    scanPayload(entry.getValue(), capture, visited, budget, depth + 1);
            }
        } else if (payload instanceof Iterable<?> values) {
            for (Object value : values) {
                if (budget[0] <= 0) break;
                scanPayload(value, capture, visited, budget, depth + 1);
            }
        } else if (payload.getClass().isArray() && !payload.getClass().getComponentType().isPrimitive()) {
            int size = Math.min(Array.getLength(payload), MAX_METADATA_NODES);
            for (int i = 0; i < size && budget[0] > 0; i++)
                scanPayload(Array.get(payload, i), capture, visited, budget, depth + 1);
        }
    }

    private static boolean imageMetadata(String key) {
        if (key == null) return false;
        return switch (key.toLowerCase(java.util.Locale.ROOT)) {
            case "imgurl", "viewbitmap", "thumburl", "thumbnail", "thumbnailurl", "icon", "iconurl",
                    "sourceicon", "coverurl" -> true;
            default -> false;
        };
    }

    /** Returns a new list, leaving the host's cached server result untouched. */
    public ArrayList<Object> mergeClipboard(Context context, List<?> originals) {
        return merge(context, originals == null ? new ArrayList<>() : new ArrayList<>(originals), null, true);
    }

    public ArrayList<Object> merge(Context context, ArrayList<?> originals, String source) {
        return merge(context, originals, source, false);
    }

    private ArrayList<Object> merge(Context context, ArrayList<?> originals, String source, boolean clipboard) {
        ArrayList<Object> result = new ArrayList<>();
        Set<String> existing = new LinkedHashSet<>();
        if (originals != null) for (Object info : originals) {
            if (modelClass.isInstance(info)) {
                String url = read(detailUrl, info);
                if (ScopeCapturePayload.validTextUrl(url)) existing.add(url);
                else if (url != null) existing.addAll(LinkExtractor.extract(url));
            }
        }
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        Map<String, Preview> destinations = new LinkedHashMap<>();
        PreviewLinks preview = previewLinks(clipboard);
        List<String> pending = new ArrayList<>();
        if (context != null) for (String url : preview.urls()) if (existing.add(url)) pending.add(url);
        Map<String, Preview> resolvedLinks = resolveLocal(context, pending, source, clipboard);
        for (String url : pending) {
            Preview resolved = resolvedLinks.get(url);
            if (resolved == null) continue;
            // Browser fallbacks have no rule for the multi-link chooser to revalidate on click.
            String group = resolved.browserFallback() ? resolved.target() + '\n' + url : resolved.target();
            grouped.computeIfAbsent(group, ignored -> new ArrayList<>()).add(url);
            destinations.put(group, resolved);
        }
        for (Map.Entry<String, List<String>> entry : grouped.entrySet()) {
            List<String> selected = List.copyOf(entry.getValue());
            Preview resolved = destinations.get(entry.getKey());
            try {
                Object model = newModel(selected.get(0), resolved.target(), resolved.label(), preview.structured());
                if (selected.size() > 1) title.set(model, groupTitle(selected, resolved.label()));
                synchronized (this) { ownedCards.add(model); }
                OWNED_LINK_CARDS.add(model);
                LINK_CARDS.put(model, new LinkCard(selected, source, clipboard, false));
                if (pending.size() > 1 && resolved.browserFallback())
                    FIRST_BROWSER_BINDS.put(model, new CachedPreview(System.nanoTime(), resolved));
                result.add(model);
            } catch (ReflectiveOperationException ignored) { }
        }
        if (originals != null) for (Object original : originals) {
            if (HostCaptureAction.isAction(original)) continue;
            result.add(original);
        }
        return result;
    }

    synchronized void appendTools(ArrayList<Object> cards, String source, boolean clipboard, boolean linkToolsEnabled) {
        if (!hasSceneContent()) return;
        if (!linkToolsEnabled) {
            cards.removeIf(card -> {
                LinkCard entry = linkCard(card);
                return entry != null && entry.tools() && entry.picture() == null;
            });
        }
        for (Object card : cards) {
            LinkCard entry = linkCard(card);
            if (entry != null && entry.tools()) return;
        }
        if (picture!=null && picture.usable() && !clipboard && HostPolicy.validTarget(source)) {
            String caption = codeUrls.isEmpty() ? "框选识别" : "框选识别 · 发现图码";
            addToolCard(cards,caption,new LinkCard(List.of(),source,false,true,null,picture,previewIdentity));
        }
        if (!linkToolsEnabled) return;
        SceneCandidates ranked=new SceneCandidates();
        for (int i=0;i<structuredPreview.size();i++)
            ranked.add(structuredPreview.get(i),i==0 && directHit ? Origin.TOUCH : Origin.CARD);
        for (SceneCandidates.Candidate candidate:evidence.ordered())
            for (Origin origin:candidate.origins()) ranked.add(candidate.url(),origin);
        for (String address:links) if (!evidence.contains(address)) ranked.add(address,Origin.NATIVE);
        ranked.addAll(codeUrls, Origin.QR);
        List<String> urls=ranked.urls();
        if (urls.isEmpty() && sceneText.isEmpty() && sceneOcr.isBlank()) return;
        Bundle body=new Bundle();
        body.putIntArray("origins", ranked.masks());
        if (!sceneText.isEmpty()) body.putString("scene_text",sceneText);
        if (!sceneOcr.isBlank() && sceneOcr.indexOf(0)<0 && sceneText.length()+sceneOcr.length()<=LinkExtractor.MAX_INPUT_LENGTH)
            body.putString("scene_ocr",sceneOcr);
        addToolCard(cards,urls.isEmpty() ? "内容识别" : "链接工具",
                new LinkCard(urls,source,clipboard,true,body,null,previewIdentity));
    }

    private void addToolCard(ArrayList<Object> cards,String caption, LinkCard entry) {
        try {
            Object model = modelConstructor.newInstance();
            title.set(model, caption);
            category.set(model, "URL");
            packageName.set(model, BridgeContract.APP_PACKAGE);
            ownedCards.add(model);
            OWNED_LINK_CARDS.add(model);
            LINK_CARDS.put(model, entry);
            cards.add(model);
        } catch (ReflectiveOperationException failure) {
            diagnostic("bind_recommend", "failed", null, 0, 0, failure.getClass(), null);
        }
    }

    private static String groupTitle(List<String> selected, String label) {
        boolean downloads = selected.stream().allMatch(link -> !io.github.yudigaga.taplusbridge.recognition.RouteLink.validHttp(link));
        return downloads ? "向" + label + "批量添加 " + selected.size() + " 条" : "在" + label + "选择 " + selected.size() + " 条链接";
    }

    Object newModel(String url, String target, String label) throws ReflectiveOperationException {
        return newModel(url, target, label, false);
    }

    private Object newModel(String url, String target, String label, boolean structured)
            throws ReflectiveOperationException {
        if (!HostPolicy.validTarget(target) || label == null || label.isBlank()
                || !(structured ? ScopeCapturePayload.validTextUrl(url) : RouteLink.valid(url)))
            throw new IllegalArgumentException("Invalid card preview");
        Object model = modelConstructor.newInstance();
        title.set(model, "在" + label + "打开");
        category.set(model, "URL");
        detailUrl.set(model, url);
        packageName.set(model, target);
        // The host builds its stock fallback; the bridge rule decides the actual destination on click.
        intent.set(model, null);
        return model;
    }

    /** Run before bindRecommendInfo/bindNerInfo/bindDeviceInfo so recycled cards lose their old icon. */
    public void beforeBind(Object card) {
        Object icon = value(card, "mRecommendIcon");
        if (icon != null) {
            boundIcons.remove(icon);
            boundTargets.remove(icon);
        }
    }

    public void bindRecommendation(Object card, Object info, String source) {
        diagnostic("bind_recommend", "reached", null, 0, capturedLinks().size(), null, null);
        beforeBind(card);
        if (HostCaptureAction.isAction(info)) { HostCaptureAction.bind(card); return; }
        if (!(card instanceof View view) || !modelClass.isInstance(info)) {
            diagnostic("bind_recommend", "skipped", null, 0, 0, null, null);
            return;
        }
        if (HostPolicy.isTranslation(read(category, info))) {
            HostActionTargets.Target target = HostActionTargets.read(view.getContext(), "translate", source);
            if (target != null) applyCard(card, new Preview(target.packageName(), target.title(), target.icon(), false), true);
            return;
        }
        Intent candidate = nativeCandidate(info);
        String rawIntent = read(intent, info);
        if (rawIntent != null && !rawIntent.isEmpty() && candidate == null) {
            diagnostic("bind_recommend", "unsupported", null, 0, 0, null, null);
            return;
        }
        LinkCard selected = linkCard(info);
        if (selected != null && selected.tools()) {
            String name=read(title,info);
            applyCard(card, new Preview(BridgeContract.APP_PACKAGE,name,null,false));
            Object caption = value(card, "mRecommendTitle"), summary = value(card, "mRecommendAbstract");
            if (caption instanceof TextView label) label.setText(selected.links().size()<=1
                    ? name : name+" · " + selected.links().size() + " 条");
            if (summary instanceof TextView label) label.setText(selected.picture()!=null ? "文字、二维码和条形码"
                    : selected.links().isEmpty() ? "查看内容和可用操作" : "查看来源、复制、分享或添加规则");
            return;
        }
        CachedPreview first = selected == null ? null : FIRST_BROWSER_BINDS.remove(info);
        Preview resolved = first != null && first.fresh(System.nanoTime()) ? first.preview()
                : selected == null ? resolve(view.getContext(), read(detailUrl, info), candidate, source)
                : resolve(view.getContext(), selected.links().get(0), null, selected.source(), true, selected.clipboard());
        if (resolved != null) applyCard(card, resolved);
        if (resolved != null && selected != null && selected.links().size() > 1) {
            Object caption = value(card, "mRecommendTitle");
            if (caption instanceof TextView text) text.setText(groupTitle(selected.links(), resolved.label()));
        }
        diagnostic("bind_recommend", resolved == null ? "none" : "success",
                resolved == null ? null : resolved.target(), 0, 0, null, null);
    }

    public void bindNer(Object card, Object entity, String ignoredSource) {
        diagnostic("bind_ner", "reached", null, 0, capturedLinks().size(), null, null);
        beforeBind(card);
        if (!(card instanceof View view) || entity == null) {
            diagnostic("bind_ner", "skipped", null, 0, 0, null, null);
            return;
        }
        try {
            Method type = entity.getClass().getMethod("getEntityClass");
            if (!"URL".equals(type.invoke(entity))) {
                diagnostic("bind_ner", "unsupported", null, 0, 0, null, null);
                return;
            }
            String url = (String) entity.getClass().getMethod("getEntityStr").invoke(entity);
            List<String> extracted = RouteLink.valid(url) ? List.of(url) : LinkExtractor.extract(url);
            if (extracted.isEmpty()) {
                diagnostic("bind_ner", "empty", null, 0, 0, null, null);
                return;
            }
            Preview resolved = resolve(view.getContext(), extracted.get(0), null, null);
            if (resolved != null) applyCard(card, resolved);
            diagnostic("bind_ner", resolved == null ? "none" : "success",
                    resolved == null ? null : resolved.target(), extracted.size(), 0, null, null);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            diagnostic("bind_ner", "failed", null, 0, 0, ignored.getClass(), null);
        }
    }

    /** Used by a narrow SourceIcon hook to prevent late stock async jobs restoring the browser icon. */
    public Drawable iconFor(Object sourceIcon) { return boundIcons.get(sourceIcon); }

    public void iconDisplayed(Object sourceIcon) {
        String target = boundTargets.get(sourceIcon);
        if (target != null) diagnostic("icon_guard", "icon_displayed", target, 0, 0, null, null);
    }

    private Intent nativeCandidate(Object info) {
        String raw = read(intent, info);
        if (raw == null || raw.isEmpty()) {
            String target = read(packageName, info);
            String url = read(detailUrl, info);
            // Mirror the clicked builder's launcher recovery when the stock host has no deep link.
            if (HostPolicy.validTarget(target) && (HostPolicy.hostUsesLauncher(target)
                    || url == null || url.isEmpty())) return new Intent(Intent.ACTION_MAIN)
                            .setPackage(target).addCategory(Intent.CATEGORY_LAUNCHER);
            return null;
        }
        if (raw.length() > 32768) return null;
        try {
            Intent candidate = Intent.parseUri(raw, 0);
            if (!Intent.ACTION_VIEW.equals(candidate.getAction()) || candidate.getSelector() != null
                    || candidate.getClipData() != null) return null;
            String target = read(packageName, info);
            if (candidate.getPackage() == null && candidate.getComponent() == null
                    && HostPolicy.validTarget(target)) candidate.setPackage(target);
            return candidate;
        } catch (java.net.URISyntaxException ignored) { return null; }
    }

    @SuppressWarnings("deprecation")
    private Map<String, Preview> resolveLocal(Context context, List<String> pending, String source, boolean clipboard) {
        Map<String, Preview> resolved = new LinkedHashMap<>();
        if (pending.size() == 1) {
            String url = pending.get(0);
            resolved.put(url, resolve(context, url, null, source, true, clipboard));
            return resolved;
        }
        Map<String, Preview> targets = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        long now = System.nanoTime();
        for (String url : pending) {
            Preview cached = cachedPreview(new PreviewKey(true, clipboard, source, url, null), now);
            if (cached == null) missing.add(url);
            else {
                resolved.put(url, cached);
                targets.put(cached.target(), cached);
            }
        }
        for (int index = 0; index < missing.size();) {
            ArrayList<String> urls = new ArrayList<>();
            int chars = 0;
            while (index < missing.size() && urls.size() < BridgeContract.PREVIEW_LINKS) {
                String url = missing.get(index);
                if (!urls.isEmpty() && chars + url.length() > BridgeContract.PREVIEW_CHARS) break;
                urls.add(url); chars += url.length(); index++;
            }
            long began = System.nanoTime();
            Bundle query = new Bundle();
            query.putStringArrayList("links", urls);
            query.putStringArrayList("known_targets", new ArrayList<>(targets.keySet()));
            query.putString("source", source); query.putBoolean("clipboard", clipboard);
            try {
                Bundle response = BridgeTransport.call(context, BridgeContract.RESOLVE_BATCH, query);
                ArrayList<Bundle> rows = response == null ? null : response.getParcelableArrayList("results");
                Bundle display = response == null ? null : response.getBundle("targets");
                if (rows == null || rows.size() != urls.size() || display == null) {
                    diagnostic("resolve", "none", null, urls.size(), 0, null,
                            response == null ? "empty_response" : response.getString("reason", "invalid_preview"));
                    performance("resolve", began, "none");
                    continue;
                }
                int matches = 0;
                for (int i = 0; i < rows.size(); i++) {
                    Bundle row = rows.get(i);
                    String name = row.getString("target");
                    if (!HostPolicy.validTarget(name)) {
                        diagnostic("resolve", "none", null, 1, 0, null, row.getString("reason", "invalid_preview"));
                        continue;
                    }
                    Preview target = targets.get(name);
                    if (target == null) {
                        Bundle app = display.getBundle(name);
                        String title = app == null ? null : app.getString("title");
                        if (title == null || title.isBlank() || title.length() > 256) continue;
                        target = new Preview(name, title, app.getParcelable("icon"), false);
                        targets.put(name, target);
                    }
                    Preview decision = row.getBoolean("browser_fallback")
                            ? new Preview(name, target.label(), target.icon(), true) : target;
                    resolved.put(urls.get(i), decision);
                    rememberPreview(new PreviewKey(true, clipboard, source, urls.get(i), null), decision, began);
                    matches++;
                    diagnostic("resolve", "success", name, 1, target.icon() == null ? 0 : 1, null, null);
                }
                performance("resolve", began, matches == 0 ? "none" : "success");
            } catch (RuntimeException unavailable) {
                diagnostic("resolve", "failed", null, urls.size(), 0, unavailable.getClass(), "exception");
                performance("resolve", began, "failed");
            }
        }
        return resolved;
    }

    private Preview resolve(Context context, String url, Intent candidate, String source) {
        return resolve(context, url, candidate, source, false, false);
    }

    private Preview cachedPreview(PreviewKey key, long now) {
        synchronized (previews) {
            CachedPreview cached = previews.get(key);
            return cached != null && cached.fresh(now) ? cached.preview() : null;
        }
    }

    private void rememberPreview(PreviewKey key, Preview resolved, long now) {
        // Browser preferences may change between two binds of the same card.
        if (resolved == null || resolved.browserFallback()) return;
        synchronized (previews) {
            if (previews.size() >= LinkExtractor.MAX_RESULTS) previews.clear();
            previews.put(key, new CachedPreview(now, resolved));
        }
    }

    private Preview resolve(Context context, String url, Intent candidate, String source, boolean local, boolean clipboard) {
        if (context == null || (url == null && candidate == null)) {
            diagnostic("resolve", "skipped", null, 0, 0, null, "invalid_request");
            return null;
        }
        long startedNanos = System.nanoTime();
        PreviewKey key = new PreviewKey(local, clipboard, source, url, candidate == null ? null : candidate.toUri(0));
        Preview cached = cachedPreview(key, startedNanos);
        if (cached != null) {
            performance("resolve", startedNanos, "cache_hit");
            return cached;
        }
        Preview resolved = null;
        String perfOutcome = "none";
        try {
            Bundle request = new Bundle();
            request.putString("url", url);
            request.putString("source", source);
            request.putBoolean("local_recognition", local);
            if (clipboard) request.putBoolean("clipboard", true);
            request.putParcelable("candidate", candidate);
            Bundle response = io.github.yudigaga.taplusbridge.runtime.BridgeTransport.call(context,"resolve",request);
            String target = response == null ? null : response.getString("target");
            String label = response == null ? null : response.getString("title");
            if (HostPolicy.validTarget(target) && label != null && !label.isBlank() && label.length() <= 256) {
                @SuppressWarnings("deprecation") Bitmap icon = response.getParcelable("icon");
                resolved = new Preview(target, label, icon, response.getBoolean("browser_fallback"));
                perfOutcome = "success";
                diagnostic("resolve", "success", target, 0, icon == null ? 0 : 1, null, null);
            } else {
                String reason = response == null ? "empty_response" : response.getString("reason", "unknown");
                diagnostic("resolve", "none", null, 0, 0, null, reason);
            }
        } catch (RuntimeException ignored) {
            perfOutcome = "failed";
            diagnostic("resolve", "failed", null, 0, 0, ignored.getClass(), "exception");
        }
        rememberPreview(key, resolved, startedNanos);
        performance("resolve", startedNanos, perfOutcome);
        return resolved;
    }

    private void applyCard(Object card, Preview preview) {
        applyCard(card, preview, false);
    }

    private void applyCard(Object card, Preview preview, boolean translation) {
        long startedNanos = System.nanoTime();
        try {
            Object titleView = value(card, "mRecommendTitle");
            Object subtitleView = value(card, "mRecommendAbstract");
            Object sourceIcon = value(card, "mRecommendIcon");
            diagnostic("apply_card", titleView instanceof TextView && subtitleView instanceof TextView
                    && sourceIcon != null ? "reached" : "fields_missing", preview.target(), 0, 0, null, null);
            if (titleView instanceof TextView text) text.setText(translation ? "使用" + preview.label() + "翻译" : "在" + preview.label() + "打开");
            if (subtitleView instanceof TextView text) {
                text.setText(preview.label());
                text.setVisibility(View.VISIBLE);
            }
            if (!(card instanceof View view) || sourceIcon == null) {
                diagnostic("icon", "icon_failed", preview.target(), 0, 0, null, null);
                return;
            }
            Drawable drawable = preview.icon() == null ? null
                    : new BitmapDrawable(view.getResources(), preview.icon());
            if (drawable == null) {
                try { drawable = view.getContext().getPackageManager().getApplicationIcon(preview.target()); }
                catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
                    diagnostic("icon", "icon_failed", preview.target(), 0, 0, ignored.getClass(), null);
                }
            }
            if (drawable != null) {
                boundIcons.put(sourceIcon, drawable);
                boundTargets.put(sourceIcon, preview.target());
                diagnostic("icon", "icon_requested", preview.target(), 0, 0, sourceIcon.getClass(), null);
                sourceIcon.getClass().getMethod("setIcon", Drawable.class).invoke(sourceIcon, drawable);
            } else {
                diagnostic("icon", "icon_failed", preview.target(), 0, 0, null, null);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            diagnostic("icon", "icon_failed", preview.target(), 0, 0, ignored.getClass(), null);
        } finally {
            performance("apply_card", startedNanos, "success");
        }
    }

    static Field findField(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                Field field = current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }

    private static Field stringField(Class<?> type, String name) throws NoSuchFieldException {
        Field field = findField(type, name);
        if (field.getType() != String.class) throw new NoSuchFieldException("Unexpected model field");
        return field;
    }

    private static Object value(Object object, String field) {
        if (object == null) return null;
        try { return findField(object.getClass(), field).get(object); }
        catch (ReflectiveOperationException ignored) { return null; }
    }

    private static String read(Field field, Object object) {
        try { return (String) field.get(object); }
        catch (IllegalAccessException | IllegalArgumentException ignored) { return null; }
    }

    private record Preview(String target, String label, Bitmap icon, boolean browserFallback) { }
    private record CachedPreview(long at, Preview preview) {
        boolean fresh(long now) { return now >= at && now - at < PREVIEW_TTL_NANOS; }
    }
}
