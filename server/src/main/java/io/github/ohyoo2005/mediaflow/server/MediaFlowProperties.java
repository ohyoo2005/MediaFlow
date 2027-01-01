package io.github.ohyoo2005.mediaflow.server;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import io.github.ohyoo2005.mediaflow.core.Restreamer;
import io.github.ohyoo2005.mediaflow.core.Selection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("mediaflow")
public record MediaFlowProperties(
        @DefaultValue("data") Path dataDirectory,
        @DefaultValue("5") @Min(1) @Max(50) int streamsPerChannel,
        @DefaultValue("16") @Min(1) @Max(64) int concurrency,
        @DefaultValue("2") @Min(1) @Max(16) int perHost,
        @DefaultValue("200") @Min(0) double minKilobytesPerSecond,
        @DefaultValue("8s") Duration probeTimeout,
        @DefaultValue("ffmpeg") @NotBlank String ffmpeg,
        @DefaultValue("ffprobe") @NotBlank String ffprobe,
        @DefaultValue("2") @Min(0) @Max(16) int maxRestreams,
        @DefaultValue("-") String refreshCron,
        @DefaultValue("2h") Duration refreshTimeout,
        @DefaultValue("") String publicUrl,
        @DefaultValue("") String adminToken,
        @DefaultValue("") String playlistToken,
        @DefaultValue @Valid List<GrantConfig> grants,
        @DefaultValue List<String> blockedKeywords,
        @DefaultValue @Valid List<SourceConfig> sources,
        @DefaultValue @Valid List<GroupConfig> channels,
        @DefaultValue List<String> epgSources,
        @DefaultValue("") String templateFile,
        @DefaultValue("") String aliasFile,
        @DefaultValue({"success", "resolution", "speed"}) List<String> sortBy,
        Map<Integer, Double> minSpeedByHeight,
        @DefaultValue("0") int minHeight,
        @DefaultValue("0") int maxHeight,
        @DefaultValue List<String> excludedCodecs,
        @DefaultValue List<String> pinned,
        @DefaultValue("full") Selection.Mode testMode,
        @DefaultValue("") String logoDirectory,
        @DefaultValue("") String logoUrlTemplate,
        @DefaultValue("PT0S") Duration epgTimeShift,
        @DefaultValue("true") boolean requireHttps,
        @DefaultValue("copy") Restreamer.Video restreamVideo,
        @DefaultValue("0") @Min(0) @Max(4320) int restreamMaxHeight,
        @DefaultValue("") String tlsCertificate,
        @DefaultValue("8443") @Min(1) @Max(65535) int httpsPort,
        @DefaultValue("80") @Min(1) @Max(65535) int challengePort,
        @DefaultValue("acme://letsencrypt.org") @NotBlank String acmeDirectory,
        @DefaultValue("60s") Duration dnsPropagation,
        @DefaultValue("true") boolean redirectHttp,
        @DefaultValue("false") boolean relaxSpeed,
        @DefaultValue("false") boolean showUpdateTime,
        @DefaultValue("true") boolean sourceGuides,
        @DefaultValue("false") boolean generateAdminToken) {

    public MediaFlowProperties {
        requireStrong("admin-token", adminToken);
        requireStrong("playlist-token", playlistToken);
        requireFile("template-file", templateFile);
        requireFile("alias-file", aliasFile);
        requireFile("tls-certificate", tlsCertificate.replaceFirst("^file:", ""));
        if (!logoDirectory.isEmpty() && !Files.isDirectory(Path.of(logoDirectory))) {
            throw new IllegalArgumentException("mediaflow.logo-directory is not a directory: " + logoDirectory);
        }
        if (!logoUrlTemplate.isEmpty() && !logoUrlTemplate.matches("(?i)https?://[^\\s\"]*\\{name}[^\\s\"]*")) {
            throw new IllegalArgumentException("mediaflow.logo-url-template must be an http(s) URL containing {name}");
        }
        if (epgTimeShift.abs().compareTo(Duration.ofHours(24)) > 0) {
            throw new IllegalArgumentException("mediaflow.epg-time-shift must be within 24 hours");
        }
        new Selection(sortBy, minSpeedByHeight == null ? Map.of() : minSpeedByHeight, minHeight, maxHeight,
                Set.copyOf(excludedCodecs), pinned, testMode);
        for (var source : sources) {
            if (source.userAgent() != null && !source.userAgent().matches("[ -~]{0,200}")) {
                throw new IllegalArgumentException("mediaflow.sources user-agent must be printable ASCII: " + source.id());
            }
        }
        if (!"-".equals(refreshCron) && !CronExpression.isValidExpression(refreshCron)) {
            throw new IllegalArgumentException("mediaflow.refresh-cron is not a valid cron expression: " + refreshCron);
        }
    }

    Selection selection() {
        return new Selection(sortBy, minSpeedByHeight == null ? Map.of() : minSpeedByHeight, minHeight, maxHeight,
                Set.copyOf(excludedCodecs), pinned, testMode);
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

    public record SourceConfig(@NotBlank String id, @NotBlank String location, @DefaultValue("") String userAgent) {}

    public record GroupConfig(@NotBlank String group, @DefaultValue @Valid List<ChannelConfig> items) {}

    public record ChannelConfig(@NotBlank String name, List<String> aliases) {}
}
