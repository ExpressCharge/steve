/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * Registers the {@link de.rwth.idsg.steve.service.MeterValueHook} bean
 * based on {@code steve.metervalue.*} configuration. Default behavior
 * (vanilla SteVe — feature disabled or unconfigured) is the noop
 * implementation so no extra overhead or network calls happen unless
 * the fork feature is deliberately turned on.
 */
package de.rwth.idsg.steve.config;

import de.rwth.idsg.steve.service.HttpMeterValueHook;
import de.rwth.idsg.steve.service.MeterValueHook;
import de.rwth.idsg.steve.service.NoopMeterValueHook;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class MeterValueHookConfig {

    private final SteveProperties steveProperties;

    @Bean
    public MeterValueHook meterValueHook() {
        SteveProperties.Metervalue cfg = steveProperties.getMetervalue();
        if (cfg == null || !cfg.isEnabled()) {
            log.info("MeterValueHook: disabled (steve.metervalue.enabled=false)");
            return new NoopMeterValueHook();
        }
        if (cfg.getUrl() == null || cfg.getUrl().isBlank()) {
            log.warn("MeterValueHook: enabled but steve.metervalue.url is blank — using noop");
            return new NoopMeterValueHook();
        }
        if (cfg.getHmacKey() == null || cfg.getHmacKey().isBlank()) {
            log.warn("MeterValueHook: enabled but steve.metervalue.hmac-key is blank — using noop");
            return new NoopMeterValueHook();
        }
        return new HttpMeterValueHook(cfg);
    }
}
