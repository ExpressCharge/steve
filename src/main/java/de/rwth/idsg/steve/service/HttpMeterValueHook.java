/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * HTTP implementation of {@link MeterValueHook}. POSTs a JSON-serialized
 * MeterValues batch to the configured URL with an HMAC-SHA256
 * {@code X-Signature} header. Mirrors the
 * {@link HttpPreAuthorizeHook} pattern; the only meaningful behavioral
 * difference is that this hook is fire-and-forget — we use the
 * non-blocking {@code sendAsync} variant so the OCPP response is never
 * held up by the downstream call.
 *
 * This bean is only registered when {@code steve.metervalue.enabled=true}
 * AND a non-empty url is configured. When either is absent, a
 * {@link NoopMeterValueHook} is bound instead so vanilla SteVe
 * deployments are completely unaffected.
 *
 * Backpressure: relies on the JDK HttpClient's internal queue. If
 * ExpresSync is slow, requests pile up in JDK's connection pool and
 * eventually time out at the configured {@code timeoutMs}; nothing is
 * persisted locally. This is acceptable because the post-transaction
 * sync still picks up the samples from {@code connector_meter_value}.
 */
package de.rwth.idsg.steve.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.rwth.idsg.steve.config.SteveProperties;
import lombok.extern.slf4j.Slf4j;
import ocpp.cs._2015._10.MeterValue;
import ocpp.cs._2015._10.SampledValue;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
public class HttpMeterValueHook implements MeterValueHook {

    private static final String HMAC_ALGO = "HmacSHA256";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String url;
    private final byte[] hmacKey;
    private final Duration timeout;

    public HttpMeterValueHook(SteveProperties.Metervalue cfg) {
        this.url = cfg.getUrl();
        this.hmacKey = cfg.getHmacKey() == null ? new byte[0]
                : cfg.getHmacKey().getBytes(StandardCharsets.UTF_8);
        this.timeout = Duration.ofMillis(Math.max(100, cfg.getTimeoutMs()));
        // The async variant uses an internal executor; we don't need to
        // configure connect timeout aggressively because we never block
        // on the result. Keep it loose so a slow handshake doesn't drop
        // every burst of samples.
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(2000))
                .build();
        log.info("HttpMeterValueHook active: url={}, timeoutMs={}",
                this.url, this.timeout.toMillis());
    }

    @Override
    public void notify(String chargeBoxId,
                       Integer transactionId,
                       Integer connectorId,
                       List<MeterValue> meterValues) {
        if (hmacKey.length == 0) {
            log.warn("MeterValue hook has no hmacKey; skipping");
            return;
        }
        if (meterValues == null || meterValues.isEmpty()) {
            return;
        }

        // OCPP MeterValuesRequest can carry multiple MeterValue entries each
        // with their own timestamp, and each MeterValue can carry multiple
        // SampledValue rows (one per measurand/phase). Flatten to a single
        // sample list keyed on the parent timestamp; ExpresSync picks the
        // measurands it cares about (Energy.Active.Import.Register and
        // Power.Active.Import) and ignores the rest.
        for (MeterValue mv : meterValues) {
            String ts = mv.getTimestamp() == null
                    ? null
                    : DateTimeFormatter.ISO_INSTANT.format(mv.getTimestamp().toGregorianCalendar().toInstant());
            List<Map<String, Object>> samples = new ArrayList<>();
            for (SampledValue sv : mv.getSampledValue()) {
                Map<String, Object> s = new HashMap<>();
                s.put("value", sv.getValue());
                if (sv.isSetMeasurand()) s.put("measurand", sv.getMeasurand().value());
                if (sv.isSetUnit()) s.put("unit", sv.getUnit().value());
                if (sv.isSetContext()) s.put("context", sv.getContext().value());
                if (sv.isSetPhase()) s.put("phase", sv.getPhase().value());
                if (sv.isSetLocation()) s.put("location", sv.getLocation().value());
                if (sv.isSetFormat()) s.put("format", sv.getFormat().value());
                samples.add(s);
            }

            Map<String, Object> payload = new HashMap<>();
            payload.put("chargeBoxId", chargeBoxId);
            payload.put("transactionPk", transactionId);
            payload.put("connectorId", connectorId);
            payload.put("timestamp", ts);
            payload.put("samples", samples);

            String body;
            try {
                body = objectMapper.writeValueAsString(payload);
            } catch (JsonProcessingException e) {
                log.warn("MeterValue hook: failed to serialize payload", e);
                continue;
            }

            String signature;
            try {
                Mac mac = Mac.getInstance(HMAC_ALGO);
                mac.init(new SecretKeySpec(hmacKey, HMAC_ALGO));
                byte[] sig = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
                signature = toHex(sig);
            } catch (Exception e) {
                log.warn("MeterValue hook: HMAC sign failed", e);
                continue;
            }

            HttpRequest request;
            try {
                request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(timeout)
                        .header("Content-Type", "application/json")
                        .header("X-Signature", signature)
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build();
            } catch (IllegalArgumentException e) {
                log.warn("MeterValue hook: bad url {}", url, e);
                continue;
            }

            // Fire-and-forget. exceptionally() swallows transport failures
            // so we don't bubble them up to whoever submitted us. The OCPP
            // response was already returned; nothing depends on this.
            httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .exceptionally(ex -> {
                        log.debug("MeterValue hook: dispatch failed", ex);
                        return null;
                    })
                    .thenAccept(resp -> {
                        if (resp != null) {
                            int status = resp.statusCode();
                            if (status < 200 || status >= 300) {
                                log.debug("MeterValue hook: non-2xx {}", status);
                            }
                        }
                    });
        }
    }

    private static String toHex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xff;
            out[i * 2] = HEX[v >>> 4];
            out[i * 2 + 1] = HEX[v & 0x0f];
        }
        return new String(out);
    }
}
