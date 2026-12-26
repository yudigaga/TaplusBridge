package io.github.yudigaga.taplusbridge.hook;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import java.util.ArrayList;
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

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,manifest=Config.NONE)
public final class GroupedLinkCardsAndroidTest {
    private Context context;
    private Preview provider;
    @Before public void setup() {
        context=RuntimeEnvironment.getApplication();
        provider=Robolectric.buildContentProvider(Preview.class).create("io.github.yudigaga.taplusbridge.bridge").get();
        ShadowContentResolver.registerProviderInternal("io.github.yudigaga.taplusbridge.bridge", provider);
    }
    @Test public void sixtyFourLinksKeepFirstOccurrenceAndTargetOrderAcrossBoundedRequests() throws Exception {
        HostRecognitionEnhancer enhancer = new HostRecognitionEnhancer(HostRecognitionEnhancerTest.FakeModel.class);
        List<String> all = new ArrayList<>(), first = new ArrayList<>(), second = new ArrayList<>();
        for (int i=0; i<32; i++) {
            first.add("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567&dn=Item" + i);
            second.add("ed2k://|file|Item" + i + ".iso|123|0123456789abcdef0123456789abcdef|/");
            all.add(first.get(i)); all.add(second.get(i));
        }
        enhancer.captureText(String.join("\n",all), "clipboard");
        var cards = enhancer.mergeClipboard(context, List.of());
        assertEquals(2, cards.size());
        assertEquals(first, HostRecognitionEnhancer.batchLinks(cards.get(0)));
        assertEquals(second, HostRecognitionEnhancer.batchLinks(cards.get(1)));
        assertEquals(List.of(16,16,16,16), provider.calls);
        assertEquals(2, provider.presentations);
    }
    @Test public void rebindingAndMergingTheSameRoundReuseRulePreviewsButNotAcrossSources() throws Exception {
        var enhancer = new HostRecognitionEnhancer(HostRecognitionEnhancerTest.FakeModel.class);
        enhancer.captureText("https://reader.example/a https://reader.example/b");
        var card = new HostRecognitionDisplayAndroidTest.Card(context);
        var cards = enhancer.merge(context, new ArrayList<>(), "com.example.one");
        assertEquals(1, cards.size());
        enhancer.bindRecommendation(card, cards.get(0), "com.example.one");
        enhancer.merge(context, new ArrayList<>(), "com.example.one");
        assertEquals(List.of(2), provider.calls);
        enhancer.merge(context, new ArrayList<>(), "com.example.two");
        assertEquals(List.of(2, 2), provider.calls);
    }

    @Test public void longAddressesUseSmallerRequestsWithoutTruncation() throws Exception {
        var enhancer = new HostRecognitionEnhancer(HostRecognitionEnhancerTest.FakeModel.class);
        List<String> links = new ArrayList<>();
        for (int i=0; i<5; i++) links.add("https://reader.example/" + "x".repeat(7000) + i);
        enhancer.replaceStructuredPreview(links);
        var cards = enhancer.merge(context,new ArrayList<>(),"com.example.reader");
        assertEquals(links, HostRecognitionEnhancer.batchLinks(cards.get(0)));
        assertEquals(List.of(2,2,1), provider.calls);
        assertEquals(1,provider.presentations);
    }
    @Test public void probeAddressIsNotReparsedAsPunctuatedProse() throws Exception {
        var enhancer = new HostRecognitionEnhancer(HostRecognitionEnhancerTest.FakeModel.class);
        String link = "https://reader.example/path?a=%2F!;";
        enhancer.captureProbeUrl(link);
        var cards = enhancer.merge(context,new ArrayList<>(),"com.example.reader");
        assertEquals(List.of(link),HostRecognitionEnhancer.batchLinks(cards.get(0)));
        assertTrue(enhancer.isProbeRecommendation(cards.get(0)));
        assertEquals(1,enhancer.previewCount());
        enhancer.clear();
        assertEquals(0,enhancer.previewCount());
    }
    @Test public void severalDownloadLinksForOneTargetBecomeOneCountedSelectionEntry() throws Exception {
        HostRecognitionEnhancer enhancer=new HostRecognitionEnhancer(HostRecognitionEnhancerTest.FakeModel.class);
        enhancer.captureText("magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567\n"
                +"magnet:?xt=urn:btih:1123456789abcdef0123456789abcdef01234567", "clipboard");
        ArrayList<Object> cards=enhancer.merge(context,new ArrayList<>(),null);
        assertEquals(1,cards.size());
        var title=cards.get(0).getClass().getDeclaredField("title");title.setAccessible(true);
        assertTrue(((String)title.get(cards.get(0))).contains("2"));
        var method=HostRecognitionEnhancer.class.getMethod("batchLinks",Object.class);
        assertEquals(enhancer.capturedLinks(),method.invoke(null,cards.get(0)));
        enhancer.clear();assertEquals(List.of(),method.invoke(null,cards.get(0)));
        var owned=HostRecognitionEnhancer.class.getMethod("isOwnedLinkCard",Object.class);
        assertEquals(Boolean.TRUE,owned.invoke(null,cards.get(0)));
    }
    @Test public void largeClipboardBatchIsNotSilentlyReducedToTheFormerEightLinkLimit() throws Exception {
        HostRecognitionEnhancer enhancer=new HostRecognitionEnhancer(HostRecognitionEnhancerTest.FakeModel.class);
        StringBuilder raw=new StringBuilder();
        for(int i=0;i<24;i++)raw.append("magnet:?xt=urn:btih:").append(String.format("%040x",i)).append('\n');
        enhancer.captureText(raw.toString(),"clipboard");
        assertEquals(24,enhancer.capturedLinks().size());
    }
    public static final class Preview extends ContentProvider {
        final List<Integer> calls = new ArrayList<>();
        int presentations;
        public boolean onCreate(){return true;}
        public Bundle call(String method,String arg,Bundle extras){
            if ("resolve_batch".equals(method)) {
                ArrayList<String> urls = extras.getStringArrayList("links");
                calls.add(urls.size());
                Bundle result = new Bundle(), targets = new Bundle();
                ArrayList<Bundle> rows = new ArrayList<>();
                for (String url : urls) {
                    String name = url.startsWith("ed2k:") ? "com.example.ed2k" : "com.ylmf.androidclient";
                    Bundle item = new Bundle(); item.putString("target", name); rows.add(item);
                    if (!targets.containsKey(name) && !extras.getStringArrayList("known_targets").contains(name)) {
                        Bundle display = new Bundle(); display.putString("title", name); targets.putBundle(name,display);
                        presentations++;
                    }
                }
                result.putParcelableArrayList("results",rows); result.putBundle("targets",targets); return result;
            }
            calls.add(1);
            Bundle value=new Bundle();value.putString("target","com.ylmf.androidclient");value.putString("title","115");return value;
        }
        public Cursor query(Uri u,String[] p,String s,String[] a,String o){return null;}
        public String getType(Uri u){return null;}
        public Uri insert(Uri u,ContentValues v){return null;}
        public int delete(Uri u,String s,String[] a){return 0;}
        public int update(Uri u,ContentValues v,String s,String[] a){return 0;}
    }
}
