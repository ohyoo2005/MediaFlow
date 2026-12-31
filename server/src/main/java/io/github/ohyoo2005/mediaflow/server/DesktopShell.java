package io.github.ohyoo2005.mediaflow.server;

import java.awt.AWTException;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.GradientPaint;
import java.awt.GraphicsEnvironment;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.Toolkit;
import java.awt.TrayIcon;
import java.awt.datatransfer.StringSelection;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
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

    /** The management address carries the token, which can be replaced while running. */
    record Pages(URI player, Supplier<URI> admin) {}

    /** @param first the page to open now, or null when started in the background */
    static void show(ConfigurableApplicationContext context, Pages pages, Supplier<String> token, URI first) {
        if (GraphicsEnvironment.isHeadless()) return;
        var actions = new LinkedHashMap<String, Runnable>();
        actions.put("打开播放器", () -> browse(pages.player()));
        actions.put("打开管理页面", () -> browse(pages.admin().get()));
        actions.put("复制管理令牌", () -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(token.get()), null));
        actions.put("退出 MediaFlow", () -> System.exit(SpringApplication.exit(context)));
        if (!tray(actions)) frame(actions);
        if (first != null) browse(first);
    }

    private static boolean tray(Map<String, Runnable> actions) {
        if (!SystemTray.isSupported()) return false;
        var menu = new PopupMenu();
        actions.forEach((label, action) -> add(menu, label, action));
        var icon = new TrayIcon(logo(), "MediaFlow", menu);
        icon.setImageAutoSize(true);
        icon.addActionListener(e -> actions.values().iterator().next().run());
        try {
            SystemTray.getSystemTray().add(icon);
            return true;
        } catch (AWTException e) {
            return false;
        }
    }

    /** The television mark of the web pages, white on the accent colour so it shows on any tray. */
    private static BufferedImage logo() {
        var image = new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setPaint(new GradientPaint(0, 0, new Color(0x1677ff), 48, 48, new Color(0x0e9fb5)));
        g.fillRoundRect(0, 0, 48, 48, 14, 14);
        g.scale(2, 2);
        g.setColor(Color.WHITE);
        var screen = new Area(new RoundRectangle2D.Double(4, 7.9, 16, 11, 4, 4));
        screen.subtract(new Area(new Rectangle2D.Double(6, 9.9, 12, 7)));
        g.fill(screen);
        g.fill(new Rectangle2D.Double(8, 19.9, 8, 1));
        var antenna = new Path2D.Double();
        double[][] points = {{8, 6.1}, {9.4, 4.7}, {11.5, 6.8}, {14.4, 4}, {15.8, 5.4}, {13.3, 7.9}, {9.8, 7.9}};
        antenna.moveTo(points[0][0], points[0][1]);
        for (var point : points) antenna.lineTo(point[0], point[1]);
        antenna.closePath();
        g.fill(antenna);
        g.dispose();
        return image;
    }

    private static void add(PopupMenu menu, String label, Runnable action) {
        var item = new MenuItem(label);
        item.addActionListener(e -> action.run());
        menu.add(item);
    }

    private static void frame(Map<String, Runnable> actions) {
        SwingUtilities.invokeLater(() -> {
            var frame = new JFrame("MediaFlow 正在运行");
            frame.setLayout(new FlowLayout());
            actions.forEach((label, action) -> {
                var button = new JButton(label);
                button.addActionListener(e -> action.run());
                frame.add(button);
            });
            frame.setIconImage(logo());
            frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
            frame.pack();
            frame.setLocationByPlatform(true);
            frame.setVisible(true);
        });
    }
}
