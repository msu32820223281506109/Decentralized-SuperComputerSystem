package com.santoge.compute.analysis;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.santoge.compute.analysis.AnalysisApi.AnalysisResults;
import com.santoge.compute.analysis.AnalysisApi.CreateJobRequest;
import com.santoge.compute.analysis.AnalysisApi.InviteResponse;
import com.santoge.compute.analysis.AnalysisApi.JobResponse;
import com.santoge.compute.analysis.AnalysisApi.JobSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(AnalysisSecurity.API + "/jobs")
@Tag(name = "Analysis jobs")
@SecurityRequirement(name = AnalysisSecurity.BEARER_SCHEME)
@ApiResponse(responseCode = "401", description = "Owner token missing or expired")
@ApiResponse(responseCode = "404", description = "Job or dataset unavailable to the owner")
@ApiResponse(responseCode = "429", description = "Request rate limit reached")
class AnalysisJobController {

    private final AnalysisService analysis;

    AnalysisJobController(AnalysisService analysis) {
        this.analysis = analysis;
    }

    @GetMapping
    @Operation(summary = "List recent analysis jobs and their progress")
    @ApiResponse(responseCode = "200", description = "Jobs owned by the signed-in user", useReturnTypeSchema = true)
    List<JobSummary> jobs(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                          @RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        return analysis.jobs(jwt.getSubject(), limit);
    }

    @PostMapping
    @Operation(summary = "Create a count, sum, or average analysis")
    @ApiResponse(responseCode = "201", description = "Analysis job queued", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "Invalid operation or column selection")
    ResponseEntity<JobResponse> create(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                                       @Valid @RequestBody CreateJobRequest request) {
        JobResponse job = analysis.createJob(jwt.getSubject(), request);
        return ResponseEntity.created(URI.create(AnalysisSecurity.API + "/jobs/" + job.id())).body(job);
    }

    @GetMapping("/{jobId}")
    @Operation(summary = "Read job progress and worker contributions")
    @ApiResponse(responseCode = "200", description = "Job progress", useReturnTypeSchema = true)
    JobResponse job(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                    @PathVariable UUID jobId) {
        return analysis.job(jwt.getSubject(), jobId);
    }

    @PostMapping("/{jobId}/cancel")
    @Operation(summary = "Cancel a queued or running job")
    @ApiResponse(responseCode = "200", description = "Cancelled job and its recorded progress", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "The job is already complete")
    JobResponse cancel(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                       @PathVariable UUID jobId) {
        return analysis.cancel(jwt.getSubject(), jobId);
    }

    @GetMapping("/{jobId}/results")
    @Operation(summary = "Read the combined report for a completed job")
    @ApiResponse(responseCode = "200", description = "Combined results", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "The job was cancelled or still has unfinished batches")
    AnalysisResults results(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                            @PathVariable UUID jobId) {
        return analysis.results(jwt.getSubject(), jobId);
    }

    @PostMapping("/{jobId}/invites")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a single-use invite that expires in five minutes")
    @ApiResponse(responseCode = "201", description = "Worker invite created", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "409", description = "The job is already complete or cancelled")
    InviteResponse invite(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt,
                          @PathVariable UUID jobId) {
        return analysis.invite(jwt.getSubject(), jobId);
    }
}
