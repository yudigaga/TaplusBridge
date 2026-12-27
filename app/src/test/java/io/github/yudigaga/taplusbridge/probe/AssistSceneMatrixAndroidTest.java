package io.github.yudigaga.taplusbridge.probe;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.URLSpan;
import io.github.yudigaga.taplusbridge.probe.AssistContentExtractorAndroidTest.Node;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.assertEquals;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, manifest = Config.NONE)
public final class AssistSceneMatrixAndroidTest {
    private enum Scene { FEED, COMMENT, CHAT, NESTED, OVERLAY, HORIZONTAL }
    private enum Hit {
        HREF, SPAN, VISIBLE, CAPTION, INNER_CARD, TOP_LAYER, IMAGE_ALT, LEADING_EDGE, TRANSLATED, DUPLICATE,
        RIGHT_EDGE, BOTTOM_EDGE, GAP, INPUT, PASSWORD, BLOCKED, HIDDEN, SCROLLED_REPLY, BUTTON, EMPTY_OVERLAY
    }

    @Test public void eachPhysicalPointReturnsOnlyItsOwnAddressOrNoAddress() {
        int accepted = 0, refused = 0, borrowed = 0, unexpected = 0;
        StringBuilder failures = new StringBuilder();
        for (Scene scene : Scene.values()) for (boolean inset : new boolean[]{false, true}) for (Hit hit : Hit.values()) {
            String name = scene + "/" + inset + "/" + hit;
            String own = "https://selected.example/" + name + "?id=Ab%2B3&ref=%2F";
            List<String> expected = switch (hit) {
                case HREF, SPAN, VISIBLE, CAPTION, INNER_CARD, TOP_LAYER, IMAGE_ALT, LEADING_EDGE, TRANSLATED, DUPLICATE -> List.of(own);
                default -> List.of();
            };
            List<String> actual = sample(scene, inset, hit, own);
            if (actual.stream().anyMatch(link -> !link.equals(own))) borrowed++;
            if (!expected.equals(actual)) {
                unexpected++;
                failures.append(name).append(" => ").append(actual).append('\n');
            } else if (expected.isEmpty()) refused++;
            else accepted++;
        }
        System.out.println("AssistSceneMatrix sampled=240 accepted=" + accepted + " refused=" + refused
                + " wrong=" + unexpected + " borrowed=" + borrowed);
        assertEquals(failures.toString(), 0, unexpected);
        assertEquals(0, borrowed);
        assertEquals(120, accepted);
        assertEquals(120, refused);
    }

    private static List<String> sample(Scene scene, boolean inset, Hit hit, String own) {
        int left = inset ? 77 : 0, top = inset ? 151 : 0;
        Node root = new Node(0, 0, 480, 820, null);
        Node viewport = new Node(12, 80, 440, 560, null);
        viewport.className = "androidx.recyclerview.widget.RecyclerView";
        viewport.scrollY = switch (scene) {
            case FEED -> 320; case COMMENT -> 66; case CHAT -> 840;
            case NESTED -> 205; case OVERLAY -> 0; case HORIZONTAL -> 18;
        };
        if (scene == Scene.HORIZONTAL) viewport.scrollX = 310;
        if (scene == Scene.OVERLAY) root.children.add(new Node(0, 0, 480, 820, "https://covered.example/body"));
        root.children.add(viewport);
        int rowX = 6 + viewport.scrollX, rowY = 110 + viewport.scrollY;
        viewport.children.add(new Node(rowX, rowY - 97, 420, 96, "https://previous.example/wrong"));
        Node row = new Node(rowX, rowY, 420, 174, null);
        viewport.children.add(row);
        viewport.children.add(new Node(rowX, rowY + 177, 420, 96, "https://next.example/wrong"));
        Node card = row;
        if (scene == Scene.NESTED || scene == Scene.COMMENT) {
            card = new Node(4, 20, 410, 145, null);
            row.children.add(card);
        }
        Node author = new Node(318, 10, 80, 70, "https://author.example/wrong");
        card.children.add(author);
        Node leaf = new Node(12, 10, 280, 40, "caption");
        card.children.add(leaf);
        int x = left + 12 + 6 + (card == row ? 0 : 4) + 12;
        int y = top + 80 + 110 + (card == row ? 0 : 20) + 10;
        int pointX = x + 26, pointY = y + 20;
        leaf.hrefs = List.of(own);
        switch (hit) {
            case HREF -> { }
            case SPAN, DUPLICATE -> {
                SpannableString label = new SpannableString("caption");
                label.setSpan(new URLSpan(own), 0, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                card.children.set(1, new Node(12, 10, 280, 40, label));
                if (hit == Hit.DUPLICATE) card.children.get(1).hrefs = List.of(own);
            }
            case CAPTION -> { leaf.hrefs = List.of(); card.hrefs = List.of(own); }
            case INNER_CARD -> {
                card.hrefs = List.of("https://post.example/wrong");
                Node inner = new Node(4, 0, 300, 80, null);
                inner.hrefs = List.of(own);
                inner.children.add(new Node(8, 10, 280, 40, "nested title"));
                card.children.set(1, inner);
            }
            case VISIBLE -> card.children.set(1, new Node(12, 10, 280, 40, "see " + own));
            case TOP_LAYER -> card.children.add(0, new Node(12, 10, 280, 40, "https://behind.example/wrong"));
            case IMAGE_ALT -> {
                Node image = new Node(12, 10, 280, 40, null);
                image.className = "android.widget.ImageView"; image.description = own;
                card.children.set(1, image);
            }
            case LEADING_EDGE -> { pointX = x; pointY = y; }
            case TRANSLATED -> {
                leaf.shift = new AssistContentExtractor.Translation(0, 49);
                pointY += 49;
            }
            case RIGHT_EDGE -> pointX = x + 280;
            case BOTTOM_EDGE -> pointY = y + 40;
            case GAP -> pointY = top + 80 + 110 + 175;
            case INPUT -> leaf.editable = true;
            case PASSWORD -> leaf.inputType = 0x81;
            case BLOCKED -> card.blocked = true;
            case HIDDEN -> leaf.visible = false;
            case BUTTON -> {
                card.hrefs = List.of("https://post.example/wrong");
                leaf.hrefs = List.of(); leaf.clickable = true;
            }
            case SCROLLED_REPLY -> {
                card.hrefs = List.of("https://post.example/wrong");
                Node replies = new Node(12, 10, 280, 40, null);
                replies.className = "android.widget.ScrollView"; replies.scrollY = 200;
                replies.children.add(new Node(0, 200, 280, 40, "reply without a destination"));
                card.children.set(1, replies);
            }
            case EMPTY_OVERLAY -> {
                card.hrefs = List.of("https://post.example/wrong");
                Node cover = new Node(12, 10, 280, 40, null);
                cover.className = "android.widget.Button"; cover.clickable = true;
                card.children.add(cover);
            }
        }
        return AssistContentExtractor.extract(List.of(new AssistContentExtractor.Window(left, top, 480, 820, root)),
                0, 0, left + 480, top + 820, pointX, pointY).links();
    }
}
