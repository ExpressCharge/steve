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
package de.rwth.idsg.steve.web.api;

import de.rwth.idsg.steve.SteveException;
import de.rwth.idsg.steve.ocpp.CommunicationTask;
import de.rwth.idsg.steve.ocpp.RequestResult;
import de.rwth.idsg.steve.repository.TaskStore;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * ExpresSync fork extension — exposes per-task status by id under the
 * same `/api/v1/operations` auth surface as the existing
 * `OcppOperationsController`. Lets the ExpresSync server's
 * `reservation-resolver` cron poll for the late-arriving response
 * after the initial REST call timed out on
 * {@code RestCallback.waitForResponses()}.
 *
 * <p>Returns 404 when the task is unknown (taskStore evicts finished
 * tasks via {@code clearFinished()}; expect this for taskIds older
 * than the last clear).
 *
 * <p>Response shape mirrors {@code OcppOperationResponse<T>} as
 * closely as the in-memory task state allows:
 * <ul>
 *   <li>{@code taskId} — echoed from the path variable.</li>
 *   <li>{@code taskFinished} — {@code true} once every chargeBoxId
 *       in the task has a response/error.</li>
 *   <li>{@code successResponses[]} — entries where the charger
 *       returned a CallResult. The {@code response} field carries
 *       the raw response string (e.g. "ACCEPTED"); the wire shape
 *       is intentionally untyped at this level because the task's
 *       generic type isn't recoverable from {@link CommunicationTask}.</li>
 *   <li>{@code errorResponses[]} — entries where the charger
 *       returned a CallError. Only {@code chargeBoxId} and a single
 *       {@code errorDescription} string are surfaced; the OCPP
 *       {@code errorCode}/{@code errorDetails} distinction is not
 *       persisted on {@link RequestResult} and cannot be
 *       reconstructed here.</li>
 *   <li>{@code exceptions[]} — always empty: transport-level
 *       failures aren't kept on the in-memory task once the call
 *       site (the original REST handler) has returned.</li>
 * </ul>
 *
 * @author ExpresSync fork
 */
@Slf4j
@RestController
@RequiredArgsConstructor
@Tag(name = "ocpp-task-status-controller",
    description = "ExpresSync fork extension — poll the status of an OCPP task by id.")
@RequestMapping(value = "/api/v1/operations/tasks", produces = MediaType.APPLICATION_JSON_VALUE)
public class OcppTaskStatusController {

    private final TaskStore taskStore;

    @Operation(description = """
        Return the current status of an in-flight or recently-completed OCPP task.
        404 if the task is unknown (typical once SteVe's TaskStore.clearFinished()
        has been invoked).
        """)
    @GetMapping("/{taskId}")
    public ResponseEntity<TaskStatusResponse> getTaskStatus(
        @PathVariable("taskId") Integer taskId
    ) {
        @SuppressWarnings("rawtypes")
        CommunicationTask task;
        try {
            task = taskStore.get(taskId);
        } catch (SteveException ex) {
            // TaskStore throws (not returns null) when the id is unknown
            // — typical once SteVe.s TaskStore.clearFinished() runs or
            // when the in-memory store evicts older entries.
            return ResponseEntity.notFound().build();
        }
        if (task == null) {
            return ResponseEntity.notFound().build();
        }
        @SuppressWarnings("unchecked")
        Map<String, RequestResult> resultMap = task.getResultMap();
        List<SuccessEntry> successes = new ArrayList<>();
        List<ErrorEntry> errors = new ArrayList<>();
        for (Map.Entry<String, RequestResult> entry : resultMap.entrySet()) {
            String chargeBoxId = entry.getKey();
            RequestResult r = entry.getValue();
            if (r.getErrorMessage() != null) {
                errors.add(new ErrorEntry(chargeBoxId, r.getErrorMessage()));
            } else if (r.getResponse() != null) {
                successes.add(new SuccessEntry(chargeBoxId, r.getResponse()));
            }
        }
        TaskStatusResponse body = new TaskStatusResponse(
            taskId,
            task.isFinished(),
            successes,
            errors
        );
        return ResponseEntity.ok(body);
    }

    /**
     * Wire shape matches the ExpresSync server's {@code OcppTaskStatusSchema}
     * (zod), which accepts a passthrough object with these fields.
     */
    public record TaskStatusResponse(
        int taskId,
        boolean taskFinished,
        List<SuccessEntry> successResponses,
        List<ErrorEntry> errorResponses
    ) {}

    public record SuccessEntry(
        String chargeBoxId,
        String response
    ) {}

    public record ErrorEntry(
        String chargeBoxId,
        String errorDescription
    ) {}
}
