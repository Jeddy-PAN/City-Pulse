package hk.citypulse.ingest.internal.support;

import static org.assertj.core.api.Assertions.assertThat;

import hk.citypulse.catalog.api.Validators;
import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.UnknownHostException;
import java.net.http.HttpTimeoutException;
import java.nio.channels.UnresolvedAddressException;
import java.nio.charset.StandardCharsets;
import java.security.cert.CertPathValidatorException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;

class SupportTests {

    // ---------------------------------------------------------------- 分类（P01 §2.8.4）

    @Test
    void classifiesExceptionsAlongCauseChain() {
        assertThat(ResultClassifier.ofException(new HttpTimeoutException("t"))).isEqualTo(FetchResult.TRANSIENT_ERROR);
        assertThat(ResultClassifier.ofException(new ConnectException("c"))).isEqualTo(FetchResult.TRANSIENT_ERROR);
        assertThat(ResultClassifier.ofException(new IOException("x", new UnresolvedAddressException())))
                .isEqualTo(FetchResult.CONFIG_ERROR);
        assertThat(ResultClassifier.ofException(new UnknownHostException("h"))).isEqualTo(FetchResult.CONFIG_ERROR);

        SSLHandshakeException cert = new SSLHandshakeException("PKIX");
        cert.initCause(new CertPathValidatorException("bad"));
        assertThat(ResultClassifier.ofException(cert)).isEqualTo(FetchResult.CONFIG_ERROR);

        SSLHandshakeException dropped = new SSLHandshakeException("closed");
        dropped.initCause(new EOFException());
        assertThat(ResultClassifier.ofException(dropped)).isEqualTo(FetchResult.TRANSIENT_ERROR);

        assertThat(ResultClassifier.ofException(new IllegalStateException("?"))).isEqualTo(FetchResult.TRANSIENT_ERROR);
    }

    @Test
    void classifiesStatus() {
        assertThat(ResultClassifier.ofStatus(503)).isEqualTo(FetchResult.TRANSIENT_ERROR);
        assertThat(ResultClassifier.ofStatus(429)).isEqualTo(FetchResult.TRANSIENT_ERROR);
        assertThat(ResultClassifier.ofStatus(408)).isEqualTo(FetchResult.TRANSIENT_ERROR);
        assertThat(ResultClassifier.ofStatus(403)).isEqualTo(FetchResult.ACCESS_DENIED);
        assertThat(ResultClassifier.ofStatus(404)).isEqualTo(FetchResult.RESOURCE_GONE);
        assertThat(ResultClassifier.ofStatus(400)).isEqualTo(FetchResult.REQUEST_REJECTED);
        assertThat(ResultClassifier.ofStatus(405)).isEqualTo(FetchResult.REQUEST_REJECTED);
    }

    // ---------------------------------------------------------------- 内容校验（D02 §7）

    @Test
    void sniffsContent() {
        assertThat(ContentSniffer.sniff(b("\uFEFFDate,Station\n1,2\n"))).isEqualTo("csv");
        assertThat(ContentSniffer.sniff(b("  <!DOCTYPE html><html>"))).isEqualTo("html");
        assertThat(ContentSniffer.sniff(b("{\"a\":1}"))).isEqualTo("json");
        assertThat(ContentSniffer.sniff(b("<?xml version"))).isEqualTo("xml");
        assertThat(ContentSniffer.sniff(new byte[] {'P', 'K', 3, 4, 0})).isEqualTo("zip");
        assertThat(ContentSniffer.sniff(b("\n \n"))).isEqualTo("empty");
    }

    @Test
    void checksCsvRecords() {
        Validators v = new Validators("csv", 1, null, null);

        assertThat(ContentCheck.check(b("Date,T\n202612141000,18.1\n"), "csv", "csv", v)).isEmpty();
        assertThat(ContentCheck.check(b("Date,T\n\n"), "csv", "csv", v)).get().asString().contains("min_records");
        assertThat(ContentCheck.check(b("<html>"), "html", "csv", v)).get().asString().contains("html");
        assertThat(ContentCheck.check(new byte[0], "empty", "csv", Validators.NONE)).isPresent();
    }

    @Test
    void countsJsonRecords() {
        byte[] body = b("{\"dataSet\":[{\"a\":1},{\"a\":2}]}");

        assertThat(RecordCounter.jsonRecords(body, "$.dataSet")).isEqualTo(2);
        assertThat(RecordCounter.jsonRecords(body, "$.missing")).isZero();
        assertThat(RecordCounter.jsonRecords(b("not json"), "$.dataSet")).isZero();
    }

    // ---------------------------------------------------------------- 停止条件（RV03 #1.3）

    @Test
    void stopConditionUsesLocalDate() {
        ZoneId hkt = ZoneId.of("Asia/Hong_Kong");
        Instant yesterday0930 = Instant.parse("2026-12-13T01:30:00Z");   // 12-13 09:30 HKT
        Instant today0730 = Instant.parse("2026-12-13T23:30:00Z");       // 12-14 07:30 HKT，UTC 仍是 12-13
        Instant today0930 = Instant.parse("2026-12-14T01:30:00Z");

        assertThat(StopCondition.satisfiedToday(yesterday0930, today0730, hkt)).isFalse();
        assertThat(StopCondition.satisfiedToday(today0730, today0930, hkt)).isTrue();
        assertThat(StopCondition.satisfiedToday(null, today0930, hkt)).isFalse();
    }

    // ---------------------------------------------------------------- 退避（D02 §6.2）

    @Test
    void backoffGrowsAndIsCapped() {
        Duration base = Duration.ofSeconds(30);
        Duration max = Duration.ofMinutes(30);

        assertThat(Backoff.delay(0, base, max, 0.5)).isEqualTo(Duration.ofSeconds(30));
        assertThat(Backoff.delay(2, base, max, 0.5)).isEqualTo(Duration.ofMinutes(2));
        assertThat(Backoff.delay(20, base, max, 0.99)).isEqualTo(max);
        assertThat(Backoff.delay(0, base, max, 0.0)).isEqualTo(Duration.ofSeconds(24));
    }

    // ---------------------------------------------------------------- 限速

    @Test
    void limiterSpacesRequests() {
        SourceLimiter.Bucket b = new SourceLimiter.Bucket(1);
        long interval = SourceLimiter.intervalNanos(2.0);

        assertThat(b.reserve(0, interval)).isZero();
        assertThat(b.reserve(0, interval)).isEqualTo(interval);
        assertThat(b.reserve(10 * interval, interval)).isZero();
    }

    private static byte[] b(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }
}
