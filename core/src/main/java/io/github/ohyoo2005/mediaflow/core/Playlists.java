package io.github.ohyoo2005.mediaflow.core;

import java.util.List;
import java.util.function.Function;

public final class Playlists {

    private Playlists() {}

    public static String m3u(List<IptvEngine.Stream> streams, String epgUrl, Function<IptvEngine.Stream, String> url) {
        return m3u(streams, epgUrl, url, s -> null);
    }

    public static String m3u(List<IptvEngine.Stream> streams, String epgUrl, Function<IptvEngine.Stream, String> url,
                             Function<IptvEngine.Stream, String> logo) {
        var out = new StringBuilder("#EXTM3U");
        if (epgUrl != null) out.append(" x-tvg-url=\"").append(epgUrl).append('"');
        out.append('\n');
        for (var s : streams) {
            // tvg-id equals the channel id used in the merged guide
            out.append("#EXTINF:-1 tvg-id=\"").append(clean(s.name()))
                    .append("\" tvg-name=\"").append(clean(s.name()));
            String image = logo.apply(s);
            // a URL may contain commas; only what would end the attribute or the line is removed
            if (image != null) out.append("\" tvg-logo=\"").append(image.replaceAll("[\"\\r\\n]", ""));
            out.append("\" group-title=\"").append(clean(s.group())).append("\",")
                    .append(clean(s.name())).append('\n').append(url.apply(s)).append('\n');
        }
        return out.toString();
    }

    public static String txt(List<IptvEngine.Stream> streams, Function<IptvEngine.Stream, String> url) {
        var out = new StringBuilder();
        String group = null;
        for (var s : streams) {
            if (!s.group().equals(group)) {
                group = s.group();
                out.append(clean(group)).append(",#genre#\n");
            }
            out.append(clean(s.name())).append(',').append(url.apply(s)).append('\n');
        }
        return out.toString();
    }

    private static String clean(String value) {
        return value.replaceAll("[\"\\r\\n,]", " ");
    }
}
