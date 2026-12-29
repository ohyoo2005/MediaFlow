package io.github.ohyoo2005.mediaflow.server;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("mediaflow")
public record MediaFlowProperties(
        @DefaultValue("data") Path dataDirectory,
        @DefaultValue("5") @Min(1) @Max(50) int streamsPerChannel,
        @DefaultValue("6") @Min(1) @Max(64) int concurrency,
        @DefaultValue("2") @Min(1) @Max(16) int perHost,
        @DefaultValue("200") @Min(0) double minKilobytesPerSecond,
        @DefaultValue("8s") Duration probeTimeout,
        @DefaultValue("ffmpeg") @NotBlank String ffmpeg,
        @DefaultValue("ffprobe") @NotBlank String ffprobe,
        @DefaultValue("2") @Min(0) @Max(16) int maxRestreams,
        @DefaultValue("-") String refreshCron,
        @DefaultValue("30m") Duration refreshTimeout,
        @DefaultValue("") String publicUrl,
        @DefaultValue("") String adminToken,
        @DefaultValue("") String playlistToken,
        @DefaultValue @Valid List<GrantConfig> grants,
        @DefaultValue List<String> blockedKeywords,
        @DefaultValue @Valid List<SourceConfig> sources,
        @DefaultValue @Valid List<GroupConfig> channels,
        @DefaultValue List<String> epgSources,
        @DefaultValue("") String templateFile,
        @DefaultValue("") String aliasFile) {

    public MediaFlowProperties {
        requireStrong("admin-token", adminToken);
        requireStrong("playlist-token", playlistToken);
        requireFile("template-file", templateFile);
        requireFile("alias-file", aliasFile);
        if (!"-".equals(refreshCron) && !CronExpression.isValidExpression(refreshCron)) {
            throw new IllegalArgumentException("mediaflow.refresh-cron is not a valid cron expression: " + refreshCron);
        }
    }

    private static void requireFile(String name, String location) {
        if (location != null && !location.isEmpty() && !Files.isReadable(Path.of(location))) {
            throw new IllegalArgumentException("mediaflow." + name + " cannot be read: "
                    + Path.of(location).toAbsolutePath());
        }
    }

    private static void requireStrong(String name, String token) {
        if (token != null && !token.isEmpty() && !token.matches("[A-Za-z0-9._~-]{16,}")) {
            throw new IllegalArgumentException(name + " must be at least 16 URL-safe characters");
        }
    }

    public record GrantConfig(@NotBlank String id, @NotBlank String host, String pathPrefix, @NotBlank String basis,
                              LocalDate validUntil, boolean lan) {}

    public record SourceConfig(@NotBlank String id, @NotBlank String location) {}

    public record GroupConfig(@NotBlank String group, @DefaultValue @Valid List<ChannelConfig> items) {}

    public record ChannelConfig(@NotBlank String name, List<String> aliases) {}
}
