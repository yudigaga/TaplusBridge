package io.github.yudigaga.taplusbridge.imaging;

import static org.junit.Assert.*;
import org.junit.Test;

public final class ImageSelectionTest {
    private final ImageSelection region = new ImageSelection(100, 50, 400, 250);

    @Test public void firstSelectionUsesImagePixelsEvenAgainstTheLowerEdge() {
        assertEquals(new ImageSelection(200, 1620, 1000, 2200),
                ImageSelection.initial(1000, 2200, .99f, .98f));
        assertEquals(ImageSelection.full(1000, 2200), ImageSelection.initial(1000, 2200, Float.NaN, .8f));
    }

    @Test public void movingSelectionClampsWithoutChangingSize() {
        assertEquals(new ImageSelection(0, 100, 300, 300), region.move(-300, 200, 500, 300));
        assertEquals(new ImageSelection(200, 0, 500, 200), region.move(600, -400, 500, 300));
    }

    @Test public void resizeAndPinchRespectImageBoundsAndMinimumSize() {
        assertEquals(new ImageSelection(130, 0, 400, 250),
                region.resize(true, true, 130, -10, 500, 300));
        assertEquals(1, region.resize(false, false, 30, 10, 500, 300).width());
        assertEquals(new ImageSelection(175, 100, 325, 200), region.scale(.5f, 500, 300));
        assertEquals(ImageSelection.full(500, 300), region.scale(5f, 500, 300));
    }

    @Test public void tapIsRelativeToSelectionOrIgnoredOutside() {
        assertEquals(.5f, region.localX(.5f, 500), .001f);
        assertEquals(.5f, region.localY(.5f, 300), .001f);
        assertTrue(Float.isNaN(region.localX(.1f, 500)));
        assertTrue(Float.isNaN(region.localY(Float.NaN, 300)));
    }
}
