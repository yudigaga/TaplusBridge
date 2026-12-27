package io.github.yudigaga.taplusbridge.selection;

import android.graphics.Path;
import android.graphics.Region;
import android.text.Layout;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.URLSpan;
import android.widget.TextView;
import io.github.yudigaga.taplusbridge.recognition.LinkExtractor;
import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import java.util.LinkedHashSet;
import java.util.Set;

final class TextLinkHit {
    private TextLinkHit() { }

    static String selected(TextView text, SourceTouch point) {
        int start = Math.min(text.getSelectionStart(), text.getSelectionEnd());
        int end = Math.max(text.getSelectionStart(), text.getSelectionEnd());
        CharSequence raw = text.getText();
        if (start < 0 || end <= start || end > raw.length() || end - start > 32768) return null;
        if (point != null) {
            String direct = link(text, start, end, point);
            if (direct != null) return direct;
        }
        return link(text, start, end, null);
    }

    static String at(TextView text, SourceTouch point) {
        return link(text, 0, text.length(), point);
    }

    private static String link(TextView text, int start, int end, SourceTouch point) {
        CharSequence raw = text.getText();
        if (raw.length() > LinkExtractor.MAX_INPUT_LENGTH) return null;
        Set<String> urls = new LinkedHashSet<>();
        if (raw instanceof Spanned spans) {
            for (URLSpan span : spans.getSpans(start, end, URLSpan.class)) {
                int first = Math.max(start, spans.getSpanStart(span));
                int last = Math.min(end, spans.getSpanEnd(span));
                if (first < last && (point == null || contains(text, point, first, last))
                        && RouteLink.validHttp(span.getURL())) urls.add(span.getURL());
                if (urls.size() > 1) return null;
            }
        }
        if (point != null && !urls.isEmpty()) return urls.iterator().next();
        for (var token : LinkExtractor.visibleHttp(raw.toString())) {
            if (token.start() >= start && token.end() <= end
                    && (point == null || contains(text, point, token.start(), token.end()))) urls.add(token.url());
            if (urls.size() > 1) return null;
        }
        return urls.isEmpty() ? null : urls.iterator().next();
    }

    private static boolean contains(TextView text, SourceTouch point, int first, int last) {
        Layout layout = text.getLayout();
        if (layout == null || !TextUtils.equals(text.getText(), layout.getText())
                || point.x < text.getTotalPaddingLeft() || point.x >= text.getWidth() - text.getTotalPaddingRight()
                || point.y < text.getTotalPaddingTop() || point.y >= text.getHeight() - text.getTotalPaddingBottom()) return false;
        int x = (int) (point.x - text.getTotalPaddingLeft() + text.getScrollX());
        int y = (int) (point.y - text.getTotalPaddingTop() + text.getScrollY());
        if (y < 0 || y >= layout.getHeight()) return false;
        int line = layout.getLineForVertical(y);
        if (x < layout.getLineLeft(line) || x >= layout.getLineRight(line)) return false;
        int start = Math.max(first, layout.getLineStart(line));
        int end = Math.min(last, layout.getLineVisibleEnd(line));
        if (start >= end) return false;
        int hidden = layout.getEllipsisCount(line);
        if (hidden == 0) return covers(layout, start, end, x, y);
        int from = layout.getLineStart(line) + layout.getEllipsisStart(line);
        return covers(layout, start, Math.min(end, from), x, y)
                || covers(layout, Math.max(start, from + hidden), end, x, y);
    }

    private static boolean covers(Layout layout, int start, int end, int x, int y) {
        if (start >= end) return false;
        // A nearest cursor offset alone also matches line padding and the neighboring span.
        Path selection = new Path();
        layout.getSelectionPath(start, end, selection);
        return new Region().setPath(selection, new Region(x, y, x + 1, y + 1));
    }
}
