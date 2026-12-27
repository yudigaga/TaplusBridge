package io.github.yudigaga.taplusbridge.recognition;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BatchLinksTest {
    private static final String MAGNET = "magnet:?xt=urn:btih:0123456789abcdef0123456789abcdef01234567";
    private static final String ED2K = "ed2k://|file|test.iso|123456|0123456789abcdef0123456789abcdef|/";
    @Test public void orderAndExactDataAreKeptInAnIndependentImmutableSnapshot() {
        ArrayList<String> supplied = new ArrayList<>(List.of(MAGNET, ED2K, MAGNET));
        List<String> result = BatchLinks.normalize(supplied); supplied.clear();
        assertEquals(List.of(MAGNET, ED2K), result);
        assertThrows(UnsupportedOperationException.class, () -> result.add(MAGNET));
    }
    @Test public void malformedTypesProtocolsAndCountsAreRejectedWithoutPartialResults() {
        for (Object invalid : new Object[]{null, MAGNET, List.of(), List.of(7), List.of("https://example.com/"),
                List.of("magnet:?dn=title-only"), List.of(MAGNET, "file:///private"), java.util.Collections.nCopies(65, MAGNET)})
            assertThrows(String.valueOf(invalid), IllegalArgumentException.class, () -> BatchLinks.normalize(invalid));
        assertEquals(1, BatchLinks.normalize(java.util.Collections.nCopies(64, MAGNET)).size());
    }
    @Test public void aggregatePayloadBoundsDoNotDropTailLinks() {
        String large = MAGNET + "&dn=" + "x".repeat(6000);
        assertEquals(4, BatchLinks.normalize(List.of(large + "1", large + "2", large + "3", large + "4")).size());
        assertThrows(IllegalArgumentException.class,
                () -> BatchLinks.normalize(List.of(large + "1", large + "2", large + "3", large + "4", large + "5")));
    }
    @Test public void partitioningPreservesOrderAndCountsLineBreaksInBothLimits() {
        ArrayList<String> links = new ArrayList<>();
        for (int i = 0; i < 133; i++) links.add(MAGNET + "&dn=Item" + i);
        var batches = BatchLinks.split(links);
        assertEquals(List.of(64, 64, 5), batches.stream().map(List::size).toList());
        assertEquals(links, batches.stream().flatMap(List::stream).toList());
        assertThrows(UnsupportedOperationException.class, () -> batches.get(0).clear());
        assertThrows(IllegalArgumentException.class, () -> BatchLinks.split(List.of(MAGNET, "https://example.org")));
        assertThrows(IllegalArgumentException.class, () -> BatchLinks.split(List.of()));
        String prefix = MAGNET + "&dn=";
        String a = prefix + "a".repeat(8192 - prefix.length());
        String b = prefix + "b".repeat(8192 - prefix.length());
        String c = prefix + "c".repeat(8190 - prefix.length());
        assertEquals(List.of(List.of(a, b, c)), BatchLinks.split(List.of(a, b, c)));
        assertEquals(List.of(List.of(a, b), List.of(c + "x")), BatchLinks.split(List.of(a, b, c + "x")));
        String chinese = prefix + "中".repeat(6000);
        String tail = prefix + "文".repeat(4800);
        tail += "x".repeat(32768 - (chinese + "\n" + tail).getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        assertEquals(List.of(List.of(chinese, tail)), BatchLinks.split(List.of(chinese, tail)));
        String tooLarge = tail + "x";
        assertEquals(List.of(List.of(chinese), List.of(tooLarge)), BatchLinks.split(List.of(chinese, tooLarge)));
        assertThrows(IllegalArgumentException.class, () -> BatchLinks.normalize(List.of(chinese, tooLarge)));
    }
    @Test public void metadataAndHashDuplicatesAreSeparateFromTheOriginalDeliveryData() {
        String v2 = "urn:btmh:1220" + "c".repeat(64);
        var items = DownloadSelection.inspect(List.of(
                MAGNET + "&dn=A%20B%2B.iso&xl=1024",
                MAGNET.toUpperCase(java.util.Locale.ROOT) + "&dn=second&xt=" + v2,
                "magnet:?xt=" + v2 + "&xl=notANumber",
                ED2K, ED2K.replace("test.iso", "different.iso").toUpperCase(java.util.Locale.ROOT)));
        assertTrue(items.labels().get(0).contains("A B+.iso"));
        assertTrue(items.labels().get(0).contains("1 KiB"));
        assertTrue(items.labels().get(3).contains("ed2k"));
        assertTrue(items.labels().get(4).contains("重复"));
        boolean[] all = {true, true, true, true, true};
        assertEquals(2, items.duplicates(all));
        assertArrayEquals(new boolean[]{true, false, true, true, false}, items.withoutDuplicates(all));
        assertArrayEquals(new boolean[]{true, true, true, true, true}, all);
        boolean[] partial = {false, true, true, false, true};
        assertArrayEquals(new boolean[]{false, true, false, false, true}, items.withoutDuplicates(partial));
        assertTrue(items.summary(partial).contains("3 / 5"));
        assertTrue(items.summary(partial).contains("2 条大小未知"));
        var encodings = DownloadSelection.inspect(List.of("magnet:?xt=urn:btih:" + "0".repeat(40),
                "magnet:?xt=urn%3Abtih%3A" + "A".repeat(32)));
        assertEquals(1, encodings.duplicates(new boolean[] {true, true}));
    }
    @Test public void selectionShowsTheActualRemainingBatchBudgets() {
        List<String> files = new ArrayList<>();
        for (int i=0; i<100; i++) files.add("ed2k://|file|中文" + i + ".zip|12|" + String.format("%032x",i) + "|/");
        DownloadSelection shown = DownloadSelection.inspect(files);
        boolean[] checked = new boolean[100];
        java.util.Arrays.fill(checked,true);
        assertTrue(shown.summary(checked).contains("2 批"));
        assertTrue(shown.summary(checked).contains("余 28 条"));
        java.util.Arrays.fill(checked,1,100,false);
        String one = shown.summary(checked);
        assertTrue(one.contains("余 63 条"));
        assertTrue(one.contains((24576 - files.get(0).length()) + " 字符"));
        assertTrue(one.contains((32768 - files.get(0).getBytes(java.nio.charset.StandardCharsets.UTF_8).length) + " 字节"));
    }

    @Test public void onlyVerifiedBulkReceiverIsAdvertised() {
        assertTrue(BatchLinks.supportedTarget("com.ylmf.androidclient"));
        assertFalse(BatchLinks.supportedTarget("com.xunlei.downloadprovider"));
        assertFalse(BatchLinks.supportedTarget(null));
    }
}
