package io.github.ohyoo2005.mediaflow.server;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.PatternLayout;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.encoder.EncoderBase;
import ch.qos.logback.core.rolling.RollingFileAppender;
import ch.qos.logback.core.rolling.SizeAndTimeBasedRollingPolicy;
import ch.qos.logback.core.util.FileSize;
import io.github.ohyoo2005.mediaflow.core.LogCipher;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.slf4j.LoggerFactory;

/**
 * The log file of a desktop installation: every line sealed, secrets removed first, and never more than
 * a fixed amount of disk. There is no plain copy.
 */
final class EncryptedLog {

    static final String FILE = "mediaflow.log";
    private static final String PATTERN = "%d{yyyy-MM-dd'T'HH:mm:ss.SSSXXX} %-5level %logger{36} - %msg%n%ex{12}";

    private EncryptedLog() {}

    static void attach(Path data) {
        LogCipher cipher;
        try {
            cipher = new LogCipher(data.resolve("log.key"));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot create the log key", e);
        }
        var context = (LoggerContext) LoggerFactory.getILoggerFactory();
        var layout = new PatternLayout();
        layout.setContext(context);
        layout.setPattern(PATTERN);
        layout.start();
        var encoder = new Sealing(layout, cipher);
        encoder.setContext(context);
        encoder.start();

        var appender = new RollingFileAppender<ILoggingEvent>();
        appender.setContext(context);
        appender.setName("ENCRYPTED");
        appender.setFile(data.resolve(FILE).toString());
        appender.setEncoder(encoder);
        var rolling = new SizeAndTimeBasedRollingPolicy<ILoggingEvent>();
        rolling.setContext(context);
        rolling.setParent(appender);
        rolling.setFileNamePattern(data.resolve(FILE) + ".%d{yyyy-MM-dd}.%i");
        rolling.setMaxFileSize(FileSize.valueOf("5MB"));
        rolling.setMaxHistory(14);
        rolling.setTotalSizeCap(FileSize.valueOf("40MB"));
        rolling.start();
        appender.setRollingPolicy(rolling);
        appender.start();
        Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
        root.addAppender(appender);
    }

    /** The last lines of the current file, decrypted. */
    static String read(Path data, LogCipher cipher, int limit) throws IOException {
        Path file = data.resolve(FILE);
        if (!Files.isRegularFile(file)) return "";
        var lines = new ArrayList<String>();
        // damaged bytes must not hide the lines that are whole
        for (String stored : new String(Files.readAllBytes(file), StandardCharsets.UTF_8).split("\\R")) {
            cipher.open(stored).ifPresent(lines::add);
        }
        return String.join("\n", lines.subList(Math.max(0, lines.size() - limit), lines.size()));
    }

    private static final class Sealing extends EncoderBase<ILoggingEvent> {

        private final PatternLayout layout;
        private final LogCipher cipher;

        Sealing(PatternLayout layout, LogCipher cipher) {
            this.layout = layout;
            this.cipher = cipher;
        }

        @Override
        public byte[] headerBytes() {
            return new byte[0];
        }

        @Override
        public byte[] encode(ILoggingEvent event) {
            return (cipher.seal(LogCipher.redact(layout.doLayout(event).stripTrailing())) + "\n")
                    .getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public byte[] footerBytes() {
            return new byte[0];
        }
    }
}
