package io.github.yudigaga.taplusbridge.probe;

import android.app.assist.AssistStructure;
import android.graphics.Matrix;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.text.Spanned;
import android.text.InputType;
import android.text.style.URLSpan;
import android.util.Pair;
import android.view.View;
import android.view.ViewStructure;
import io.github.yudigaga.taplusbridge.selection.SourceTouch;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/** Reads only the structure supplied for the qualified source window and physical touch point. */
public final class AssistContentExtractor {
    static final int MAX_NODES = 512, MAX_DEPTH = 32, MAX_WINDOWS = 8;
    private AssistContentExtractor() { }

    enum EmptyReason {
        WINDOW_UNAVAILABLE("window_unavailable"),
        NO_USABLE_SELECTION("no_usable_selection"),
        PADDING_LINK_SUPPRESSED("padding_link_suppressed");

        final String code;
        EmptyReason(String code) { this.code = code; }
    }

    record Extraction(SystemAssistContent.Result result, EmptyReason emptyReason, ResultReceiver point) {
        Extraction(SystemAssistContent.Result result, EmptyReason emptyReason) { this(result, emptyReason, null); }
        Extraction(SystemAssistContent.Result result) { this(result, null); }
    }

    static Extraction extract(AssistStructure structure, ScopeCaptureWindow.Snapshot target) {
        if (structure == null || target == null || target.display != 0) return empty(EmptyReason.WINDOW_UNAVAILABLE);
        List<Window> windows = new ArrayList<>();
        int count = structure.getWindowNodeCount();
        if (count < 1 || count > MAX_WINDOWS) return empty(EmptyReason.WINDOW_UNAVAILABLE);
        for (int i = 0; i < count; i++) {
            AssistStructure.WindowNode window = structure.getWindowNodeAt(i);
            AssistStructure.ViewNode root = window.getRootViewNode();
            windows.add(new Window(window.getLeft(), window.getTop(), window.getWidth(), window.getHeight(),
                    window.getDisplayId(), root == null ? null : new StructureNode(root)));
        }
        return inspect(windows, target.bounds.left, target.bounds.top, target.bounds.width(), target.bounds.height(),
                target.x, target.y);
    }

    interface Node {
        int left(); int top(); int width(); int height(); int scrollX(); int scrollY();
        boolean visible(); boolean blocked(); int inputType(); String className(); CharSequence text();
        List<String> hrefs(); int children(); Node child(int index);
        default Translation translation() { return Translation.NONE; }
        default boolean assistBlocked() { return blocked(); }
        default boolean editable() { return false; }
        default boolean clickable() { return false; }
        default ResultReceiver point() { return null; }
        default CharSequence description() { return null; }
    }

    record Translation(int x, int y) {
        static final Translation NONE = new Translation(0, 0);
    }
    record Window(int left, int top, int width, int height, int display, Node root) {
        Window(int left, int top, int width, int height, Node root) { this(left, top, width, height, 0, root); }
    }

    static SystemAssistContent.Result extract(List<Window> windows, int left, int top, int width, int height,
                                               float rawX, float rawY) {
        return inspect(windows, left, top, width, height, rawX, rawY).result();
    }

    static Extraction inspect(List<Window> windows, int left, int top, int width, int height, float rawX, float rawY) {
        if (windows == null || windows.size() > MAX_WINDOWS || !Float.isFinite(rawX) || !Float.isFinite(rawY)
                || width <= 0 || height <= 0)
            return empty(EmptyReason.WINDOW_UNAVAILABLE);
        Bounds expected = new Bounds(left, top, (long) left + width, (long) top + height);
        if (!expected.contains(rawX, rawY)) return empty(EmptyReason.WINDOW_UNAVAILABLE);
        Window selected = null;
        Bounds selectedBounds = null;
        for (Window window : windows) {
            if (window == null || window.display != 0 || window.root == null || window.width <= 0
                    || window.height <= 0 || window.width > 16384 || window.height > 16384) continue;
            // Framework window origins exclude the root's own left/top; keep their exact sum.
            Bounds actual = bounds(window.root, window.left, window.top);
            if (actual.area() <= 0 || !expected.contains(actual) || !actual.contains(rawX, rawY)) continue;
            if (selected != null) return empty(EmptyReason.WINDOW_UNAVAILABLE);
            selected = window; selectedBounds = actual;
        }
        if (selected == null) return empty(EmptyReason.WINDOW_UNAVAILABLE);
        Search search = new Search(rawX, rawY, selectedBounds);
        search.visit(selected.root, selected.left, selected.top, selectedBounds, 0, List.of());
        if (search.privateHit) return empty(EmptyReason.NO_USABLE_SELECTION);
        if (search.translatedHit) {
            Extraction link = windows.size() == 1
                    ? search.directTranslatedLink(selected, selectedBounds) : null;
            return link == null ? empty(EmptyReason.NO_USABLE_SELECTION) : link;
        }
        if (search.point != null) return new Extraction(search.best == null
                ? SystemAssistContent.Result.EMPTY : search.best.content, null, search.point);
        if (search.best != null) return new Extraction(search.best.content);
        if (search.container != null) {
            Accumulator contents = new Accumulator();
            Candidate container = search.container;
            search.collect(container.node, container.originX, container.originY, container.bounds, container.depth, contents);
            SystemAssistContent.Result aggregate = contents.result();
            // Descendants alone cannot attribute a link to a touch on their container's padding.
            return aggregate.links().isEmpty() ? new Extraction(aggregate)
                    : empty(EmptyReason.PADDING_LINK_SUPPRESSED);
        }
        return empty(EmptyReason.NO_USABLE_SELECTION);
    }

    private static Extraction empty(EmptyReason reason) {
        return new Extraction(SystemAssistContent.Result.EMPTY, reason);
    }

    private record Bounds(long left, long top, long right, long bottom) {
        boolean contains(float x, float y) { return x >= left && x < right && y >= top && y < bottom; }
        boolean contains(Bounds other) {
            return other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom;
        }
        long area() { return Math.max(0, right - left) * Math.max(0, bottom - top); }
        Bounds clip(Bounds other) {
            return new Bounds(Math.max(left, other.left), Math.max(top, other.top),
                    Math.min(right, other.right), Math.min(bottom, other.bottom));
        }
        Bounds offset(Translation shift) {
            return new Bounds(left + shift.x, top + shift.y, right + shift.x, bottom + shift.y);
        }
    }
    private record Candidate(Node node, Bounds bounds, long originX, long originY,
                             int depth, SystemAssistContent.Result content) { }

    private static final class Search {
        final float x, y;
        final Bounds window;
        int remaining = MAX_NODES;
        int childReads;
        boolean privateHit, translatedHit;
        ResultReceiver point;
        Candidate best, container;
        Search(float x, float y, Bounds window) { this.x = x; this.y = y; this.window = window; }

        boolean visit(Node node, long originX, long originY, Bounds clip, int depth, List<String> enclosingHrefs) {
            if (node == null || depth > MAX_DEPTH || remaining-- <= 0) return false;
            Bounds nominal = bounds(node, originX, originY);
            // A shifted leaf can be under the finger even when its row appears to be empty padding.
            if (depth > 0 && node.visible()) {
                Translation shift = node.translation();
                if (shift != null && !Translation.NONE.equals(shift) && nominal.offset(shift).clip(clip).contains(x, y)) {
                    translatedHit = true;
                    return true;
                }
            }
            Bounds bounds = nominal.clip(clip);
            if (bounds.area() <= 0 || !bounds.contains(x, y) || !node.visible()) return false;
            if (privateNode(node)) { privateHit = true; return true; }
            int children = Math.max(0, Math.min(MAX_NODES, node.children()));
            ResultReceiver offered = node.point();
            if (offered != null) {
                point = offered;
                best = null;
                enclosingHrefs = List.of();
            }
            if (webViewport(node)) {
                // The browser container can describe the whole page. Only its hit test or the hit child is relevant.
                best = null;
                long webX = originX + node.left() - node.scrollX(), webY = originY + node.top() - node.scrollY();
                for (int i = children - 1; i >= 0 && remaining > 0; i--) {
                    childReads++;
                    if (visit(node.child(i), webX, webY, bounds, depth + 1, List.of())) break;
                }
                return true;
            }
            if (depth > 0 && independentTarget(node)) {
                // A nested action or scrolling viewport owns a new hit path, including an empty overlay.
                best = null;
                enclosingHrefs = List.of();
            }
            boolean boundedContent = children == 0 || depth > 0 && bounds.area() <= window.area() / 2;
            List<String> hrefs = node.hrefs();
            if (depth > 0 && boundedContent && hrefs != null && !hrefs.isEmpty())
                enclosingHrefs = new SystemAssistContent.Result("", hrefs).structuredLinks();
            SystemAssistContent.Result content = content(node, enclosingHrefs, depth > 0 && bounds.area() <= window.area() / 2);
            Candidate candidate = new Candidate(node, bounds, originX, originY, depth, content);
            if (boundedContent && (!content.text().isEmpty() || !content.links().isEmpty()) && preferred(candidate, best)) best = candidate;
            long nextX = originX + node.left() - node.scrollX(), nextY = originY + node.top() - node.scrollY();
            for (int i = children - 1; i >= 0 && remaining > 0; i--) {
                childReads++;
                if (visit(node.child(i), nextX, nextY, bounds, depth + 1, enclosingHrefs)) return true;
            }
            // Only a touch on the container itself may collect its children.
            if (depth > 0 && children > 0 && bounds.area() <= window.area() / 2)
                container = candidate;
            return true;
        }

        Extraction directTranslatedLink(Window selected, Bounds clip) {
            // Verify a visual hit within the remaining budget before reading the leaf's own content.
            int budget = Math.min(remaining, MAX_NODES - childReads);
            Node parent = selected.root;
            long originX = selected.left, originY = selected.top;
            if (!Translation.NONE.equals(parent.translation()) || privateNode(parent)) return null;
            for (int depth = 0; depth < MAX_DEPTH; depth++) {
                int children = parent.children();
                if (children < 1 || children > budget) return null;
                budget -= children;
                originX += (long) parent.left() - parent.scrollX();
                originY += (long) parent.top() - parent.scrollY();
                Node hit = null;
                Bounds hitBounds = null;
                Translation hitShift = Translation.NONE;
                for (int index = 0; index < children; index++) {
                    Node child = parent.child(index);
                    if (child == null) return null;
                    if (!child.visible()) continue;
                    Translation shift = child.translation();
                    if (shift == null) return null;
                    Bounds nominal = bounds(child, originX, originY);
                    if (nominal.area() == 0) {
                        if (child.width() == 0 || child.height() == 0) continue;
                        return null;
                    }
                    Bounds visible = nominal.offset(shift).clip(clip);
                    if (!visible.contains(x, y)) continue;
                    // A later independent viewport can cover a full-window background. Within it,
                    // overlapping rows or shifted siblings still have no unambiguous owner.
                    if (hit != null && !(depth == 0 && clip.equals(hitBounds) && Translation.NONE.equals(hitShift)
                            && Translation.NONE.equals(shift) && independentTarget(child) && child.children() > 0
                            && hit.children() == 0 && !privateNode(hit) && !independentTarget(hit) && hit.point() == null))
                        return null;
                    hit = child;
                    hitBounds = visible;
                    hitShift = shift;
                }
                if (hit == null || protectedNode(hit, hit.assistBlocked())) return null;
                if (!Translation.NONE.equals(hitShift)) {
                    if (hit.children() != 0) return null;
                    SystemAssistContent.Result link = webViewport(hit) ? SystemAssistContent.Result.EMPTY
                            : content(hit, List.of(), hitBounds.area() <= window.area() / 2);
                    ResultReceiver callback = hit.point();
                    return link.links().isEmpty() && callback == null ? null : new Extraction(link, null, callback);
                }
                if (hit.blocked()) return null;
                parent = hit;
                clip = hitBounds;
            }
            return null;
        }

        void collect(Node node, long originX, long originY, Bounds clip, int depth, Accumulator out) {
            if (node == null || depth > MAX_DEPTH || remaining-- <= 0 || out.full() || !node.visible()
                    || privateNode(node) || webViewport(node)) return;
            Bounds bounds = bounds(node, originX, originY).clip(clip);
            if (bounds.area() <= 0) return;
            SystemAssistContent.Result value = content(node, List.of(), depth > 0 && bounds.area() <= window.area() / 2);
            if (!value.text().isEmpty() || !value.links().isEmpty()) {
                out.add(value, bounds);
                if (!value.text().isEmpty()) return;
            }
            long nextX = originX + node.left() - node.scrollX(), nextY = originY + node.top() - node.scrollY();
            int count = Math.min(MAX_NODES, Math.max(0, node.children()));
            for (int i = count - 1; i >= 0 && remaining > 0; i--) collect(node.child(i), nextX, nextY, bounds, depth + 1, out);
        }
    }

    private static boolean preferred(Candidate value, Candidate previous) {
        return previous == null || value.depth > previous.depth
                || value.depth == previous.depth && value.bounds.area() < previous.bounds.area();
    }
    private static Bounds bounds(Node node, long originX, long originY) {
        int width = node.width(), height = node.height();
        if (width <= 0 || height <= 0 || width > 16384 || height > 16384) return new Bounds(0, 0, 0, 0);
        long left = originX + node.left(), top = originY + node.top();
        return new Bounds(left, top, left + width, top + height);
    }
    private static boolean privateNode(Node node) {
        return protectedNode(node, node.blocked());
    }
    private static boolean webViewport(Node node) {
        return node.className() != null && node.className().endsWith("WebView");
    }
    private static boolean independentTarget(Node node) {
        String name = node.className();
        return node.clickable() || node.scrollX() != 0 || node.scrollY() != 0 || name != null
                && (name.endsWith("RecyclerView") || name.endsWith("ListView") || name.endsWith("ScrollView")
                || name.endsWith("ViewPager") || name.endsWith("ViewPager2")
                || name.endsWith("CardView") || name.endsWith("Button"));
    }
    private static boolean protectedNode(Node node, boolean blocked) {
        String name = node.className();
        int type = node.inputType(), variation = type & InputType.TYPE_MASK_VARIATION;
        boolean password = (type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
                && (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD || variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                    || variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
                || (type & InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_NUMBER
                    && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        return blocked || node.editable() || password || name != null
                && (name.endsWith("EditText") || name.endsWith("AutoCompleteTextView"));
    }
    private static SystemAssistContent.Result content(Node node, List<String> enclosingHrefs, boolean allowDescription) {
        CharSequence raw = node.text();
        // A leaf may expose only accessibility semantics; parent descriptions can summarize unrelated children.
        if (allowDescription && (raw == null || raw.toString().isBlank()) && node.children() == 0) raw = node.description();
        String text = raw == null ? "" : raw.toString().trim();
        List<String> links = new ArrayList<>();
        if (raw instanceof Spanned spanned) {
            for (URLSpan span : spanned.getSpans(0, spanned.length(), URLSpan.class)) {
                if (links.size() >= SystemAssistContent.MAX_LINKS) break;
                links.add(span.getURL());
            }
        }
        List<String> hrefs = node.hrefs();
        if (hrefs != null) for (String href : hrefs) {
            if (links.size() >= SystemAssistContent.MAX_LINKS) break;
            links.add(href);
        }
        // Keep an explicit containing-card href alongside visible URLs, but never borrow ancestor text or erase it for an empty leaf.
        if (links.isEmpty() && !text.isEmpty()) links.addAll(enclosingHrefs);
        return new SystemAssistContent.Result(text, links);
    }
    private static final class Accumulator {
        record Piece(String text, Bounds bounds) { }
        final List<Piece> text = new ArrayList<>();
        final LinkedHashSet<String> links = new LinkedHashSet<>();
        final LinkedHashSet<String> pieces = new LinkedHashSet<>();
        int length;
        void add(SystemAssistContent.Result value, Bounds bounds) {
            // Reverse child traversal sees the last drawn text first; covered siblings cannot leak.
            for (Piece piece : text) if (piece.bounds.clip(bounds).area() > 0) return;
            if (!value.text().isEmpty() && pieces.add(value.text())) {
                int available = SystemAssistContent.MAX_TEXT - length - (text.isEmpty() ? 0 : 1);
                if (available > 0) {
                    String part = value.text().substring(0, Math.min(available, value.text().length()));
                    text.add(new Piece(part, bounds)); length += part.length() + (text.size() > 1 ? 1 : 0);
                }
            }
            for (String link : value.structuredLinks()) if (links.size() < SystemAssistContent.MAX_LINKS) links.add(link);
        }
        boolean full() { return length >= SystemAssistContent.MAX_TEXT; }
        SystemAssistContent.Result result() {
            text.sort(java.util.Comparator.comparingLong((Piece piece) -> piece.bounds.top).thenComparingLong(piece -> piece.bounds.left));
            return new SystemAssistContent.Result(String.join("\n", text.stream().map(Piece::text)
                    .collect(java.util.stream.Collectors.toList())), new ArrayList<>(links));
        }
    }

    private record StructureNode(AssistStructure.ViewNode view) implements Node {
        public int left() { return view.getLeft(); }
        public int top() { return view.getTop(); }
        public int width() { return view.getWidth(); }
        public int height() { return view.getHeight(); }
        public int scrollX() { return view.getScrollX(); }
        public int scrollY() { return view.getScrollY(); }
        public boolean visible() { return view.getVisibility() == View.VISIBLE && view.getAlpha() > 0; }
        public boolean assistBlocked() { return view.isAssistBlocked(); }
        public boolean blocked() {
            Matrix matrix = view.getTransformation();
            return view.isAssistBlocked() || matrix != null && !matrix.isIdentity();
        }
        public Translation translation() {
            Matrix matrix = view.getTransformation();
            if (matrix == null || matrix.isIdentity()) return Translation.NONE;
            if (view.getChildCount() != 0) return null;
            float[] values = new float[9];
            matrix.getValues(values);
            if (values[Matrix.MSCALE_X] != 1 || values[Matrix.MSCALE_Y] != 1
                    || values[Matrix.MSKEW_X] != 0 || values[Matrix.MSKEW_Y] != 0
                    || values[Matrix.MPERSP_0] != 0 || values[Matrix.MPERSP_1] != 0
                    || values[Matrix.MPERSP_2] != 1) return null;
            float x = values[Matrix.MTRANS_X], y = values[Matrix.MTRANS_Y];
            if (!Float.isFinite(x) || !Float.isFinite(y) || Math.abs(x) > 16384 || Math.abs(y) > 16384
                    || x != (int) x || y != (int) y) return null;
            return new Translation((int) x, (int) y);
        }
        public int inputType() { return view.getInputType(); }
        public boolean clickable() { return view.isClickable() || view.isLongClickable(); }
        public ResultReceiver point() {
            Bundle extras = view.getExtras();
            if (extras == null) return null;
            try {
                Object value = extras.get(SourceTouch.KEY);
                return value instanceof ResultReceiver receiver && value.getClass() == ResultReceiver.class ? receiver : null;
            } catch (RuntimeException invalidExtras) { return null; }
        }
        public String className() { return view.getClassName(); }
        public CharSequence text() { return view.getText(); }
        public CharSequence description() { return view.getContentDescription(); }
        public boolean editable() {
            ViewStructure.HtmlInfo html = view.getHtmlInfo();
            if (html == null) return false;
            String tag = html.getTag();
            if ("input".equalsIgnoreCase(tag) || "textarea".equalsIgnoreCase(tag) || "select".equalsIgnoreCase(tag)) return true;
            List<Pair<String, String>> attributes = html.getAttributes();
            if (attributes != null) for (int i = 0; i < Math.min(64, attributes.size()); i++) {
                Pair<String, String> attribute = attributes.get(i);
                if (attribute != null && "contenteditable".equalsIgnoreCase(attribute.first)
                        && !"false".equalsIgnoreCase(attribute.second)) return true;
            }
            return false;
        }
        public List<String> hrefs() {
            ViewStructure.HtmlInfo html = view.getHtmlInfo();
            if (html == null || html.getAttributes() == null) return List.of();
            List<String> hrefs = new ArrayList<>();
            List<Pair<String, String>> attributes = html.getAttributes();
            for (int i = 0; i < Math.min(64, attributes.size()); i++) {
                Pair<String, String> attribute = attributes.get(i);
                if (attribute != null && "href".equalsIgnoreCase(attribute.first)) hrefs.add(attribute.second);
            }
            return hrefs;
        }
        public int children() { return view.getChildCount(); }
        public Node child(int index) {
            AssistStructure.ViewNode child = view.getChildAt(index);
            return child == null ? null : new StructureNode(child);
        }
    }
}
