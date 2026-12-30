package io.github.ohyoo2005.mediaflow.server;

import io.github.ohyoo2005.mediaflow.core.AliyunDns;
import io.github.ohyoo2005.mediaflow.core.AtomicFiles;
import io.github.ohyoo2005.mediaflow.core.CertificateRenewer;
import io.github.ohyoo2005.mediaflow.core.CloudflareDns;
import io.github.ohyoo2005.mediaflow.core.DnsProvider;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringWriter;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.Security;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.shredzone.acme4j.AccountBuilder;
import org.shredzone.acme4j.Authorization;
import org.shredzone.acme4j.Order;
import org.shredzone.acme4j.Session;
import org.shredzone.acme4j.Status;
import org.shredzone.acme4j.challenge.Challenge;
import org.shredzone.acme4j.challenge.Dns01Challenge;
import org.shredzone.acme4j.challenge.Http01Challenge;
import org.shredzone.acme4j.exception.AcmeException;
import org.shredzone.acme4j.util.KeyPairUtils;

/** The ACME protocol (RFC 8555) through acme4j. When to order is decided by CertificateRenewer. */
class AcmeIssuer implements CertificateRenewer.Issuer {

    private static final Duration WAIT = Duration.ofMinutes(2);

    // acme4j asks for the Bouncy Castle provider by name when it creates EC keys
    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }
    }

    private final Path directory;
    private final MediaFlowProperties properties;
    private final RuntimeSettings settings;
    private final Map<String, String> challenges;
    private Instant askedAt = Instant.MIN;
    private Optional<Instant> suggested = Optional.empty();

    AcmeIssuer(Path directory, MediaFlowProperties properties, RuntimeSettings settings,
               Map<String, String> challenges) {
        this.directory = directory;
        this.properties = properties;
        this.settings = settings;
        this.challenges = challenges;
    }

    @Override
    public CertificateRenewer.Issued issue(String domain) throws IOException, InterruptedException {
        try {
            var session = new Session(properties.acmeDirectory());
            var account = new AccountBuilder().addEmail(settings.current().email()).agreeToTermsOfService()
                    .useKeyPair(accountKey()).create(session);
            Files.writeString(directory.resolve("account.url"), account.getLocation().toString());
            Order order = account.newOrder().domain(domain).create();
            for (Authorization authorization : order.getAuthorizations()) {
                if (authorization.getStatus() != Status.VALID) prove(authorization, domain);
            }
            order.waitUntilReady(WAIT);
            KeyPair key = KeyPairUtils.createECKeyPair("secp256r1");
            order.execute(key);
            if (order.waitForCompletion(WAIT) != Status.VALID) {
                throw new IOException("order refused: " + order.getError().map(Object::toString).orElse("unknown"));
            }
            var chain = new StringWriter();
            order.getCertificate().writeCertificate(chain);
            var keyPem = new StringWriter();
            KeyPairUtils.writeKeyPair(key, keyPem);
            askedAt = Instant.MIN;
            return new CertificateRenewer.Issued(chain.toString(), keyPem.toString());
        } catch (AcmeException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    private void prove(Authorization authorization, String domain)
            throws AcmeException, IOException, InterruptedException {
        if (settings.current().challenge().equals("dns-01")) {
            var dns = authorization.findChallenge(Dns01Challenge.class)
                    .orElseThrow(() -> new IOException("the authority offers no dns-01 challenge"));
            String name = dns.getRRName(domain).replaceAll("\\.$", "");
            var record = provider().publish(name, dns.getDigest());
            try {
                Thread.sleep(properties.dnsPropagation().toMillis());
                await(dns);
            } finally {
                record.remove();
            }
        } else {
            var http = authorization.findChallenge(Http01Challenge.class)
                    .orElseThrow(() -> new IOException("the authority offers no http-01 challenge"));
            challenges.put(http.getToken(), http.getAuthorization());
            try {
                await(http);
            } finally {
                challenges.remove(http.getToken());
            }
        }
    }

    private static void await(Challenge challenge) throws AcmeException, IOException, InterruptedException {
        challenge.trigger();
        if (challenge.waitForCompletion(WAIT) != Status.VALID) {
            throw new IOException("validation failed: "
                    + challenge.getError().map(Object::toString).orElse("no reason given"));
        }
    }

    private DnsProvider provider() {
        var s = settings.current();
        return s.dnsProvider().equals("aliyun")
                ? new AliyunDns(s.dnsKeyId(), s.dnsSecret(), URI.create("https://alidns.aliyuncs.com"))
                : new CloudflareDns(s.dnsSecret(), URI.create("https://api.cloudflare.com"));
    }

    private KeyPair accountKey() throws IOException {
        Path file = directory.resolve("account.key");
        if (Files.exists(file)) {
            try (Reader in = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                return KeyPairUtils.readKeyPair(in);
            } catch (IOException | RuntimeException e) {
                // a damaged account key only costs a new registration; keeping it would block every order
            }
        }
        KeyPair key = KeyPairUtils.createECKeyPair("secp256r1");
        var pem = new StringWriter();
        KeyPairUtils.writeKeyPair(key, pem);
        AtomicFiles.writePrivate(file, pem.toString());
        return key;
    }

    /** ARI (RFC 9773): the middle of the window the authority suggests, asked at most every six hours. */
    @Override
    public Optional<Instant> suggestedRenewal(Path certificate) {
        if (askedAt.plus(Duration.ofHours(6)).isAfter(Instant.now())) return suggested;
        askedAt = Instant.now();
        suggested = Optional.empty();
        try (InputStream in = Files.newInputStream(certificate)) {
            var leaf = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
            URL accountUrl = URI.create(Files.readString(directory.resolve("account.url")).strip()).toURL();
            var info = new Session(properties.acmeDirectory()).login(accountUrl, accountKey()).bindRenewalInfo(leaf);
            Instant start = info.getSuggestedWindowStart();
            suggested = Optional.of(start.plus(Duration.between(start, info.getSuggestedWindowEnd()).dividedBy(2)));
        } catch (IOException | CertificateException | AcmeException | RuntimeException e) {
            // no ARI: the two-thirds rule applies
        }
        return suggested;
    }
}
