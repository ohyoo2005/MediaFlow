package io.github.ohyoo2005.mediaflow.server;

import java.awt.AWTException;
import java.awt.Color;
import java.awt.Desktop;
import java.awt.FlowLayout;
import java.awt.GraphicsEnvironment;
import java.awt.MouseInfo;
import java.awt.RenderingHints;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.Window;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Area;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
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

    /**
     * @param reset replaces a forgotten password with a new initial one, or null where it cannot be changed
     * @param first the page to open now, or null when started in the background
     */
    static void show(ConfigurableApplicationContext context, Pages pages, Runnable reset, URI first) {
        if (GraphicsEnvironment.isHeadless()) return;
        var actions = new LinkedHashMap<String, Runnable>();
        actions.put("打开播放器", () -> browse(pages.player()));
        actions.put("打开管理页面", () -> browse(pages.admin().get()));
        if (reset != null) actions.put("重置管理密码", () -> confirmReset(reset, pages));
        actions.put("退出 MediaFlow", () -> System.exit(SpringApplication.exit(context)));
        if (!tray(actions)) frame(actions);
        if (first != null) browse(first);
    }

    private static void confirmReset(Runnable reset, Pages pages) {
        int answer = JOptionPane.showConfirmDialog(null, "忘记密码时使用：现有密码立即失效，随后在浏览器中设置新密码。继续？",
                "MediaFlow", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) return;
        try {
            reset.run();
            browse(pages.admin().get());
        } catch (UncheckedIOException e) {
            JOptionPane.showMessageDialog(null, "重置失败：" + e.getCause().getMessage(), "MediaFlow",
                    JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * The native tray menu garbles Chinese on Windows (its text is handed over in the wrong encoding),
     * so the menu is a Swing one, opened from the icon's mouse events.
     */
    private static boolean tray(Map<String, Runnable> actions) {
        if (!SystemTray.isSupported()) return false;
        var icon = new TrayIcon(logo(), "MediaFlow");
        icon.setImageAutoSize(true);
        icon.addActionListener(e -> actions.values().iterator().next().run());
        boolean mac = System.getProperty("os.name").startsWith("Mac");
        var menu = menu(actions);
        icon.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                open(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                open(event);
            }

            private void open(MouseEvent event) {
                // macOS users expect the menu on any click; elsewhere on the context click
                if (event.isPopupTrigger() || mac && event.getID() == MouseEvent.MOUSE_RELEASED) popUp(menu);
            }
        });
        try {
            SystemTray.getSystemTray().add(icon);
            return true;
        } catch (AWTException e) {
            return false;
        }
    }

    static JPopupMenu menu(Map<String, Runnable> actions) {
        var menu = new JPopupMenu();
        actions.forEach((label, action) -> {
            var item = new JMenuItem(label);
            item.addActionListener(e -> action.run());
            menu.add(item);
        });
        return menu;
    }

    /** A popup needs a window to belong to: an invisible one at the pointer, gone when the menu closes. */
    private static void popUp(JPopupMenu menu) {
        var pointer = MouseInfo.getPointerInfo();
        if (pointer == null) return;
        var at = pointer.getLocation();
        var anchor = new JDialog();
        anchor.setUndecorated(true);
        anchor.setType(Window.Type.UTILITY);
        anchor.setAlwaysOnTop(true);
        anchor.setSize(1, 1);
        // the tray is usually at the bottom of the screen: open upwards there
        anchor.setLocation(at.x, Math.max(0, at.y - menu.getPreferredSize().height));
        anchor.addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent event) {
                menu.setVisible(false);
            }
        });
        menu.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent event) {
                // nothing to prepare
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
                menu.removePopupMenuListener(this);
                anchor.dispose();
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent event) {
                anchor.dispose();
            }
        });
        anchor.setVisible(true);
        anchor.toFront();
        menu.show(anchor.getContentPane(), 0, 0);
    }

    /** The television mark of the web pages, ivory on pine green so it shows on any tray. */
    private static BufferedImage logo() {
        var image = new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(new Color(0x1f4d45));
        g.fillRoundRect(0, 0, 48, 48, 14, 14);
        g.scale(2, 2);
        g.setColor(new Color(0xf4eee1));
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
