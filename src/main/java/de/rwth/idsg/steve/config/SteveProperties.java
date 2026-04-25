/*
 * SteVe - SteckdosenVerwaltung - https://github.com/steve-community/steve
 * Copyright (C) 2013-2026 SteVe Community Team
 * All Rights Reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */
package de.rwth.idsg.steve.config;

import de.rwth.idsg.steve.ocpp.ws.custom.WsSessionSelectStrategyEnum;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * @author Sevket Goekay <sevketgokay@gmail.com>
 * @since 19.08.2014
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "steve")
public class SteveProperties {

    // Web frontend
    public static final String SPRING_MANAGER_MAPPING = "/manager";
    // Mapping for CXF SOAP services
    public static final String CXF_MAPPING = "/services";
    // Mapping for Web APIs
    public static final String API_MAPPING = "/api";
    // Dummy service path
    public static final String ROUTER_ENDPOINT_PATH = "/CentralSystemService";
    // Time zone for the application and database connections
    public static final String TIME_ZONE_ID = "UTC";  // or ZoneId.systemDefault().getId();

    String version;
    Auth auth = new Auth();
    Jooq jooq = new Jooq();
    Ocpp ocpp = new Ocpp();
    Preauth preauth = new Preauth();
    Metervalue metervalue = new Metervalue();

    /**
     * ExpresSync fork — external pre-Authorize hook.
     *
     * When {@link #url} is non-empty and {@link #enabled} is true, every
     * call to {@code OcppTagService.getIdTagInfo(...)} is supplemented by
     * a synchronous POST to {@code url} before the response returns to
     * the charger. The hook may override the computed status to BLOCKED
     * (used to steal a tag scan for scan-to-login / admin tap-to-add
     * pairing in the surrounding ExpresSync app).
     *
     * Fail-open by design: any timeout, connection error, HTTP non-2xx,
     * or malformed response leaves the original status untouched. The
     * hook must never block charging.
     *
     * The {@link #hmacKey} is shared with the ExpresSync app's
     * {@code STEVE_PREAUTH_HMAC_KEY} env var and used to sign request
     * bodies with HMAC-SHA256 in the {@code X-Signature} header.
     */
    @Data
    public static class Preauth {
        boolean enabled;
        String url;
        String hmacKey;
        int timeoutMs = 200;
    }

    /**
     * ExpresSync fork — outbound MeterValues webhook.
     *
     * When enabled, every {@code MeterValuesRequest} received over OCPP is
     * dispatched as a JSON POST to {@link #url} with an HMAC-SHA256
     * signature. ExpresSync uses this to fan out live kWh + kW updates to
     * customer browsers via SSE.
     *
     * Fire-and-forget: the dispatch is async and never blocks the OCPP
     * response. Failures are logged at DEBUG only — chargers MUST NOT see
     * a slowdown because ExpresSync is unhealthy.
     *
     * The {@link #hmacKey} is shared with the ExpresSync app's
     * {@code STEVE_METERVALUE_HMAC_KEY} env var (which falls back to the
     * pre-authorize HMAC key in dev so a single shared secret is enough).
     */
    @Data
    public static class Metervalue {
        boolean enabled;
        String url;
        String hmacKey;
        int timeoutMs = 1500;
    }

    @Data
    public static class Jooq {
        boolean executiveLogging;
    }

    @Data
    public static class Auth {
        String username;
        String password;
        String webApiKey;
        String webApiSecret;
    }

    @Data
    public static class Ocpp {
        WsSessionSelectStrategyEnum wsSessionSelectStrategy;
        boolean autoRegisterUnknownStations;
        String chargeBoxIdValidationRegex;
        Protocols enabledProtocols;
        Security security = new Security();

        @Data
        public static class Protocols {
            Transports v12;
            Transports v15;
            Transports v16;

            @Data
            public static class Transports {
                boolean soap;
                boolean json;

                public boolean isEnabled() {
                    return soap || json;
                }
            }
        }

        @Data
        public static class Security {
            private int profile;
            private int certificateValidityYears;
            private String clientCertHeaderFromProxy;

            public boolean requiresTls() {
                return profile >= 2;
            }
        }
    }
}
