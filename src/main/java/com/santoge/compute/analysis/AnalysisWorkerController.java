package com.santoge.compute.analysis;

import java.util.UUID;

import com.santoge.compute.analysis.AnalysisApi.ClaimResponse;
import com.santoge.compute.analysis.AnalysisApi.SubmitResultRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping(AnalysisSecurity.API + "/jobs/{jobId}")
@Tag(name = "Analysis workers")
@SecurityRequirement(name = AnalysisSecurity.BEARER_SCHEME)
@ApiResponse(responseCode = "401", description = "Worker token missing or expired")
@ApiResponse(responseCode = "403", description = "The token cannot access this job as a worker")
@ApiResponse(responseCode = "429", description = "Worker request rate limit reached")
class AnalysisWorkerController {

    private final AnalysisService analysis;
    private final WorkerPoolService pool;

    AnalysisWorkerController(AnalysisService analysis, WorkerPoolService pool) {
        this.analysis = analysis;
        this.pool = pool;
    }

    @PostMapping("/claims")
    @Operation(summary = "Claim row batches or resume an active lease",
            description = "The response distinguishes available work, a temporary wait, and a completed job.")
    @ApiResponse(responseCode = "200", description = "Claim status", useReturnTypeSchema = true)
    ClaimResponse claim(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                        @PathVariable UUID jobId) {
        return analysis.claim(jobId, worker(jwt, jobId));
    }

    @PutMapping("/batches/{batchId}/result")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Submit partial counts and sums for a leased batch",
            description = "Submitting an equivalent result again under the same lease returns 204.")
    @ApiResponse(responseCode = "204", description = "Result accepted")
    @ApiResponse(responseCode = "400", description = "Invalid group totals")
    @ApiResponse(responseCode = "409", description = "Lease expired, changed hands, or has a different result")
    void submit(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                @PathVariable UUID jobId, @PathVariable @Min(0) int batchId,
                @Valid @RequestBody SubmitResultRequest request) {
        if (AnalysisSecurity.POOL_WORKER_SCOPE.equals(jwt.getClaimAsString("scope"))) {
            pool.submit(jwt.getClaimAsString("owner_id"), jwt.getSubject(), jobId, batchId, request);
        } else {
            analysis.submit(jobId, batchId, worker(jwt, jobId), request);
        }
    }

    private static String worker(Jwt jwt, UUID jobId) {
        if (!jobId.toString().equals(jwt.getClaimAsString("job_id"))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This worker token belongs to a different job.");
        }
        return jwt.getSubject();
    }
}
