package io.github.ohyoo2005.mediaflow.server;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;

class StartupFailureTest {

    @Test
    void f11_invalidCronStopsStartupAndNamesTheSetting() {
        var failure = assertThrows(Exception.class, () -> SpringApplication.run(MediaFlowApplication.class,
                "--server.port=0", "--mediaflow.refresh-cron=every day").close());
        var messages = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) messages.append(t.getMessage()).append('\n');
        assertTrue(messages.toString().contains("mediaflow.refresh-cron"), messages.toString());
    }

    @Test
    void j4_missingTemplateFileStopsStartupAndNamesTheSetting() {
        var failure = assertThrows(Exception.class, () -> SpringApplication.run(MediaFlowApplication.class,
                "--server.port=0", "--mediaflow.data-directory=target/j4",
                "--mediaflow.template-file=no-such-file.txt").close());
        var messages = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) messages.append(t.getMessage()).append('\n');
        assertTrue(messages.toString().contains("mediaflow.template-file"), messages.toString());
    }

    @Test
    void p7_unknownSortKeyStopsStartupAndNamesTheSetting() {
        var failure = assertThrows(Exception.class, () -> SpringApplication.run(MediaFlowApplication.class,
                "--server.port=0", "--mediaflow.data-directory=target/p7", "--mediaflow.sort-by=beauty").close());
        var messages = new StringBuilder();
        for (Throwable t = failure; t != null; t = t.getCause()) messages.append(t.getMessage()).append('\n');
        assertTrue(messages.toString().contains("mediaflow.sort-by"), messages.toString());
    }
}
