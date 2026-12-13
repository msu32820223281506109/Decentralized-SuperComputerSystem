package com.santoge.compute;

import java.util.UUID;

import com.santoge.compute.ComputeApi.ClaimResponse;
import com.santoge.compute.ComputeApi.RegisterWorkerRequest;
import com.santoge.compute.ComputeApi.SubmitTileRequest;
import com.santoge.compute.ComputeApi.WorkerResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/workers")
@Tag(name = "Workers", description = "Register a worker, claim a batch, and submit tile results.")
class WorkerController {

    private final ComputeService compute;

    WorkerController(ComputeService compute) {
        this.compute = compute;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Register a worker and issue its token", responses = {
            @ApiResponse(responseCode = "201", description = "Worker registered", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "Invalid worker name", content = @Content)
    })
    WorkerResponse register(@Valid @RequestBody RegisterWorkerRequest request) {
        return compute.registerWorker(request.name());
    }

    @PostMapping("/jobs/{jobId}/claims")
    @Operation(summary = "Claim the next batch for a job", security = @SecurityRequirement(name = "workerToken"),
            description = "A repeat request returns this worker's remaining active tiles under the original lease.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Tiles leased", useReturnTypeSchema = true),
                    @ApiResponse(responseCode = "204", description = "No claimable tiles", content = @Content),
                    @ApiResponse(responseCode = "401", description = "Worker token required", content = @Content),
                    @ApiResponse(responseCode = "404", description = "Job not found", content = @Content)
            })
    ResponseEntity<ClaimResponse> claim(@PathVariable UUID jobId,
                                        @Parameter(hidden = true)
                                        @RequestHeader(value = "X-Worker-Token", required = false) UUID token) {
        return compute.claim(jobId, token).map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/jobs/{jobId}/tiles/{tileIndex}/result")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Submit one tile result", security = @SecurityRequirement(name = "workerToken"),
            description = "Send the lease ID and the tile's row-major iteration counts from the worker. "
                    + "An identical retry succeeds without counting the tile twice.",
            responses = {
                    @ApiResponse(responseCode = "204", description = "Result accepted", content = @Content),
                    @ApiResponse(responseCode = "400", description = "Invalid tile data", content = @Content),
                    @ApiResponse(responseCode = "401", description = "Worker token required", content = @Content),
                    @ApiResponse(responseCode = "404", description = "Job or tile not found", content = @Content),
                    @ApiResponse(responseCode = "409", description = "Missing or stale lease", content = @Content)
            })
    void submit(@PathVariable UUID jobId, @PathVariable @Min(0) int tileIndex,
                @Parameter(hidden = true) @RequestHeader(value = "X-Worker-Token", required = false) UUID token,
                @Valid @RequestBody SubmitTileRequest request) {
        compute.submit(jobId, tileIndex, token, request);
    }
}
