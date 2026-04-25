/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * HTTP implementation of {@link PreAuthorizeHook}. POSTs a small JSON
 * payload to the configured URL with an {@code X-Signature} HMAC-SHA256
 * header derived from the shared secret.
 *
 * This bean is only registered when {@code steve.preauth.enabled=true}
 * AND a non-empty url is configured. When either is absent, a
 * {@link NoopPreAuthorizeHook} is bound instead so vanilla SteVe
 * deployments are completely unaffected.
 */
package de.rwth.idsg.steve.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import de.rwth.idsg.steve.config.SteveProperties;
import lombok.extern.slf4j.Slf4j;
import ocpp.cs._2015._10.AuthorizationStatus;
import org.jetbrains.annotations.Nullable;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

@Slf4j
public class HttpPreAuthorizeHook implements PreAuthorizeHook {

    private static final String HMAC_ALGO = "HmacSHA256";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String url;
    private final byte[] hmacKey;
    private final Duration timeout;

    public HttpPreAuthorizeHook(SteveProperties.Preauth cfg) {
        this.url = cfg.getUrl();
        this.hmacKey = cfg.getHmacKey() == null ? new byte[0]
                : cfg.getHmacKey().getBytes(StandardCharsets.UTF_8);
        this.timeout = Duration.ofMillis(Math.max(50, cfg.getTimeoutMs()));
        // Build a client with the same timeout as the per-request timeout
        // so socket-level hangs don't leak past our deadline.
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(this.timeout)
                .build();
        log.info("HttpPreAuthorizeHook active: url={}, timeoutMs={}",
                this.url, this.timeout.toMillis());
    }

    @Override
    public Optional<AuthorizationStatus> consult(String idTag,
                                                 @Nullable String chargeBoxId,
                                                 @Nullable Integer connectorId,
                                                 boolean isStartTxCtx,
                                                 AuthorizationStatus originalStatus) {
        // ExpresSync fork: ALWAYS POST to ExpresSync regardless of the
        // original status. Calling for every tag (ACCEPTED, INVALID,
        // BLOCKED, EXPIRED, ...) is cheap and idempotent; ExpresSync
        // only mutates state when an armed scan-pair row matches and
        // emits the `scan.intercepted` event so the admin tap-to-add
        // flow can observe the tap even for unknown/blocked tags.
        //
        // SAFETY is enforced on the RETURN side (see below): we only
        // return a non-empty Optional when ExpresSync says BLOCKED AND
        // the original status was ACCEPTED. Otherwise we return empty
        // so the original status is preserved unchanged.
        if (hmacKey.length == 0) {
            // Misconfig: hook enabled but no key. Fail open.
            log.warn("Pre-authorize hook has no hmacKey; skipping");
            return Optional.empty();
        }

        String body;
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("idTag", idTag);
            payload.put("chargeBoxId", chargeBoxId);
            payload.put("connectorId", connectorId);
            payload.put("isStartTx", isStartTxCtx);
            payload.put("ts", System.currentTimeMillis());
            body = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            log.warn("Pre-authorize hook: failed to serialize body", e);
            return Optional.empty();
        }

        String signature;
        try {
            Mac mac = Mac.getInstance(HMAC_ALGO);
            mac.init(new SecretKeySpec(hmacKey, HMAC_ALGO));
            byte[] sig = mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
            signature = toHex(sig);
        } catch (Exception e) {
            log.warn("Pre-authorize hook: HMAC sign failed", e);
            return Optional.empty();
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
            log.warn("Pre-authorize hook: bad url {}", url, e);
            return Optional.empty();
        }

        HttpResponse<String> response;
        try {
            response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (Exception e) {
            log.debug("Pre-authorize hook: call failed, fail-open", e);
            return Optional.empty();
        }

        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            log.debug("Pre-authorize hook: non-2xx {}", status);
            return Optional.empty();
        }

        String respBody = response.body();
        if (respBody == null || respBody.isBlank()) {
            return Optional.empty();
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = objectMapper.readValue(respBody, Map.class);
            Object override = parsed.get("override");
            if (override == null) {
                return Optional.empty();
            }
            String name = override.toString().trim().toUpperCase();
            // Only BLOCKED is accepted as an override today. We
            // deliberately don't let the hook flip to ACCEPTED etc.
            if ("BLOCKED".equals(name)) {
                // SAFETY: only override on the return side when the
                // original status was ACCEPTED. If the tag was already
                // INVALID/BLOCKED/EXPIRED, leave the status untouched —
                // we don't want to rewrite a deny status to a different
                // deny status (confusing in logs, and downstream charger
                // firmware may handle INVALID vs BLOCKED differently).
                // The event publish on the ExpresSync side already
                // fired because we called the endpoint.
                if (originalStatus != AuthorizationStatus.ACCEPTED) {
                    log.debug("Pre-authorize hook: BLOCKED override ignored, original={} not ACCEPTED",
                            originalStatus);
                    return Optional.empty();
                }
                return Optional.of(AuthorizationStatus.BLOCKED);
            }
            log.debug("Pre-authorize hook: unknown override value {}", name);
            return Optional.empty();
        } catch (Exception e) {
            log.debug("Pre-authorize hook: malformed response, fail-open", e);
            return Optional.empty();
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
