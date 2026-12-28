package io.github.yudigaga.taplusbridge.hook;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.URLSpan;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.yudigaga.taplusbridge.bridge.BridgeContract;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowContentResolver;

import static org.junit.Assert.*;

/** Exercises the Android card's visible caption and icon, including fields inherited by host cards. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class HostRecognitionDisplayAndroidTest {
    private static final String BILI_URL = "https://www.bilibili.com/video/BV1xx411c7mD";
    private static final String BILI_TARGET = "tv.danmaku.bili";
    private Context context;
    private HostRecognitionEnhancer enhancer;
    private PreviewProvider provider;

    @Before public void attachPreviewProvider() throws Exception {
        context = RuntimeEnvironment.getApplication();
        enhancer = new HostRecognitionEnhancer(FakeModel.class);
        provider = Robolectric.buildContentProvider(PreviewProvider.class)
                .create(BridgeContract.AUTHORITY).get();
        ShadowContentResolver.registerProviderInternal(BridgeContract.AUTHORITY, provider);
    }

    @Test public void browserCaptionAndIconAreReplacedWithActualTargetApplication() {
        Card card = new Card(context);
        Drawable browserIcon = card.mRecommendIcon.getDrawable();
        enhancer.bindRecommendation(card, model(BILI_URL), "com.example.reader");

        assertEquals("在哔哩哔哩打开", card.mRecommendTitle.getText().toString());
        assertEquals("哔哩哔哩", card.mRecommendAbstract.getText().toString());
        assertEquals(View.VISIBLE, card.mRecommendAbstract.getVisibility());
        Drawable actual = card.mRecommendIcon.getDrawable();
        assertNotSame(browserIcon, actual);
        assertTrue(actual instanceof BitmapDrawable);
        assertEquals(Color.MAGENTA, ((BitmapDrawable) actual).getBitmap().getPixel(0, 0));
        assertSame(actual, enhancer.iconFor(card.mRecommendIcon));
        assertEquals("com.example.reader", provider.lastSource);
        assertEquals(1, provider.resolveCalls);
    }

    @Test public void clipboardUrlCardShowsSameActualAppInsteadOfBrowserLabel() {
        Card card = new Card(context);
        enhancer.bindNer(card, new FakeEntity("URL", BILI_URL), "com.example.reader");

        assertEquals("在哔哩哔哩打开", card.mRecommendTitle.getText().toString());
        assertEquals("哔哩哔哩", card.mRecommendAbstract.getText().toString());
        assertTrue(card.mRecommendIcon.getDrawable() instanceof BitmapDrawable);
        assertSame(card.mRecommendIcon.getDrawable(), enhancer.iconFor(card.mRecommendIcon));
        assertNull("Clipboard does not inherit a stale source application", provider.lastSource);
    }

    @Test public void unresolvedRecommendationPreservesStockBrowserPresentation() {
        Card card = new Card(context);
        Drawable stockIcon = card.mRecommendIcon.getDrawable();
        enhancer.bindRecommendation(card, model("https://unknown.example.org/article"), null);
        assertStockCard(card, stockIcon);
        assertNull(enhancer.iconFor(card.mRecommendIcon));
        assertEquals(1, provider.resolveCalls);
    }

    @Test public void nonViewNativeIntentDoesNotRewriteCaptionEvenWhenUrlMatches() {
        Card card = new Card(context);
        Drawable stockIcon = card.mRecommendIcon.getDrawable();
        FakeModel info = model(BILI_URL);
        info.intent = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, BILI_URL).toUri(0);
        enhancer.bindRecommendation(card, info, null);
        assertStockCard(card, stockIcon);
        assertEquals(0, provider.resolveCalls);
    }

    @Test public void translationAndNonUrlEntitiesKeepHostPresentation() {
        Card card = new Card(context);
        Drawable stockIcon = card.mRecommendIcon.getDrawable();
        FakeModel translation = model(BILI_URL);
        translation.cat = "EN_2_CH_PARA";
        enhancer.bindRecommendation(card, translation, null);
        assertStockCard(card, stockIcon);
        enhancer.bindNer(card, new FakeEntity("PHONE", "13800138000"), null);
        assertStockCard(card, stockIcon);
        assertEquals(0, provider.resolveCalls);
    }

    @Test public void configuredTranslationCardUsesActualTargetAndProtectsItsIconFromLateStockWrites() {
        provider.translation = true;
        Card card = new Card(context);
        FakeModel translation = model(null); translation.cat = "EN_2_CH_PARA";
        enhancer.bindRecommendation(card, translation, null);
        assertEquals("使用翻译应用翻译", card.mRecommendTitle.getText().toString());
        assertEquals("翻译应用", card.mRecommendAbstract.getText().toString());
        assertSame(card.mRecommendIcon.getDrawable(), enhancer.iconFor(card.mRecommendIcon));
        assertTrue(card.mRecommendIcon.getDrawable() instanceof BitmapDrawable);
        assertEquals(java.util.Set.of("kind"), provider.lastActionRequest.keySet());
        assertEquals("translate", provider.lastActionRequest.getString("kind"));
        assertEquals(0, provider.resolveCalls);
        enhancer.beforeBind(card);
        assertNull(enhancer.iconFor(card.mRecommendIcon));
    }

    @Test public void aiTranslationCardCanDisplayModuleIconAndNativeRebindDropsOverride() {
        provider.translation = true; provider.translationTarget = BridgeContract.APP_PACKAGE;
        Card card = new Card(context);
        FakeModel translation = model(null); translation.cat = "TRANSLATION";
        enhancer.bindRecommendation(card, translation, null);
        assertNotNull(enhancer.iconFor(card.mRecommendIcon));
        provider.translation = false; card.resetToBrowser();
        Drawable original = card.mRecommendIcon.getDrawable();
        enhancer.bindRecommendation(card, translation, null);
        assertStockCard(card, original); assertNull(enhancer.iconFor(card.mRecommendIcon));
    }

    @Test public void excludedSourceKeepsNativeTranslationCardWhenTheRealTranslationActionIsDenied() {
        int hostUid = android.os.Process.myUid() + 1;
        var pm = (org.robolectric.shadows.ShadowPackageManager) org.robolectric.shadow.api.Shadow.extract(context.getPackageManager());
        android.content.pm.PackageInfo host = new android.content.pm.PackageInfo();
        host.packageName = BridgeContract.HOST_PACKAGE; host.versionName = "5.1.5"; host.versionCode = 50015;
        host.applicationInfo = new android.content.pm.ApplicationInfo();
        host.applicationInfo.packageName = host.packageName; host.applicationInfo.uid = hostUid;
        host.applicationInfo.enabled = true; host.applicationInfo.flags = android.content.pm.ApplicationInfo.FLAG_INSTALLED;
        pm.installPackage(host); pm.setPackagesForUid(hostUid, host.packageName);
        android.content.pm.PackageInfo app = new android.content.pm.PackageInfo();
        app.packageName = "com.example.translate"; app.applicationInfo = new android.content.pm.ApplicationInfo();
        app.applicationInfo.packageName = app.packageName; app.applicationInfo.enabled = true;
        app.applicationInfo.flags = android.content.pm.ApplicationInfo.FLAG_INSTALLED; pm.installPackage(app);
        pm.setApplicationIcon(app.packageName, new ColorDrawable(Color.MAGENTA));
        android.content.pm.ResolveInfo handler = new android.content.pm.ResolveInfo(); handler.isDefault = true;
        handler.activityInfo = new android.content.pm.ActivityInfo(); handler.activityInfo.packageName = app.packageName;
        handler.activityInfo.name = app.packageName + ".Entry"; handler.activityInfo.applicationInfo = app.applicationInfo;
        handler.activityInfo.enabled = true; handler.activityInfo.exported = true;
        pm.addResolveInfoForIntent(new Intent(Intent.ACTION_SEND).setType("text/plain"), handler);
        new io.github.yudigaga.taplusbridge.translation.TranslationStore(context).save(
                new io.github.yudigaga.taplusbridge.translation.TranslationSettings(
                        io.github.yudigaga.taplusbridge.translation.TranslationSettings.Mode.APP,
                        "com.example.translate/com.example.translate.Entry", Intent.ACTION_SEND, "", "", "", "中文", ""));
        assertTrue(new io.github.yudigaga.taplusbridge.config.ConfigStore(context).saveSourceScope(
                io.github.yudigaga.taplusbridge.config.SourceScopePolicy.Mode.WHITELIST,
                java.util.List.of(), java.util.List.of("com.example.allowed")));
        var realProvider = Robolectric.buildContentProvider(io.github.yudigaga.taplusbridge.bridge.BridgeProvider.class)
                .create(BridgeContract.AUTHORITY).get();
        ShadowContentResolver.registerProviderInternal(BridgeContract.AUTHORITY, realProvider);
        org.robolectric.shadows.ShadowBinder.setCallingUid(hostUid);
        try {
            Bundle request = new Bundle(); request.putString("text", "selected words"); request.putString("source", "com.example.denied");
            assertNull(realProvider.call("translation_prepare", null, request).getParcelable("direct"));
            Card card = new Card(context); card.mRecommendTitle.setText("原生翻译");
            Drawable original = card.mRecommendIcon.getDrawable();
            FakeModel translation = model(null); translation.cat = "TRANSLATION";
            enhancer.bindRecommendation(card, translation, "com.example.denied");
            assertEquals("原生翻译", card.mRecommendTitle.getText().toString());
            assertSame(original, card.mRecommendIcon.getDrawable());
            assertNull(enhancer.iconFor(card.mRecommendIcon));
        } finally { org.robolectric.shadows.ShadowBinder.setCallingUid(android.os.Process.myUid()); }
    }

    @Test public void unmatchedBrowserLinksKeepEveryUrlInAnIndividuallyClickableCard() {
        provider.browser = true;
        String first = "https://ordinary.example/first", second = "https://ordinary.example/second";
        enhancer.capturePayload(first + "\n" + second);
        ArrayList<Object> cards = enhancer.merge(context, new ArrayList<>(), null);
        assertEquals("Browser fallback must not enter the rule-only multi-link chooser", 2, cards.size());
        java.util.Set<String> destinations = new java.util.HashSet<>();
        for (Object card : cards) {
            HostRecognitionEnhancer.LinkCard selected = HostRecognitionEnhancer.linkCard(card);
            assertNotNull(selected); assertEquals(1, selected.links().size());
            destinations.add(selected.links().get(0));
            assertEquals(selected.links().get(0), ((FakeModel) card).detailUrl);
        }
        assertEquals(java.util.Set.of(first, second), destinations);
    }

    @Test public void anAssistOnlyTitleCardRetainsItsAuthorizedExactAddress() throws Exception {
        provider.browser = true;
        String url = "https://ordinary.example/record?ref=a%2fb;source";
        Object current = new Object();
        Object other = new Object();
        assertTrue(ScopeStructuredEvidence.deliver(current, new String[]{url}, () -> {
            assertTrue(ScopeStructuredEvidence.take(other).isEmpty());
            enhancer.replaceStructuredPreview(ScopeStructuredEvidence.take(current));
        }));
        assertTrue(enhancer.capturedLinks().isEmpty());
        ArrayList<Object> cards = enhancer.merge(context, new ArrayList<>(), "com.example.reader");
        assertEquals(1, cards.size());
        assertEquals(url, ((FakeModel) cards.get(0)).detailUrl);
        assertEquals(java.util.List.of(url), HostRecognitionEnhancer.linkCard(cards.get(0)).links());
    }

    @Test public void browserSelectionChangesReplaceTheSameCardImmediatelyIncludingAnUnmatchedFirstBind() {
        Card card = new Card(context); FakeModel info = model("https://ordinary.example/article");
        enhancer.bindRecommendation(card, info, null);
        provider.browser = true;
        enhancer.bindRecommendation(card, info, null);
        assertEquals("在浏览器 A打开", card.mRecommendTitle.getText().toString());
        assertEquals(Color.GREEN, ((BitmapDrawable) card.mRecommendIcon.getDrawable()).getBitmap().getPixel(0, 0));
        provider.browserTarget = "com.example.browsersecond";
        enhancer.bindRecommendation(card, info, null);
        assertEquals("在浏览器 B打开", card.mRecommendTitle.getText().toString());
        assertEquals(Color.YELLOW, ((BitmapDrawable) card.mRecommendIcon.getDrawable()).getBitmap().getPixel(0, 0));
        assertSame(card.mRecommendIcon.getDrawable(), enhancer.iconFor(card.mRecommendIcon));
    }

    @Test public void firstBrowserBindsShareBatchIconAndRebindingTheSameModelChecksCurrentChoice() throws Exception {
        provider.browser = true;
        ArrayList<String> urls = new ArrayList<>();
        for (int i = 0; i < 64; i++) urls.add("https://ordinary.example/article/" + i);
        var clipboard = new HostRecognitionEnhancer(FakeModel.class);
        clipboard.captureText(String.join("\n", urls), "clipboard");
        Card card = new Card(context);
        ArrayList<Object> cards = clipboard.mergeClipboard(context, java.util.List.of());
        assertEquals(64, cards.size());
        int resolutions = provider.resolveCalls;
        Bitmap shared = null;
        for (Object model : cards) {
            enhancer.bindRecommendation(card, model, null);
            assertEquals("在浏览器 A打开", card.mRecommendTitle.getText().toString());
            Bitmap icon = ((BitmapDrawable) card.mRecommendIcon.getDrawable()).getBitmap();
            if (shared == null) shared = icon;
            assertSame(shared, icon);
        }
        assertEquals(64, resolutions);
        assertEquals(resolutions, provider.resolveCalls);
        provider.browserTarget = "com.example.browsersecond";
        enhancer.bindRecommendation(card, cards.get(0), null);
        assertEquals("在浏览器 B打开", card.mRecommendTitle.getText().toString());
        assertEquals(Color.YELLOW, ((BitmapDrawable) card.mRecommendIcon.getDrawable()).getBitmap().getPixel(0, 0));
        assertEquals(resolutions + 1, provider.resolveCalls);
        clipboard.clear();
    }

    @Test public void newPolicyDiscardsRuleAndPendingBrowserPreviewsWithoutDiscardingCapturedLinks() {
        provider.browser = true;
        enhancer.previewPolicy("a".repeat(64));
        enhancer.captureText(BILI_URL + "\nhttps://ordinary.example/article");
        var cards = enhancer.merge(context, new ArrayList<>(), "com.example.source");
        assertEquals(2, cards.size());
        assertEquals(2, provider.resolveCalls);
        provider.browserTarget = "com.example.browsersecond";
        enhancer.previewPolicy("b".repeat(64));
        Card card = new Card(context);
        enhancer.bindRecommendation(card, cards.get(0), "com.example.source");
        enhancer.bindRecommendation(card, cards.get(1), "com.example.source");
        assertEquals(4, provider.resolveCalls);
        assertEquals("在浏览器 B打开", card.mRecommendTitle.getText().toString());
        assertEquals(2, enhancer.capturedLinks().size());
    }

    @Test public void beforeBindRemovesIconOverrideBeforeAStockOrRecycledBinding() {
        Card card = new Card(context);
        enhancer.bindRecommendation(card, model(BILI_URL), null);
        assertNotNull(enhancer.iconFor(card.mRecommendIcon));
        enhancer.beforeBind(card);
        assertNull(enhancer.iconFor(card.mRecommendIcon));
        // The host binds its new icon after beforeBind(); no previous override may restore Bili.
        ColorDrawable nextStock = new ColorDrawable(Color.GREEN);
        card.mRecommendIcon.setIcon(nextStock);
        assertSame(nextStock, card.mRecommendIcon.getDrawable());
        assertNull(enhancer.iconFor(card.mRecommendIcon));
    }

    @Test public void unresolvedRebindAlsoDropsOldAsyncIconOverride() {
        Card card = new Card(context);
        enhancer.bindRecommendation(card, model(BILI_URL), null);
        assertNotNull(enhancer.iconFor(card.mRecommendIcon));
        // Reproduce normal host binding before the module's after-bind callback.
        card.resetToBrowser();
        Drawable stockIcon = card.mRecommendIcon.getDrawable();
        enhancer.bindRecommendation(card, model("https://unknown.example.org/article"), null);
        assertStockCard(card, stockIcon);
        assertNull(enhancer.iconFor(card.mRecommendIcon));
    }

    @Test public void urlSpanDestinationSurvivesEvenWhenVisibleTextContainsNoUrl() {
        SpannableString titleOnly = new SpannableString("这是一条分享卡片标题");
        titleOnly.setSpan(new URLSpan(BILI_URL), 0, titleOnly.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        assertFalse(titleOnly.toString().contains("https://"));
        Bundle payload = new Bundle(); payload.putCharSequence("viewContent", titleOnly);
        enhancer.capturePayload(payload);

        assertEquals(Collections.singletonList(BILI_URL), enhancer.capturedLinks());
        ArrayList<Object> merged = enhancer.merge(context, new ArrayList<>(), "com.example.reader");
        assertEquals(1, merged.size());
        FakeModel actual = (FakeModel) merged.get(0);
        assertEquals(BILI_TARGET, actual.packageName);
        assertEquals(BILI_URL, actual.detailUrl);
        assertEquals("在哔哩哔哩打开", actual.title);
        assertTrue(provider.lastLocalRecognition);
    }

    @Test public void foldedViewCanContributeItsFullUnderlyingTextUrl() {
        Bundle payload = new Bundle();
        payload.putString("viewContent", "介绍内容…展开");
        payload.putString("fullText", "介绍内容以及折叠后完整内容：\n" + BILI_URL + "\n原文结束");
        enhancer.capturePayload(payload);

        assertEquals(Collections.singletonList(BILI_URL), enhancer.capturedLinks());
        ArrayList<Object> merged = enhancer.merge(context, new ArrayList<>(), "com.example.reader");
        assertEquals(1, merged.size());
        Card card = new Card(context);
        enhancer.bindRecommendation(card, merged.get(0), "com.example.reader");
        assertEquals("在哔哩哔哩打开", card.mRecommendTitle.getText().toString());
    }

    @Test public void wrappedOcrLinksDoNotLaunchTheTruncatedPrefix() {
        String raw="read https://reader.example/\narticle";
        enhancer.captureText(raw,"ocr");
        assertTrue(enhancer.capturedLinks().isEmpty());
        ArrayList<Object> cards=new ArrayList<>();
        enhancer.appendTools(cards, "com.example.reader", false, true);
        assertEquals(raw,HostRecognitionEnhancer.linkCard(cards.get(0)).evidence().getString("scene_ocr"));
        enhancer.captureText("https://reader.example/","native");
        assertEquals(java.util.List.of("https://reader.example/"),enhancer.capturedLinks());
    }

    @Test public void exactCardAndOcrEvidenceStaySeparateAndClearWithTheCurrentSelection() throws Exception {
        String direct = "https://reader.example/1", page = "https://reader.example/2";
        enhancer.replaceStructuredPreview(List.of(direct),true);
        enhancer.captureText(page,"assist");
        enhancer.captureText(direct,"ocr");
        ArrayList<Object> cards=new ArrayList<>();
        enhancer.appendTools(cards, "com.example.reader", false, true);
        var card=HostRecognitionEnhancer.linkCard(cards.get(0));
        assertEquals(List.of(direct,page),card.links());
        int[] ranks=card.evidence().getIntArray("origins");
        assertEquals("触点链接 · 图片文字",io.github.yudigaga.taplusbridge.recognition.SceneCandidates.describe(ranks[0]));
        enhancer.clear();
        assertNull(HostRecognitionEnhancer.linkCard(cards.get(0)));
        cards.clear();
        enhancer.selectedText("电话 138 0000 0000");
        enhancer.appendTools(cards,"com.example.reader",false, true);
        var phone=HostRecognitionEnhancer.linkCard(cards.get(0));
        assertTrue(phone.links().isEmpty());
        assertEquals("电话 138 0000 0000",phone.evidence().getString("scene_text"));
        assertFalse(phone.evidence().containsKey("scene_ocr"));
    }

    @Test public void switchingOffToolsKeepsDestinationsAndImageSelectionButHidesBothToolCaptions() {
        String source = "com.example.reader";
        enhancer.selectedText("项目地址：查看链接");
        var cards = new ArrayList<Object>();
        enhancer.appendTools(cards, source, false, false);
        assertTrue(cards.isEmpty());
        enhancer.captureProbeUrl(BILI_URL);
        cards = enhancer.merge(context, new ArrayList<>(), source);
        enhancer.appendTools(cards, source, false, true);
        assertEquals(2, cards.size());
        enhancer.appendTools(cards, source, false, false);
        assertEquals(1, cards.size());
        assertEquals("在哔哩哔哩打开", ((FakeModel) cards.get(0)).title);
        assertEquals(List.of(BILI_URL), HostRecognitionEnhancer.batchLinks(cards.get(0)));
        assertEquals(List.of(BILI_URL), enhancer.capturedLinks());

        HostPictureAndroidTest.Pick pick = new HostPictureAndroidTest.Pick();
        pick.image.putParcelable("viewBitmap", Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888));
        enhancer.picture(HostPicture.from(pick, true));
        enhancer.appendTools(cards, source, false, false);
        assertEquals(2, cards.size());
        assertEquals("框选识别", ((FakeModel) cards.get(1)).title);
        assertNotNull(HostRecognitionEnhancer.linkCard(cards.get(1)).picture());
    }

    @Test public void toolsUseOnlyThisPicksAddressesAndExpireWithItsCards() throws Exception {
        String first = "https://a.example/path?utm_source=x", second = "https://b.example/post";
        enhancer.captureText(first + "\n" + second, "native");
        var list = new ArrayList<Object>();
        enhancer.appendTools(list, "com.example.reader", false, true);
        enhancer.appendTools(list, "com.example.reader", false, true);
        assertEquals(1,list.size());
        Object model = list.get(0);
        var tools = HostRecognitionEnhancer.linkCard(model);
        assertTrue(tools.tools());
        assertEquals(List.of(first, second), tools.links());
        assertEquals("com.example.reader", tools.source());
        Card view = new Card(context);
        enhancer.bindRecommendation(view, model, null);
        assertTrue(view.mRecommendTitle.getText().toString().contains("链接工具"));
        enhancer.clear();
        assertNull(HostRecognitionEnhancer.linkCard(model));
        assertTrue(HostRecognitionEnhancer.isOwnedLinkCard(model));
        var empty = new ArrayList<Object>();
        enhancer.appendTools(empty, null, false, true);
        assertTrue(empty.isEmpty());
    }

    @Test public void imageOnlyMetadataNeverBecomesTheLandingPage() {
        Bundle payload = new Bundle();
        payload.putString("imgUrl", BILI_URL);
        payload.putString("thumbnailUrl", "https://images.example.org/card.png");
        payload.putString("iconUrl", "https://images.example.org/icon.png");
        enhancer.capturePayload(payload);
        assertTrue(enhancer.capturedLinks().isEmpty());
        assertTrue(enhancer.merge(context, new ArrayList<>(), null).isEmpty());
        assertEquals(0, provider.resolveCalls);
    }

    @Test public void nativeLauncherCaptionMatchesClickedDouyinTargetWithoutDomainRule() {
        FakeModel info = model("https://no-matching-domain.example/article");
        info.packageName = "com.ss.android.ugc.aweme"; info.intent = "";
        Card card = new Card(context);
        enhancer.bindRecommendation(card, info, "com.example.reader");
        assertEquals("在抖音打开", card.mRecommendTitle.getText().toString());
        assertNotNull(provider.lastCandidate);
        assertEquals(Intent.ACTION_MAIN, provider.lastCandidate.getAction());
        assertEquals("com.ss.android.ugc.aweme", provider.lastCandidate.getPackage());
    }

    private static FakeModel model(String url) {
        FakeModel info = new FakeModel();
        info.title = "在浏览器打开"; info.cat = "URL";
        info.detailUrl = url; info.packageName = "com.mi.globalbrowser";
        return info;
    }

    private static void assertStockCard(Card card, Drawable icon) {
        assertEquals("在浏览器打开", card.mRecommendTitle.getText().toString());
        assertEquals("浏览器", card.mRecommendAbstract.getText().toString());
        assertSame(icon, card.mRecommendIcon.getDrawable());
    }

    public static final class FakeModel {
        private String title;
        private String cat;
        private String detailUrl;
        private String packageName;
        private String intent;
    }

    public static final class FakeEntity {
        private final String type;
        private final String text;
        FakeEntity(String type, String text) { this.type = type; this.text = text; }
        public String getEntityClass() { return type; }
        public String getEntityStr() { return text; }
    }

    public static class CardBase extends LinearLayout {
        final TextView mRecommendTitle;
        final TextView mRecommendAbstract;
        final Icon mRecommendIcon;
        CardBase(Context context) {
            super(context);
            mRecommendTitle = new TextView(context);
            mRecommendAbstract = new TextView(context);
            mRecommendIcon = new Icon(context);
            addView(mRecommendTitle); addView(mRecommendAbstract); addView(mRecommendIcon);
        }
    }

    public static final class Card extends CardBase {
        Card(Context context) { super(context); resetToBrowser(); }
        void resetToBrowser() {
            mRecommendTitle.setText("在浏览器打开");
            mRecommendAbstract.setText("浏览器");
            mRecommendAbstract.setVisibility(View.GONE);
            mRecommendIcon.setIcon(new ColorDrawable(Color.BLUE));
        }
    }

    public static final class Icon extends ImageView {
        Icon(Context context) { super(context); }
        public void setIcon(Drawable icon) { setImageDrawable(icon); }
    }

    public static final class PreviewProvider extends ContentProvider {
        int resolveCalls;
        String lastSource;
        boolean lastLocalRecognition;
        Intent lastCandidate;
        boolean translation;
        String translationTarget = "com.example.translate";
        Bundle lastActionRequest;
        boolean browser;
        String browserTarget = "com.example.browserfirst";
        @Override public boolean onCreate() { return true; }
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("action_target".equals(method)) {
                lastActionRequest = new Bundle(extras);
                Bundle response = new Bundle();
                response.putBoolean("configured", translation); response.putBoolean("available", translation);
                if (translation) {
                    response.putString("target", translationTarget); response.putString("title", "翻译应用");
                    Bitmap icon = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888); icon.eraseColor(Color.GREEN);
                    response.putParcelable("icon", icon);
                }
                return response;
            }
            if ("resolve_batch".equals(method)) {
                Bundle result = new Bundle(), targets = new Bundle();
                ArrayList<Bundle> rows = new ArrayList<>();
                for (String url : extras.getStringArrayList("links")) {
                    Bundle single = new Bundle(extras); single.putString("url",url);
                    Bundle item = call("resolve",null,single);
                    if (item != null) targets.putBundle(item.getString("target"),item);
                    rows.add(item == null ? Bundle.EMPTY : item);
                }
                result.putParcelableArrayList("results",rows); result.putBundle("targets",targets);
                return result;
            }
            if (!"resolve".equals(method) || extras == null) return null;
            resolveCalls++;
            lastSource = extras.getString("source");
            lastLocalRecognition = extras.getBoolean("local_recognition");
            lastCandidate = extras.getParcelable("candidate");
            if (browser && extras.getString("url", "").startsWith("https://ordinary.example/")) {
                boolean first = "com.example.browserfirst".equals(browserTarget);
                Bundle preview = new Bundle(); preview.putString("target", browserTarget);
                preview.putString("title", first ? "浏览器 A" : "浏览器 B");
                preview.putBoolean("browser_fallback", true);
                Bitmap icon = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
                icon.eraseColor(first ? Color.GREEN : Color.YELLOW); preview.putParcelable("icon", icon);
                return preview;
            }
            boolean douyin = lastCandidate != null && Intent.ACTION_MAIN.equals(lastCandidate.getAction())
                    && "com.ss.android.ugc.aweme".equals(lastCandidate.getPackage());
            if (!douyin && !BILI_URL.equals(extras.getString("url"))) return null;
            Bundle preview = new Bundle();
            preview.putString("target", douyin ? "com.ss.android.ugc.aweme" : BILI_TARGET);
            preview.putString("title", douyin ? "抖音" : "哔哩哔哩");
            Bitmap icon = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
            icon.eraseColor(Color.MAGENTA);
            preview.putParcelable("icon", icon);
            return preview;
        }
        @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
    }
}
