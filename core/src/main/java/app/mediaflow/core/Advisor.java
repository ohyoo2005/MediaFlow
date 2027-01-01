package app.mediaflow.core;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** What the owner should look at, in their words; empty means there is nothing to do. */
public final class Advisor {

    private static final long LOW_DISK = 500L << 20;
    private static final int GRANT_NOTICE_DAYS = 14;

    public record Notice(String level, String code, String text) {}

    /**
     * @param lastRefresh null before the first one finished
     * @param certificate the certificate state, null without HTTPS
     * @param previousAddress null unless the LAN address changed recently
     */
    public record Facts(LocalDate today, Instant now, int sources, List<LocalDate> grantsValidUntil,
                        boolean initialPassword, int streams, Instant lastRefresh, Duration refreshEvery,
                        List<String> failingSources, long freeBytes, boolean mediaTools, String certificate,
                        List<String> expiringDevices, boolean devicesDamaged, String previousAddress) {}

    private Advisor() {}

    public static List<Notice> review(Facts facts) {
        var notices = new ArrayList<Notice>();
        if (facts.initialPassword()) add(notices, "bad", "password", "还在使用初始密码，请设置自己的密码。");
        playback(facts, notices);
        grants(facts, notices);
        machine(facts, notices);
        devices(facts, notices);
        return List.copyOf(notices);
    }

    private static void playback(Facts facts, List<Notice> notices) {
        if (facts.sources() == 0) {
            add(notices, "warn", "setup", "还没有信号源，请在“来源”里导入列表。");
            return;
        }
        if (facts.streams() == 0) {
            add(notices, "bad", "streams", "目前没有可播放的频道，请检查授权和来源。");
        }
        if (facts.lastRefresh() != null && Duration.between(facts.lastRefresh(), facts.now())
                .compareTo(facts.refreshEvery().multipliedBy(2).plusHours(1)) > 0) {
            add(notices, "warn", "stale", "信号源很久没有更新成功，请检查网络后点“立即刷新”。");
        }
    }

    private static void grants(Facts facts, List<Notice> notices) {
        var dates = facts.grantsValidUntil();
        if (dates.stream().anyMatch(d -> d.isBefore(facts.today()))) {
            add(notices, "bad", "grant-expired", "有授权已过期，对应频道已停止提供。");
        }
        if (dates.stream().anyMatch(d -> !d.isBefore(facts.today())
                && !d.isAfter(facts.today().plusDays(GRANT_NOTICE_DAYS)))) {
            add(notices, "warn", "grant-expiring", "有授权将在两周内到期。");
        }
    }

    private static void machine(Facts facts, List<Notice> notices) {
        if (!facts.failingSources().isEmpty()) {
            add(notices, "warn", "sources", "这些来源连续读取失败：" + String.join("、", facts.failingSources()));
        }
        if (facts.freeBytes() < LOW_DISK) {
            add(notices, "bad", "disk", "磁盘剩余空间不足 500 MB，请清理磁盘。");
        }
        if (!facts.mediaTools()) {
            add(notices, "warn", "ffmpeg", "找不到 FFmpeg：无法识别分辨率，流畅模式与转流不可用。");
        }
        var certificate = facts.certificate();
        if (certificate != null && (certificate.equals("EXPIRED") || certificate.equals("UNREADABLE")
                || certificate.equals("RENEWAL_OVERDUE"))) {
            add(notices, "bad", "certificate", "HTTPS 证书没有按时续期，请到“设置”里查看原因。");
        }
    }

    private static void devices(Facts facts, List<Notice> notices) {
        if (!facts.expiringDevices().isEmpty()) {
            add(notices, "warn", "device-expiring", "这些设备链接快到期了，到期前请重置链接："
                    + String.join("、", facts.expiringDevices()));
        }
        if (facts.devicesDamaged()) {
            add(notices, "bad", "devices-damaged",
                    "设备记录或密钥曾损坏，已暂停匿名访问；请检查“设备”页面，必要时重新添加设备。");
        }
        if (facts.previousAddress() != null) {
            add(notices, "warn", "address", "本机的局域网地址变了（原来是 " + facts.previousAddress()
                    + "），电视等设备里填的旧地址需要更新；建议在路由器里给本机固定地址。");
        }
    }

    private static void add(List<Notice> notices, String level, String code, String text) {
        notices.add(new Notice(level, code, text));
    }
}
