package io.github.ohyoo2005.mediaflow.server;

import java.awt.AWTException;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/** The only window of the application: a tray icon, or a small frame where there is no tray. */
final class DesktopShell {

    private DesktopShell() {}

    static void browse(URI uri) {
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(uri);
            }
        } catch (IOException ignored) {
            // the tray menu offers to try again
        }
    }

    static void show(ConfigurableApplicationContext context, URI page, String token) {
        URI signedIn = URI.create(page + "#token=" + token);
        Runnable open = () -> browse(signedIn);
        Runnable copy = () -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(token), null);
        Runnable quit = () -> System.exit(SpringApplication.exit(context));
        if (!tray(open, copy, quit)) frame(open, copy, quit);
        open.run();
    }

    private static boolean tray(Runnable open, Runnable copy, Runnable quit) {
        if (!SystemTray.isSupported()) return false;
        var image = new BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        g.setColor(new Color(0x1677ff));
        g.fillRoundRect(0, 0, 32, 32, 10, 10);
        g.setColor(Color.WHITE);
        g.fillPolygon(new int[] {11, 24, 11}, new int[] {8, 16, 24}, 3);
        g.dispose();
        var menu = new PopupMenu();
        add(menu, "打开管理页面", open);
        add(menu, "复制管理令牌", copy);
        add(menu, "退出 MediaFlow", quit);
        var icon = new TrayIcon(image, "MediaFlow", menu);
        icon.setImageAutoSize(true);
        icon.addActionListener(e -> open.run());
        try {
            SystemTray.getSystemTray().add(icon);
            return true;
        } catch (AWTException e) {
            return false;
        }
    }

    private static void add(PopupMenu menu, String label, Runnable action) {
        var item = new MenuItem(label);
        item.addActionListener(e -> action.run());
        menu.add(item);
    }

    private static void frame(Runnable open, Runnable copy, Runnable quit) {
        SwingUtilities.invokeLater(() -> {
            var frame = new JFrame("MediaFlow 正在运行");
            frame.setLayout(new FlowLayout());
            for (var entry : new Object[][] {{"打开管理页面", open}, {"复制管理令牌", copy}, {"退出", quit}}) {
                var button = new JButton((String) entry[0]);
                button.addActionListener(e -> ((Runnable) entry[1]).run());
                frame.add(button);
            }
            frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            frame.setSize(420, 90);
            frame.setLocationByPlatform(true);
            frame.setVisible(true);
        });
    }
}
