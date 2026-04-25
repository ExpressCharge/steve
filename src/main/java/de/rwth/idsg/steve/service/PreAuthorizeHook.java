/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * Pre-Authorize hook extension point. Implementations are consulted
 * synchronously from {@link OcppTagService#getIdTagInfo} on every
 * Authorize.req and StartTransaction.req, and may override the computed
 * {@link ocpp.cs._2015._10.AuthorizationStatus} (typically to BLOCKED to
 * steal a tag scan for a pairing flow in an external app).
 *
 * Contract:
 *   - Fail-open: implementations MUST return {@code Optional.empty()} on
 *     any error. Charging must never break because an external hook is
 *     unreachable or misbehaving.
 *   - Synchronous: the caller is holding up an OCPP response while this
 *     runs. Implementations must enforce their own short timeout.
 *   - Idempotent: the hook may be called more than once for the same
 *     (idTag, chargeBoxId) — first on Authorize.req, again on
 *     StartTransaction.req. Implementations must be safe to call twice.
 */
package de.rwth.idsg.steve.service;

import ocpp.cs._2015._10.AuthorizationStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

public interface PreAuthorizeHook {

    /**
     * Consult the hook for a potential override of the computed auth
     * status.
     *
     * @param idTag          OCPP idTag string, never null here (callers
     *                       guard on null/empty first).
     * @param chargeBoxId    Source charge box id; may be null on edge
     *                       cases where the request lacks one.
     * @param connectorId    Connector id from StartTransaction.req; null
     *                       for Authorize.req.
     * @param isStartTxCtx   true when called from StartTransaction.req,
     *                       false for Authorize.req.
     * @param originalStatus Whatever the built-in tag-repository logic
     *                       decided. Implementations should only lift an
     *                       ACCEPTED into a stricter status; they must
     *                       NOT upgrade a BLOCKED/INVALID to ACCEPTED.
     * @return An override status, or {@code Optional.empty()} to leave
     *         the original status unchanged.
     */
    Optional<AuthorizationStatus> consult(String idTag,
                                          @Nullable String chargeBoxId,
                                          @Nullable Integer connectorId,
                                          boolean isStartTxCtx,
                                          AuthorizationStatus originalStatus);
}
