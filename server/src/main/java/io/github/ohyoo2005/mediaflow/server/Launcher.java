package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AppData;
import io.github.ohyoo2005.mediaflow.core.DataDirectoryLock;
import io.github.ohyoo2005.mediaflow.core.LogCipher;
import io.github.ohyoo2005.mediaflow.core.Desktop;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JOptionPane;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;

/** The double-click start: data in the user's directory, a token made on first use, the browser and a tray icon. */
final class Launcher {

    /** System property that is true while running as a desktop application. */
    static final String ACTIVE = "mediaflow.desktop.active";

    private static final int PORT = 8080;

    private Launcher() {}

    static boolean desktop(String[] args) {
        var console = System.console();
        return Desktop.wanted(System.getProperty("mediaflow.desktop"), GraphicsEnvironment.isHeadless(),
                console != null && console.isTerminal(), args);
    }

    static void run(String[] args) {
        var userHome = Path.of(System.getProperty("user.home"));
        Path home = AppData.directory(System.getProperty("os.name"), System.getenv(), userHome);
        Path data = home.resolve("data");
        Path address = data.resolve("admin-url");
        boolean background = List.of(args).contains("--background");
        try {
            var beside = Desktop.jarDirectory(System.getProperty("java.class.path"));
            // where earlier versions kept it
            var earlier = new ArrayList<Path>();
            beside.ifPresent(jar -> earlier.add(jar.resolve("data")));
            earlier.add(userHome.resolve(".mediaflow").resolve("data"));
            AppData.migrate(earlier, data);
            if (List.of(args).contains("--export-log")) {
                // for when it cannot start: the one way to read the log without the web page
                Files.writeString(data.resolve("mediaflow-export.log"),
                        EncryptedLog.read(data, new LogCipher(data.resolve("log.key")), 5000));
                return;
            }
            try {
                DataDirectoryLock.acquire(data).close();
            } catch (IllegalStateException running) {
                // double-clicked again: show the one that is already running
                if (!background) DesktopShell.browse(URI.create(Files.readString(address).strip()));
                return;
            }
            Desktop.adminToken(data);
            int port = Desktop.port(data, PORT);
            if (port != PORT) System.setProperty("server.port", Integer.toString(port));
            System.setProperty(ACTIVE, "true");
            System.setProperty("mediaflow.data-directory", data.toString());
            var configs = new ArrayList<String>();
            beside.ifPresent(jar -> configs.add(configLocation(jar)));
            configs.add(configLocation(home)); // the later one wins
            System.setProperty("spring.config.additional-location", String.join(",", configs));
            var application = new SpringApplication(MediaFlowApplication.class);
            application.addListeners((ApplicationListener<ApplicationPreparedEvent>) ready -> EncryptedLog.attach(data));
            application.setHeadless(GraphicsEnvironment.isHeadless());
            ConfigurableApplicationContext context = application.run(args);
            String base = "http://localhost:" + context.getEnvironment().getProperty("local.server.port");
            Files.writeString(address, base + "/player/index.html");
            var token = context.getBean(AdminToken.class);
            var pages = new DesktopShell.Pages(URI.create(base + "/player/index.html"
                    + context.getBean(StreamKeys.class).tokenQuery()),
                    () -> URI.create(base + "/admin/index.html#token=" + token.value()));
            boolean setUp = !context.getBean(IptvController.class).empty();
            DesktopShell.show(context, pages, token::value,
                    background ? null : setUp ? pages.player() : pages.admin().get());
        } catch (IOException | RuntimeException e) {
            // there is no console to read: say it on screen
            String message = "MediaFlow 启动失败：" + e.getMessage() + "\n详情：以参数 --export-log 运行后查看 " + data.resolve("mediaflow-export.log");
            if (GraphicsEnvironment.isHeadless()) System.err.println(message);
            else JOptionPane.showMessageDialog(null, message, "MediaFlow", JOptionPane.ERROR_MESSAGE);
            System.exit(1);
        }
    }

    private static String configLocation(Path directory) {
        return "optional:" + directory.resolve("config").resolve("mediaflow.yml").toUri();
    }
}
