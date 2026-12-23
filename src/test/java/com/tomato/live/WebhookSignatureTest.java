package com.tomato.live;

import com.tomato.live.common.ApiException;
import com.tomato.live.payment.HmacVerifier;
import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.*;

class WebhookSignatureTest {

    private static final String SECRET = "whsec_aiopen_r2_test";

    @Test
    void validSignaturePasses() {
        HmacVerifier verifier = new HmacVerifier(SECRET, 300);
        String body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"abc\"}}";
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String sig = "t=" + ts + ",v1=" + hmacHex(SECRET, ts + "." + body);

        assertDoesNotThrow(() -> verifier.verify(sig, body));
    }

    @Test
    void forgedSignatureThrowsUnauthorized() {
        HmacVerifier verifier = new HmacVerifier(SECRET, 300);
        String body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\"}";
        String ts = String.valueOf(Instant.now().getEpochSecond());
        String sig = "t=" + ts + ",v1=deadbeef00000000";

        assertThrows(ApiException.class, () -> verifier.verify(sig, body));
    }

    @Test
    void expiredTimestampThrowsUnauthorized() {
        HmacVerifier verifier = new HmacVerifier(SECRET, 300);
        String body = "{\"id\":\"evt_1\",\"type\":\"payment.succeeded\"}";
        String oldTs = String.valueOf(Instant.now().getEpochSecond() - 600);
        String sig = "t=" + oldTs + ",v1=" + hmacHex(SECRET, oldTs + "." + body);

        assertThrows(ApiException.class, () -> verifier.verify(sig, body));
    }

    private String hmacHex(String key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}