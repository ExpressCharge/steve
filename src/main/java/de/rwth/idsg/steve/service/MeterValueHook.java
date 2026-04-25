/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * Outbound MeterValues webhook extension point. Implementations are invoked
 * once per {@code MeterValuesRequest} accepted by the OCPP server, after
 * persistence, with a fire-and-forget contract.
 *
 * Contract:
 *   - Asynchronous: implementations MUST NOT block the OCPP response.
 *     Use a non-blocking HTTP client or submit to a TaskExecutor.
 *   - Fail-silent: any error is logged and dropped. Chargers must not be
 *     impacted by ExpresSync availability or backpressure.
 *   - Best-effort delivery: dropped samples are recoverable from StEvE's
 *     own connector_meter_value table during the next post-transaction
 *     sync, so we trade strict delivery for response-time guarantees.
 */
package de.rwth.idsg.steve.service;

import ocpp.cs._2015._10.MeterValue;

import java.util.List;

public interface MeterValueHook {

    /**
     * Notify the configured downstream of a MeterValues sample batch.
     * Returns immediately — delivery is async + best-effort.
     *
     * @param chargeBoxId   The charge box that emitted the samples.
     * @param transactionId Transaction PK from StEvE; null when the
     *                      charger sent MeterValues outside a transaction
     *                      (rare; we still notify so subscribers can spot
     *                      orphaned samples).
     * @param connectorId   Connector id from the MeterValuesRequest.
     * @param meterValues   The full sample list, may carry multiple
     *                      timestamps (chargers can batch).
     */
    void notify(String chargeBoxId,
                Integer transactionId,
                Integer connectorId,
                List<MeterValue> meterValues);
}
