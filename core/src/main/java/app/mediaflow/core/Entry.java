package app.mediaflow.core;

/** A candidate stream found in a source. */
public record Entry(String name, String url, String sourceId, String logo) {
    public Entry(String name, String url, String sourceId) {
        this(name, url, sourceId, "");
    }
}
