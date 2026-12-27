package io.github.yudigaga.taplusbridge.links;

import io.github.yudigaga.taplusbridge.recognition.RouteLink;
import java.io.IOException;
import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;
import javax.net.ssl.HttpsURLConnection;

/** Contact only named shortening services, never the final destination. */
public final class ShortLinks {
    private static final Set<String> HOSTS = Set.of("b23.tv", "v.douyin.com", "xhslink.com", "t.cn", "u.jd.com");
    private ShortLinks() {}

    public static boolean supports(String url) {
        if (!RouteLink.validHttp(url)) return false;
        URI uri = URI.create(url);
        return "https".equalsIgnoreCase(uri.getScheme()) && uri.getPort() == -1
                && HOSTS.contains(uri.getHost().toLowerCase(Locale.ROOT));
    }

    public static String expand(String url, Predicate<String> permitted) throws IOException {
        return resolve(url, address -> {
            if (!permitted.test(address)) throw new IOException("protected_link");
            HttpsURLConnection connection = (HttpsURLConnection) URI.create(address).toURL().openConnection();
            try {
                connection.setRequestMethod("HEAD");
                connection.setConnectTimeout(3500);
                connection.setReadTimeout(3500);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                int status = connection.getResponseCode();
                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308)
                    throw new IOException("no_redirect");
                return connection.getHeaderField("Location");
            } finally { connection.disconnect(); }
        });
    }

    interface Hop { String next(String url) throws IOException; }
    static String resolve(String link, Hop hop) throws IOException {
        var seen = new HashSet<String>();
        for (int i = 0; i < 3 && supports(link) && seen.add(link); i++) {
            String next = hop.next(link);
            if (next == null || next.isBlank() || next.length() > RouteLink.MAX_LENGTH) break;
            try { link = URI.create(link).resolve(next).toString(); }
            catch (IllegalArgumentException invalid) { throw new IOException("invalid_redirect", invalid); }
            if (!RouteLink.validHttp(link) || !"https".equalsIgnoreCase(URI.create(link).getScheme())) break;
            if (!supports(link)) return link;
        }
        throw new IOException("unresolved_short_link");
    }
}
