package io.github.ohyoo2005.mediaflow.core;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** FFmpeg shipped inside the application package. */
public final class BundledTools {

    private BundledTools() {}

    /**
     * @param configured the configured command; a plain name means "whatever is available"
     * @param appDirectory the directory of the application jar, or null
     */
    public static String locate(String configured, Path appDirectory) {
        if (appDirectory == null || !List.of("ffmpeg", "ffprobe").contains(configured)) return configured;
        for (String name : List.of(configured, configured + ".exe")) {
            Path bundled = appDirectory.resolve("ffmpeg").resolve(name);
            if (Files.isExecutable(bundled)) return bundled.toString();
        }
        return configured;
    }
}
