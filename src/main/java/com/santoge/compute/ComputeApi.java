package com.santoge.compute;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public final class ComputeApi {

    private ComputeApi() {
    }

    public enum SchedulingMode {
        FIXED, ADAPTIVE
    }

    public enum JobStatus {
        QUEUED, RUNNING, COMPLETED
    }

    public record CreateJobRequest(
            @Min(1) @Max(1024) @Schema(example = "2") int width,
            @Min(1) @Max(1024) @Schema(example = "2") int height,
            @Min(1) @Max(1000) @Schema(example = "10") int maxIterations,
            @NotNull @Schema(example = "FIXED") SchedulingMode schedulingMode) {
    }

    public record RenderSpec(int width, int height, int maxIterations,
                             double minReal, double maxReal, double minImaginary, double maxImaginary) {
    }

    public record JobResponse(UUID id, RenderSpec render, SchedulingMode schedulingMode, JobStatus status,
                              int totalTiles, int completedTiles, int reassignments,
                              Instant createdAt, Instant startedAt, Instant finishedAt) {
    }

    public record TileRegion(int index, int x, int y, int width, int height) {
    }

    public record RegisterWorkerRequest(@NotBlank @Size(max = 60) @Schema(example = "Laptop") String name) {
    }

    public record WorkerResponse(String name, UUID token) {
    }

    public record ClaimResponse(UUID leaseId, Instant expiresAt, RenderSpec render, List<TileRegion> tiles) {
    }

    public record SubmitTileRequest(
            @NotNull UUID leaseId,
            @Min(1) @Max(60000) @Schema(example = "50") int elapsedMillis,
            @NotNull @Size(min = 2, max = 2048)
            @Schema(type = "string", format = "byte", example = "AwAKAAMACgA=",
                    description = "Base64-encoded row-major unsigned 16-bit little-endian iteration counts.")
            byte[] iterations) {
    }

    public record TileResult(TileRegion tile, String workerName,
                             @Schema(type = "string", format = "byte") byte[] iterations) {
    }

    public record TileResults(List<TileResult> tiles,
                              @Schema(description = "Pass this value as after when polling again.") int nextAfter) {
    }
}
