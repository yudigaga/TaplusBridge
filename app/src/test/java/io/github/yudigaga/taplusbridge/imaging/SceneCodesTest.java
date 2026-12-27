package io.github.yudigaga.taplusbridge.imaging;

import static org.junit.Assert.*;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import java.util.Arrays;
import org.junit.Test;

public final class SceneCodesTest {
    private static final int WIDTH = 1000, HEIGHT = 580;
    private final int[] pixels = new int[WIDTH * HEIGHT];

    public SceneCodesTest() { Arrays.fill(pixels, 0xffffffff); }

    private void place(String text, BarcodeFormat format, int x, int y, int w, int h) throws Exception {
        BitMatrix matrix = new MultiFormatWriter().encode(text, format, w, h);
        for (int row = 0; row < matrix.getHeight(); row++)
            for (int col = 0; col < matrix.getWidth(); col++)
                if (matrix.get(col, row)) pixels[(row + y) * WIDTH + col + x] = 0xff000000;
    }

    @Test public void mixedFormatsUsePixelDistanceToTap() throws Exception {
        place("https://example.org/top", BarcodeFormat.QR_CODE, 30, 20, 240, 240);
        place("https://example.org/right", BarcodeFormat.QR_CODE, 680, 18, 240, 240);
        place("5901234123457", BarcodeFormat.EAN_13, 300, 350, 400, 130);
        var hits = SceneCodes.scan(pixels, WIDTH, HEIGHT, .79f, .23f);
        assertEquals(3, hits.size());
        assertEquals("https://example.org/right", hits.get(0).text());
        assertEquals("网址", hits.get(0).label());
        assertEquals(.8f, hits.get(0).x(), .05f);
        assertEquals(.24f, hits.get(0).y(), .05f);
        var nearest = SceneCodes.scan(pixels, WIDTH, HEIGHT, .50f, .69f).get(0);
        assertEquals("EAN_13", nearest.format());
        assertEquals("5901234123457", nearest.text());
    }

    @Test public void separateBarcodesRemainIndividuallySelectable() throws Exception {
        place("FLOW-0001", BarcodeFormat.CODE_128, 180, 30, 520, 120);
        place("FLOW-0002", BarcodeFormat.CODE_128, 180, 320, 520, 120);
        var hits = SceneCodes.scan(pixels, WIDTH, HEIGHT, .42f, .66f);
        assertEquals(2, hits.size());
        assertEquals("FLOW-0002", hits.get(0).text());
        assertEquals("FLOW-0001", hits.get(1).text());
    }

    @Test public void structuredCodesRetainExactContentForConfirmation() throws Exception {
        String wifi = "WIFI:T:WPA;S:TestWifi;P:synthetic-only;;";
        String contact = "BEGIN:VCARD\nVERSION:3.0\nFN:Test User\nTEL:123456\nEND:VCARD";
        place(wifi, BarcodeFormat.QR_CODE, 20, 15, 300, 300);
        place(contact, BarcodeFormat.QR_CODE, 560, 140, 320, 320);
        var hits = SceneCodes.scan(pixels, WIDTH, HEIGHT, Float.NaN, Float.NaN);
        assertEquals(2, hits.size());
        assertEquals("Wi-Fi", hits.get(0).label());
        assertEquals(wifi, hits.get(0).text());
        assertEquals("联系人", hits.get(1).label());
        assertEquals(contact, hits.get(1).text());
    }

    @Test public void blankPixelsYieldNoGuesses() {
        assertTrue(SceneCodes.scan(pixels, WIDTH, HEIGHT, .5f, .5f).isEmpty());
    }

    @Test public void narrowBarcodeNearEdgeIsFoundWithoutRepeatedRows() throws Exception {
        place("EDGE-ABC", BarcodeFormat.CODE_128, 360, 8, 410, 44);
        var hits = SceneCodes.scan(pixels, WIDTH, HEIGHT, .45f, .1f);
        assertEquals(1, hits.size());
        assertEquals("EDGE-ABC", hits.get(0).text());
        assertTrue(hits.get(0).y() < .1f);
    }

    @Test public void identicalQrCodesCanStillBeRankedByLocation() throws Exception {
        place("https://example.org/test", BarcodeFormat.QR_CODE, 15, 15, 240, 240);
        place("https://example.org/test", BarcodeFormat.QR_CODE, 660, 15, 240, 240);
        var hits = SceneCodes.scan(pixels, WIDTH, HEIGHT, .76f, .16f);
        assertEquals(2, hits.size());
        assertTrue(hits.get(0).x() > hits.get(1).x());
    }
}
