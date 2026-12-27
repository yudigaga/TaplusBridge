package io.github.yudigaga.taplusbridge.hook;

import java.util.List;

/** Access is limited to the exact result object inside the verified synchronous callback. */
final class ScopeStructuredEvidence {
    static final String LINK_ONLY_LABEL = "链接";
    private record Pending(Object result, List<String> urls, boolean direct) {}
    private static final ThreadLocal<Pending> pending = new ThreadLocal<>();
    private ScopeStructuredEvidence() {}

    interface Delivery { void run() throws ReflectiveOperationException; }

    static boolean deliver(Object result, String[] urls, Delivery action) throws ReflectiveOperationException {
        return deliver(result, urls, false, action);
    }
    static boolean direct(Object result) {
        Pending current=pending.get();
        return current!=null && current.result==result && current.direct && !current.urls.isEmpty();
    }
    static boolean deliver(Object result, String[] urls, boolean direct, Delivery action) throws ReflectiveOperationException {
        Pending original = pending.get();
        Pending entry = new Pending(result, List.of(urls), direct);
        pending.set(entry);
        try {
            action.run();
            return pending.get() != entry;
        } finally {
            if (original == null) pending.remove(); else pending.set(original);
        }
    }

    static List<String> take(Object result) {
        Pending entry = pending.get();
        if (entry == null || entry.result != result || entry.urls.isEmpty()) return List.of();
        pending.remove();
        return entry.urls;
    }

    static boolean hasLinks(Object result) {
        Pending entry = pending.get();
        return entry != null && entry.result == result && !entry.urls.isEmpty();
    }
}
