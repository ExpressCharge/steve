/*
 * SteVe - SteckdosenVerwaltung - ExpresSync fork.
 *
 * REST controller exposing the charge-box roster. Upstream SteVe 3.12.0
 * has no `/v1/chargeBoxes` endpoint — the only ways to list registered
 * charge boxes were the HTML admin UI and (transitively) the
 * transactions endpoint. ExpresSync needs each charger's `description`
 * (the operator-provided friendly name) to render in its own UI, so
 * this fork adds a thin GET endpoint that calls the existing
 * `ChargePointRepository.getOverview` and projects the fields we care
 * about.
 *
 * Read-only — no POST/PUT/DELETE here. Use the regular SteVe admin UI
 * to add or edit charge boxes.
 */
package de.rwth.idsg.steve.web.api;

import de.rwth.idsg.steve.repository.ChargePointRepository;
import de.rwth.idsg.steve.repository.dto.ChargePoint;
import de.rwth.idsg.steve.web.dto.ChargePointQueryForm;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.stream.Collectors;

@Tag(name = "charge-box-controller",
        description = "List charge boxes registered in SteVe. Forked addition for ExpresSync.")
@Slf4j
@RestController
@RequestMapping(
        value = "/api/v1/chargeBoxes",
        produces = MediaType.APPLICATION_JSON_VALUE
)
@RequiredArgsConstructor
public class ChargeBoxesRestController {

    private final ChargePointRepository chargePointRepository;

    /**
     * GET /api/v1/chargeBoxes
     *
     * Returns every registered charge box with its operator-supplied
     * description and last-heartbeat timestamp. The description is the
     * canonical "human" name used by the ExpresSync UI as the charger
     * label (the chargeBoxId itself is treated as the stable
     * machine-readable identifier).
     */
    @GetMapping
    public List<ChargeBoxOverviewResponse> list() {
        // Empty form returns all charge boxes.
        return chargePointRepository.getOverview(new ChargePointQueryForm()).stream()
                .map(ChargeBoxOverviewResponse::from)
                .collect(Collectors.toList());
    }

    /**
     * Wire-format response. Kept simple: the fields ExpresSync actually
     * consumes (chargeBoxId for joins, description as the friendly
     * name, ocppProtocol + lastHeartbeat for status surfaces).
     */
    public record ChargeBoxOverviewResponse(
            int chargeBoxPk,
            String chargeBoxId,
            String description,
            String ocppProtocol,
            String lastHeartbeatTimestamp
    ) {
        static ChargeBoxOverviewResponse from(ChargePoint.Overview o) {
            return new ChargeBoxOverviewResponse(
                    o.getChargeBoxPk(),
                    o.getChargeBoxId(),
                    o.getDescription(),
                    o.getOcppProtocol(),
                    o.getLastHeartbeatTimestamp()
            );
        }
    }
}
