/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * Registers the {@link de.rwth.idsg.steve.service.PreAuthorizeHook}
 * bean based on {@code steve.preauth.*} configuration. Default
 * behavior (vanilla SteVe — feature disabled or unconfigured) is a
 * Noop implementation so no extra overhead or network calls happen
 * unless the fork feature is deliberately turned on.
 */
package de.rwth.idsg.steve.config;

import de.rwth.idsg.steve.service.HttpPreAuthorizeHook;
import de.rwth.idsg.steve.service.NoopPreAuthorizeHook;
import de.rwth.idsg.steve.service.PreAuthorizeHook;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class PreAuthorizeHookConfig {

    private final SteveProperties steveProperties;

    @Bean
    public PreAuthorizeHook preAuthorizeHook() {
        SteveProperties.Preauth cfg = steveProperties.getPreauth();
        if (cfg == null || !cfg.isEnabled()) {
            log.info("PreAuthorizeHook: disabled (steve.preauth.enabled=false)");
            return new NoopPreAuthorizeHook();
        }
        if (cfg.getUrl() == null || cfg.getUrl().isBlank()) {
            log.warn("PreAuthorizeHook: enabled but steve.preauth.url is blank — using noop");
            return new NoopPreAuthorizeHook();
        }
        if (cfg.getHmacKey() == null || cfg.getHmacKey().isBlank()) {
            log.warn("PreAuthorizeHook: enabled but steve.preauth.hmac-key is blank — using noop");
            return new NoopPreAuthorizeHook();
        }
        return new HttpPreAuthorizeHook(cfg);
    }
}
