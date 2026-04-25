/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * Always-noop {@link MeterValueHook}. Wired by {@code MeterValueHookConfig}
 * when the meter-value webhook feature is disabled or unconfigured, so
 * vanilla SteVe deployments see zero overhead.
 */
package de.rwth.idsg.steve.service;

import ocpp.cs._2015._10.MeterValue;

import java.util.List;

public class NoopMeterValueHook implements MeterValueHook {
    @Override
    public void notify(String chargeBoxId,
                       Integer transactionId,
                       Integer connectorId,
                       List<MeterValue> meterValues) {
        // intentional no-op
    }
}
