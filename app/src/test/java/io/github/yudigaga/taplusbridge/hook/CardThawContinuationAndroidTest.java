package io.github.yudigaga.taplusbridge.hook;

import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class CardThawContinuationAndroidTest {
    private static final String FIREFOX = "org.mozilla.firefox";

    @Test public void resumedBrowserOpensTheSelectedUrlOnlyOnce() {
        CardThawContinuation continuation = new CardThawContinuation(plan());
        Bundle restored = reply("https://example.org/card", FIREFOX);
        Intent target = continuation.consume(1, restored);
        assertEquals(FIREFOX, target.getComponent().getPackageName());
        assertEquals("https://example.org/card", target.getDataString());
        assertNull(continuation.consume(1, restored));
    }

    @Test public void failOrUncertainReplyNeverAllowsLateSuccess() {
        for (int code : new int[]{0, 2}) {
            CardThawContinuation continuation = new CardThawContinuation(plan());
            assertNull(continuation.consume(code, null));
            assertNull(continuation.consume(1, reply("https://example.org/card", FIREFOX)));
        }
    }

    @Test public void redirectToAnotherPackageOrUrlCannotOpen() {
        assertNull(new CardThawContinuation(plan()).consume(1, reply("https://example.org/card", "org.mozilla.fennec")));
        assertNull(new CardThawContinuation(plan()).consume(1, reply("https://example.org/another", FIREFOX)));
    }

    @Test public void changedExplicitComponentCannotOpen() {
        Intent explicit = plan().setComponent(new ComponentName(FIREFOX, FIREFOX + ".Original"));
        assertNull(new CardThawContinuation(explicit).consume(1, reply("https://example.org/card", FIREFOX)));
    }

    private static Intent plan() {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org/card")).setPackage(FIREFOX);
    }

    private static Bundle reply(String uri, String target) {
        Bundle result = new Bundle();
        result.putParcelable("target", new Intent(Intent.ACTION_VIEW, Uri.parse(uri))
                .setPackage(target).setComponent(new ComponentName(target, target + ".Main")));
        return result;
    }
}
