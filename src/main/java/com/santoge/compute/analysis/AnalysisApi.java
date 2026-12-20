package com.santoge.compute.analysis;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class AnalysisApi {

    private AnalysisApi() {
    }

    public enum Operation {
        COUNT, SUM, AVERAGE
    }

    public enum SchedulingMode {
        FIXED, ADAPTIVE
    }

    public enum JobStatus {
        QUEUED, RUNNING, COMPLETED, CANCELLED
    }

    public enum ClaimStatus {
        WORK, WAITING, COMPLETED, CANCELLED
    }

    public record LoginRequest(@NotBlank @Size(max = 128) String username,
                               @NotBlank @Size(max = 128) String password) {
    }

    public record TokenResponse(String accessToken, String tokenType, Instant expiresAt) {
    }

    public record DatasetResponse(UUID id, List<String> columns, int fileCount, int rowCount,
                                  int batchCount, Instant createdAt) {
    }

    public record CreateJobRequest(
            @NotNull UUID datasetId,
            @NotNull @Schema(example = "SUM") Operation operation,
            @Size(max = 128) @Schema(example = "revenue") String valueColumn,
            @Size(max = 128) @Schema(example = "product") String groupBy,
            @NotNull @Schema(example = "ADAPTIVE") SchedulingMode schedulingMode) {
    }

    public record WorkerProgress(UUID id, String name, int completedBatches, int processedRows) {
    }

    public record JobSummary(UUID id, UUID datasetId, Operation operation, JobStatus status, int totalRows,
                             int processedRows, int totalBatches, int completedBatches, Instant createdAt) {
    }

    public record JobResponse(UUID id, UUID datasetId, Operation operation, SchedulingMode schedulingMode,
                              String valueColumn, String groupBy, JobStatus status,
                              int totalRows, int processedRows, int totalBatches,
                              int completedBatches, int reassignments, Instant createdAt, Instant startedAt,
                              Instant finishedAt, List<WorkerProgress> workers) {
    }

    public record WorkerSessionRequest(@NotNull UUID code, @NotBlank @Size(max = 60) String name) {
    }

    public record InviteResponse(UUID code, UUID jobId, Instant expiresAt) {
    }

    public record WorkerSessionResponse(UUID workerId, UUID jobId, String accessToken,
                                        String tokenType, Instant expiresAt) {
    }

    public record PoolInviteResponse(UUID code, Instant expiresAt) {
    }

    public record PoolEnrollmentResponse(UUID workerId, String renewalKey, String accessToken,
                                          String tokenType, Instant expiresAt) {
    }

    public record PoolRenewalRequest(@NotNull @Pattern(regexp = "[A-Za-z0-9_-]{43}") String renewalKey) {
    }

    public record PoolWorkerStatus(UUID id, String name, Instant lastSeenAt, boolean online) {
    }

    public record PoolStatus(long onlineWorkers, List<PoolWorkerStatus> workers) {
    }

    public record AnalysisRow(String group, String value) {
    }

    public record WorkBatch(int batchId, List<AnalysisRow> rows) {
    }

    public record ClaimResponse(ClaimStatus status, UUID leaseId, Instant expiresAt,
                                Operation operation, List<WorkBatch> batches) {
    }

    public record PoolClaimResponse(UUID jobId, ClaimResponse claim) {
    }

    public record GroupPartial(
            @Size(max = 2048) String group,
            @Min(1) @Max(200) int rowCount,
            @Min(0) @Max(200) int numericCount,
            @NotNull @Pattern(regexp = "-?[0-9]{1,48}(\\.[0-9]{1,12})?")
            @Schema(example = "25.50") String sum) {
    }

    public record SubmitResultRequest(@NotNull UUID leaseId,
                                      @Min(1) @Max(60000) int elapsedMillis,
                                      @NotNull @Size(min = 1, max = 200) List<@NotNull @Valid GroupPartial> groups) {
    }

    public record ResultGroup(String group, int rowCount, int numericCount, String value) {
    }

    public record AnalysisResults(UUID jobId, Operation operation, int totalRows,
                                  int skippedNumericRows, List<ResultGroup> groups) {
    }
}
