/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * Always-empty {@link PreAuthorizeHook}. Wired by {@code PreAuthorizeHookConfig}
 * when the pre-auth feature is disabled or unconfigured, so vanilla SteVe
 * deployments see no behavior change.
 */
package de.rwth.idsg.steve.service;

import ocpp.cs._2015._10.AuthorizationStatus;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

public class NoopPreAuthorizeHook implements PreAuthorizeHook {
    @Override
    public Optional<AuthorizationStatus> consult(String idTag,
                                                 @Nullable String chargeBoxId,
                                                 @Nullable Integer connectorId,
                                                 boolean isStartTxCtx,
                                                 AuthorizationStatus originalStatus) {
        return Optional.empty();
    }
}
