package com.santoge.compute;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import com.santoge.compute.ComputeApi.CreateJobRequest;
import com.santoge.compute.ComputeApi.JobResponse;
import com.santoge.compute.ComputeApi.TileResults;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/jobs")
@Tag(name = "Jobs", description = "Create renders, inspect progress, and retrieve finished tiles.")
class JobController {

    private final ComputeService compute;

    JobController(ComputeService compute) {
        this.compute = compute;
    }

    @PostMapping
    @Operation(summary = "Create a Mandelbrot render job", responses = {
            @ApiResponse(responseCode = "201", description = "Job created", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "400", description = "Invalid render settings", content = @Content)
    })
    ResponseEntity<JobResponse> create(@Valid @RequestBody CreateJobRequest request) {
        JobResponse job = compute.createJob(request);
        return ResponseEntity.created(URI.create("/api/v1/jobs/" + job.id())).body(job);
    }

    @GetMapping
    @Operation(summary = "List recent render jobs")
    List<JobResponse> list(@RequestParam(defaultValue = "20") @Min(1) @Max(50) int limit) {
        return compute.listJobs(limit);
    }

    @GetMapping("/{jobId}")
    @Operation(summary = "Read a job's status and counters", responses = {
            @ApiResponse(responseCode = "200", description = "Job found", useReturnTypeSchema = true),
            @ApiResponse(responseCode = "404", description = "Job not found", content = @Content)
    })
    JobResponse get(@PathVariable UUID jobId) {
        return compute.getJob(jobId);
    }

    @GetMapping("/{jobId}/tiles")
    @Operation(summary = "Read completed tiles in submission order",
            description = "Start with after=0, then send nextAfter back to pick up newly completed tiles.",
            responses = {
                    @ApiResponse(responseCode = "200", description = "Completed tiles", useReturnTypeSchema = true),
                    @ApiResponse(responseCode = "404", description = "Job not found", content = @Content)
            })
    TileResults results(@PathVariable UUID jobId, @RequestParam(defaultValue = "0") @Min(0) int after,
                        @RequestParam(defaultValue = "32") @Min(1) @Max(64) int limit) {
        return compute.getTiles(jobId, after, limit);
    }
}
