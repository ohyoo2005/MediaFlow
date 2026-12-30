package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.DataDirectoryLock;
import io.github.ohyoo2005.mediaflow.core.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JOptionPane;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/** The double-click start: data beside the jar, a token made on first use, the browser opened, a tray icon. */
final class Launcher {

    private Launcher() {}

    static boolean desktop(String[] args) {
        var console = System.console();
        return Desktop.wanted(System.getProperty("mediaflow.desktop"), GraphicsEnvironment.isHeadless(),
                console != null && console.isTerminal(), args);
    }

    static void run(String[] args) {
        Path home = Desktop.home(System.getProperty("java.class.path"), Path.of(System.getProperty("user.home")));
        Path data = home.resolve("data");
        Path address = data.resolve("admin-url");
        try {
            try {
                DataDirectoryLock.acquire(data).close();
            } catch (IllegalStateException running) {
                // double-clicked again: show the one that is already running
                DesktopShell.browse(URI.create(Files.readString(address).strip()
                        + "#token=" + Desktop.readToken(data).orElse("")));
                return;
            }
            String token = Desktop.adminToken(data);
            System.setProperty("mediaflow.data-directory", data.toString());
            System.setProperty("logging.file.name", data.resolve("mediaflow.log").toString());
            System.setProperty("spring.config.additional-location",
                    "optional:" + home.resolve("config").resolve("mediaflow.yml").toUri());
            var application = new SpringApplication(MediaFlowApplication.class);
            application.setHeadless(false);
            ConfigurableApplicationContext context = application.run(args);
            String url = "http://localhost:" + context.getEnvironment().getProperty("local.server.port")
                    + "/admin/index.html";
            Files.writeString(address, url);
            DesktopShell.show(context, URI.create(url), token);
        } catch (IOException | RuntimeException e) {
            // there is no console to read: say it on screen
            JOptionPane.showMessageDialog(null, "MediaFlow 启动失败：" + e.getMessage()
                    + "\n详情见 " + data.resolve("mediaflow.log"), "MediaFlow", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }
    }
}
