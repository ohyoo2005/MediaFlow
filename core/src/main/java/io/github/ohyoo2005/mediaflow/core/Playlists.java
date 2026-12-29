package io.github.ohyoo2005.mediaflow.core;

import java.util.List;
import java.util.function.Function;

public final class Playlists {

    private Playlists() {}

    public static String m3u(List<IptvEngine.Stream> streams, String epgUrl, Function<IptvEngine.Stream, String> url) {
        var out = new StringBuilder("#EXTM3U");
        if (epgUrl != null) out.append(" x-tvg-url=\"").append(epgUrl).append('"');
        out.append('\n');
        for (var s : streams) {
            out.append("#EXTINF:-1 tvg-name=\"").append(clean(s.name()))
                    .append("\" group-title=\"").append(clean(s.group())).append("\",")
                    .append(clean(s.name())).append('\n').append(url.apply(s)).append('\n');
        }
        return out.toString();
    }

    public static String m3u(List<IptvEngine.Stream> streams, String epgUrl, Function<IptvEngine.Stream, String> url,
                             Function<IptvEngine.Stream, String> logo) {
        return m3u(streams, epgUrl, url);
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
