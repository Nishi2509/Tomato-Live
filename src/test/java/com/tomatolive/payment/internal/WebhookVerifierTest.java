package com.tomatolive.payment.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tomatolive.shared.config.AppProperties;
import com.tomatolive.shared.web.ApiException;
import com.tomatolive.shared.web.ErrorCode;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class WebhookVerifierTest {

    static final String SECRET = "unit-test-secret-not-the-real-one";
    static final long NOW = 1_700_000_000L;
    static final String BODY = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\","
            + "\"data\":{\"order_id\":\"11111111-1111-1111-1111-111111111111\",\"amount\":250}}";

    final Clock clock = Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC);
    final WebhookVerifier verifier = verifier(SECRET);

    static WebhookVerifier verifier(String secret) {
        var props = new AppProperties(
                null,
                null,
                null,
                new AppProperties.Webhook(secret, 300, 409, false),
                null,
                null,
                null,
                null,
                null,
                true,
                false,
                null);
        return new WebhookVerifier(
                props, Clock.fixed(Instant.ofEpochSecond(NOW), ZoneOffset.UTC), new MockEnvironment());
    }

    /** Independent reference implementation, deliberately not using WebhookSigner. */
    static String hmacHex(String secret, String t, String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal((t + "." + body).getBytes(StandardCharsets.UTF_8)));
    }

    String header(long t, String body) throws Exception {
        return "t=" + t + ",v1=" + hmacHex(SECRET, Long.toString(t), body);
    }

    long verify(String header, String body) {
        return verifier.verify(header, body == null ? null : body.getBytes(StandardCharsets.UTF_8));
    }

    void assertRejected(String header, String body, ErrorCode code) {
        assertThatThrownBy(() -> verify(header, body))
                .isInstanceOfSatisfying(
                        ApiException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    @Test
    void knownVectorFromOpenssl() {
        // openssl dgst -sha256 -hmac whsec_aiopen_r2_test over "1700000000.<BODY>"
        String expected = "9499a0147e20b4691599c11cc06730a3ee536f02c238ea974906db0f28c31fb7";
        assertThat(HexFormat.of()
                        .formatHex(WebhookSigner.mac(
                                "whsec_aiopen_r2_test", "1700000000", BODY.getBytes(StandardCharsets.UTF_8))))
                .isEqualTo(expected);
    }

    @Test
    void validSignatureReturnsSignedTimestamp() throws Exception {
        assertThat(verify(header(NOW, BODY), BODY)).isEqualTo(NOW);
    }

    @Test
    void signerMatchesIndependentImplementation() throws Exception {
        assertThat(WebhookSigner.header(SECRET, NOW, BODY.getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(header(NOW, BODY));
    }

    @Test
    void tamperedBodyIsRejected() throws Exception {
        assertRejected(header(NOW, BODY), BODY.replace("250", "1"), ErrorCode.INVALID_SIGNATURE);
    }

    @Test
    void wrongSecretIsRejected() throws Exception {
        String h = "t=" + NOW + ",v1=" + hmacHex("another-secret", Long.toString(NOW), BODY);
        assertRejected(h, BODY, ErrorCode.INVALID_SIGNATURE);
    }

    @Test
    void timestampBoundaries() throws Exception {
        assertThat(verify(header(NOW - 300, BODY), BODY)).isEqualTo(NOW - 300);
        assertThat(verify(header(NOW + 300, BODY), BODY)).isEqualTo(NOW + 300);
        assertRejected(header(NOW - 301, BODY), BODY, ErrorCode.INVALID_SIGNATURE);
        assertRejected(header(NOW + 301, BODY), BODY, ErrorCode.INVALID_SIGNATURE);
    }

    @Test
    void timestampIsPartOfTheSignedPayload() throws Exception {
        // a valid signature for another t cannot be re-labelled with a fresh t
        String old = hmacHex(SECRET, Long.toString(NOW - 10), BODY);
        assertRejected("t=" + NOW + ",v1=" + old, BODY, ErrorCode.INVALID_SIGNATURE);
    }

    @Test
    void missingOrMalformedHeaderIs400() throws Exception {
        String sig = hmacHex(SECRET, Long.toString(NOW), BODY);
        assertRejected(null, BODY, ErrorCode.BAD_REQUEST);
        assertRejected("", BODY, ErrorCode.BAD_REQUEST);
        assertRejected("   ", BODY, ErrorCode.BAD_REQUEST);
        assertRejected("garbage", BODY, ErrorCode.BAD_REQUEST);
        assertRejected("v1=" + sig, BODY, ErrorCode.BAD_REQUEST);
        assertRejected("t=" + NOW, BODY, ErrorCode.BAD_REQUEST);
        assertRejected("t=abc,v1=" + sig, BODY, ErrorCode.BAD_REQUEST);
        assertRejected("t=-5,v1=" + sig, BODY, ErrorCode.BAD_REQUEST);
        assertRejected("t=" + NOW + ",t=" + NOW + ",v1=" + sig, BODY, ErrorCode.BAD_REQUEST);
        assertRejected("t=99999999999999999999,v1=" + sig, BODY, ErrorCode.BAD_REQUEST);
    }

    @Test
    void badHexIs401NotA500() {
        assertRejected("t=" + NOW + ",v1=zzzz", BODY, ErrorCode.INVALID_SIGNATURE);
        assertRejected("t=" + NOW + ",v1=abc", BODY, ErrorCode.INVALID_SIGNATURE);
        assertRejected("t=" + NOW + ",v1=", BODY, ErrorCode.INVALID_SIGNATURE);
    }

    @Test
    void multipleV1WithOneValidIsAccepted() throws Exception {
        String good = hmacHex(SECRET, Long.toString(NOW), BODY);
        assertThat(verify("t=" + NOW + ",v1=" + "00".repeat(32) + ",v1=" + good, BODY))
                .isEqualTo(NOW);
        assertThat(verify("t=" + NOW + ",v1=nothex,v1=" + good, BODY)).isEqualTo(NOW);
    }

    @Test
    void spacesUnknownKeysAndUppercaseHexAreTolerated() throws Exception {
        String good = hmacHex(SECRET, Long.toString(NOW), BODY).toUpperCase();
        assertThat(verify(" t = " + NOW + " , v0=abc , v1 = " + good + " ,", BODY))
                .isEqualTo(NOW);
    }

    @Test
    void emptyBodyIsVerifiedLikeAnyOther() throws Exception {
        assertThat(verify(header(NOW, ""), "")).isEqualTo(NOW);
    }

    @Test
    void nonAsciiBodyIsHashedAsBytes() throws Exception {
        String body = "{\"id\":\"evt_é\u20ac\"}";
        assertThat(verify(header(NOW, body), body)).isEqualTo(NOW);
    }

    @Test
    void blankSecretNeverVerifiesAnything() {
        for (String blank : new String[] {null, "", "   "}) {
            WebhookVerifier v = verifier(blank);
            // the signature an attacker would compute with an empty key must not pass
            assertThatThrownBy(() -> v.verify("t=" + NOW + ",v1=" + "ab".repeat(32), BODY.getBytes()))
                    .isInstanceOfSatisfying(
                            ApiException.class, e -> assertThat(e.code()).isEqualTo(ErrorCode.SERVICE_UNAVAILABLE));
            assertThatThrownBy(() -> v.sign(new byte[0])).isInstanceOf(ApiException.class);
        }
    }

    @Test
    void prodProfileWithBlankSecretFailsToConstruct() {
        var env = new MockEnvironment();
        env.setActiveProfiles("prod");
        var props = new AppProperties(
                null,
                null,
                null,
                new AppProperties.Webhook("", 300, 409, false),
                null,
                null,
                null,
                null,
                null,
                true,
                false,
                null);
        assertThatThrownBy(() -> new WebhookVerifier(props, clock, env)).isInstanceOf(IllegalStateException.class);
    }
}
