package com.santoge.compute.analysis;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Stream;

import com.santoge.compute.analysis.AnalysisApi.AnalysisResults;
import com.santoge.compute.analysis.AnalysisApi.AnalysisRow;
import com.santoge.compute.analysis.AnalysisApi.ClaimResponse;
import com.santoge.compute.analysis.AnalysisApi.ClaimStatus;
import com.santoge.compute.analysis.AnalysisApi.CreateJobRequest;
import com.santoge.compute.analysis.AnalysisApi.GroupPartial;
import com.santoge.compute.analysis.AnalysisApi.InviteResponse;
import com.santoge.compute.analysis.AnalysisApi.JobResponse;
import com.santoge.compute.analysis.AnalysisApi.JobStatus;
import com.santoge.compute.analysis.AnalysisApi.JobSummary;
import com.santoge.compute.analysis.AnalysisApi.Operation;
import com.santoge.compute.analysis.AnalysisApi.ResultGroup;
import com.santoge.compute.analysis.AnalysisApi.SchedulingMode;
import com.santoge.compute.analysis.AnalysisApi.SubmitResultRequest;
import com.santoge.compute.analysis.AnalysisApi.TokenResponse;
import com.santoge.compute.analysis.AnalysisApi.WorkBatch;
import com.santoge.compute.analysis.AnalysisApi.WorkerSessionRequest;
import com.santoge.compute.analysis.AnalysisApi.WorkerSessionResponse;
import com.santoge.compute.analysis.AnalysisRepository.Batch;
import com.santoge.compute.analysis.AnalysisRepository.Dataset;
import com.santoge.compute.analysis.AnalysisRepository.Invite;
import com.santoge.compute.analysis.AnalysisRepository.Job;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
class AnalysisService {

    private static final TypeReference<List<List<String>>> ROWS = new TypeReference<>() {};
    private static final TypeReference<List<GroupPartial>> PARTIALS = new TypeReference<>() {};
    private static final Comparator<String> GROUP_ORDER = Comparator.nullsFirst(Comparator.naturalOrder());
    private static final Duration INVITE_LIFETIME = Duration.ofMinutes(5);
    private static final int FIXED_BATCH_SIZE = 4;
    private static final int MAX_BATCH_SIZE = 8;
    private static final int TARGET_CLAIM_MILLIS = 300;

    private final AnalysisRepository repository;
    private final TabularDatasets datasets;
    private final AnalysisTokens tokens;
    private final ObjectMapper json;
    private final Clock clock;
    private final long leaseMillis;

    AnalysisService(AnalysisRepository repository, TabularDatasets datasets, AnalysisTokens tokens,
                    ObjectMapper json, Clock clock, @Value("${analysis.lease-seconds}") int leaseSeconds) {
        if (leaseSeconds < 1) {
            throw new IllegalArgumentException("The analysis lease must be at least one second.");
        }
        this.repository = repository;
        this.datasets = datasets;
        this.tokens = tokens;
        this.json = json;
        this.clock = clock;
        this.leaseMillis = Duration.ofSeconds(leaseSeconds).toMillis();
    }

    @Transactional
    public JobResponse createJob(String owner, CreateJobRequest request) {
        Dataset dataset = repository.dataset(request.datasetId().toString(), owner)
                .orElseThrow(() -> notFound("Dataset not found."));
        List<String> columns = datasets.columns(dataset.headersJson());
        if (request.operation() == Operation.COUNT && request.valueColumn() != null) {
            throw badRequest("COUNT counts rows. Choose a group column or leave it blank.");
        }
        if (request.operation() != Operation.COUNT && !columns.contains(request.valueColumn())) {
            throw badRequest("Choose an existing valueColumn for SUM or AVERAGE.");
        }
        if (request.groupBy() != null && !columns.contains(request.groupBy())) {
            throw badRequest("Choose an existing groupBy column.");
        }
        String id = UUID.randomUUID().toString();
        repository.createJob(id, owner, dataset, request, clock.millis());
        return job(owner, UUID.fromString(id));
    }

    JobResponse job(String owner, UUID jobId) {
        Job job = ownerJob(owner, jobId);
        return new JobResponse(jobId, UUID.fromString(job.datasetId()), job.operation(), job.mode(),
                job.valueColumn(), job.groupBy(), status(job), job.rowCount(), job.processedRows(), job.batchCount(),
                job.completedBatches(), job.reassignments(), instant(job.createdAt()), instant(job.startedAt()),
                instant(job.finishedAt()), repository.workers(job.id()));
    }

    @Transactional
    public JobResponse cancel(String owner, UUID jobId) {
        Job job = lockOwnerJob(owner, jobId);
        if (job.finishedAt() == null) {
            repository.cancelJob(job.id(), clock.millis());
        } else if (!job.cancelled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The job is already complete.");
        }
        return job(owner, jobId);
    }

    List<JobSummary> jobs(String owner, int limit) {
        return repository.ownerJobs(owner, limit).stream()
                .map(job -> new JobSummary(UUID.fromString(job.id()), UUID.fromString(job.datasetId()), job.operation(),
                        status(job), job.rowCount(), job.processedRows(), job.batchCount(), job.completedBatches(),
                        instant(job.createdAt())))
                .toList();
    }

    private static JobStatus status(Job job) {
        if (job.finishedAt() != null) {
            return job.cancelled() ? JobStatus.CANCELLED : JobStatus.COMPLETED;
        }
        return job.startedAt() == null ? JobStatus.QUEUED : JobStatus.RUNNING;
    }

    @Transactional
    public InviteResponse invite(String owner, UUID jobId) {
        Job job = lockOwnerJob(owner, jobId);
        requireNotCancelled(job);
        if (job.finishedAt() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The job is already complete.");
        }
        UUID code = UUID.randomUUID();
        long expiresAt = clock.millis() + INVITE_LIFETIME.toMillis();
        repository.insertInvite(code.toString(), job.id(), expiresAt);
        return new InviteResponse(code, jobId, instant(expiresAt));
    }

    @Transactional
    public WorkerSessionResponse join(WorkerSessionRequest request) {
        String code = request.code().toString();
        Invite invite = repository.lockInvite(code).orElseThrow(AnalysisService::invalidInvite);
        long now = clock.millis();
        if (invite.usedAt() != null || invite.expiresAt() <= now) {
            throw invalidInvite();
        }
        UUID workerId = UUID.randomUUID();
        UUID jobId = UUID.fromString(invite.jobId());
        requireNotCancelled(lockJob(jobId));
        repository.createWorker(code, invite.jobId(), workerId.toString(), request.name().strip(), now);
        TokenResponse token = tokens.worker(workerId, jobId);
        return new WorkerSessionResponse(workerId, jobId, token.accessToken(), token.tokenType(), token.expiresAt());
    }

    @Transactional
    public ClaimResponse claim(UUID jobId, String worker) {
        return claimLockedJob(lockJob(jobId), worker);
    }

    ClaimResponse claimLockedJob(Job job, String worker) {
        if (job.finishedAt() != null) {
            ClaimStatus status = job.cancelled() ? ClaimStatus.CANCELLED : ClaimStatus.COMPLETED;
            return new ClaimResponse(status, null, null, job.operation(), List.of());
        }
        long now = clock.millis();
        List<Batch> active = repository.activeBatches(job.id(), worker, now);
        if (!active.isEmpty()) {
            Batch first = active.get(0);
            return work(job, first.leaseId(), first.leaseUntil(), active);
        }
        List<Batch> available = repository.availableBatches(job.id(), now, claimSize(job, worker));
        if (available.isEmpty()) {
            return new ClaimResponse(ClaimStatus.WAITING, null, null, job.operation(), List.of());
        }
        String lease = UUID.randomUUID().toString();
        long expiresAt = now + leaseMillis;
        repository.assign(job.id(), worker, lease, expiresAt, now, available);
        return work(job, lease, expiresAt, available);
    }

    @Transactional
    public void submit(UUID jobId, int batchId, String worker, SubmitResultRequest request) {
        Job job = lockJob(jobId);
        requireNotCancelled(job);
        Batch batch = repository.lockBatch(job.id(), batchId).orElseThrow(() -> notFound("Batch not found."));
        long now = clock.millis();
        if (!worker.equals(batch.workerId()) || !request.leaseId().toString().equals(batch.leaseId())) {
            throw staleLease();
        }
        if (batch.resultJson() == null && batch.leaseUntil() <= now) {
            throw staleLease();
        }
        String result = json.writeValueAsString(validatePartials(job, batch, request.groups()));
        if (batch.resultJson() != null) {
            if (!batch.resultJson().equals(result)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This batch already has a different result.");
            }
            return;
        }
        repository.accept(job, batch, result, request.elapsedMillis(), now);
    }

    @Transactional(readOnly = true)
    public AnalysisResults results(String owner, UUID jobId) {
        Job job = ownerJob(owner, jobId);
        requireNotCancelled(job);
        if (job.finishedAt() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Results are available when all batches complete.");
        }
        Map<String, Totals> totals = new TreeMap<>(GROUP_ORDER);
        try (Stream<String> partials = repository.results(job.id())) {
            partials.forEach(payload -> {
                List<GroupPartial> results = json.readValue(payload, PARTIALS);
                for (GroupPartial result : results) {
                    totals.computeIfAbsent(result.group(), ignored -> new Totals()).add(result);
                }
            });
        }
        List<ResultGroup> groups = new ArrayList<>(totals.size());
        int skipped = 0;
        for (Map.Entry<String, Totals> entry : totals.entrySet()) {
            Totals total = entry.getValue();
            groups.add(new ResultGroup(entry.getKey(), total.rows, total.numericRows, total.value(job.operation())));
            if (job.operation() != Operation.COUNT) {
                skipped += total.rows - total.numericRows;
            }
        }
        return new AnalysisResults(jobId, job.operation(), job.rowCount(), skipped, groups);
    }

    private ClaimResponse work(Job job, String lease, long expiresAt, List<Batch> batches) {
        List<String> columns = datasets.columns(repository.datasetHeaders(job.datasetId()));
        int group = job.groupBy() == null ? -1 : columns.indexOf(job.groupBy());
        int value = job.valueColumn() == null ? -1 : columns.indexOf(job.valueColumn());
        List<WorkBatch> work = new ArrayList<>(batches.size());
        for (Batch batch : batches) {
            List<List<String>> rows = json.readValue(repository.datasetRows(job.datasetId(), batch.id()), ROWS);
            List<AnalysisRow> selected = rows.stream()
                    .map(row -> new AnalysisRow(group == -1 ? null : row.get(group), value == -1 ? null : row.get(value)))
                    .toList();
            work.add(new WorkBatch(batch.id(), selected));
        }
        return new ClaimResponse(ClaimStatus.WORK, UUID.fromString(lease), instant(expiresAt), job.operation(), work);
    }

    private int claimSize(Job job, String worker) {
        if (job.mode() == SchedulingMode.FIXED) {
            return FIXED_BATCH_SIZE;
        }
        double duration = repository.averageBatchMillis(job.id(), worker);
        if (duration == 0) {
            return 1;
        }
        return Math.max(1, Math.min(MAX_BATCH_SIZE, (int) (TARGET_CLAIM_MILLIS / duration)));
    }

    private static List<GroupPartial> validatePartials(Job job, Batch batch, List<GroupPartial> groups) {
        Set<String> knownGroups = new HashSet<>();
        List<GroupPartial> normalized = new ArrayList<>(groups.size());
        int rows = 0;
        for (GroupPartial group : groups) {
            if ((job.groupBy() == null) != (group.group() == null) || !knownGroups.add(group.group())
                    || group.numericCount() > group.rowCount()) {
                throw badRequest("Each group must appear once and provide consistent row counts.");
            }
            BigDecimal sum = new BigDecimal(group.sum());
            if ((job.operation() == Operation.COUNT && group.numericCount() != 0)
                    || (group.numericCount() == 0 && sum.signum() != 0)) {
                throw badRequest("Supply zero sum when the group has no numeric rows.");
            }
            rows += group.rowCount();
            normalized.add(new GroupPartial(group.group(), group.rowCount(), group.numericCount(),
                    sum.stripTrailingZeros().toPlainString()));
        }
        if (rows != batch.rowCount()) {
            throw badRequest("The group row counts must add up to the assigned batch size.");
        }
        normalized.sort(Comparator.comparing(GroupPartial::group, GROUP_ORDER));
        return normalized;
    }

    private Job ownerJob(String owner, UUID id) {
        return repository.ownerJob(id.toString(), owner).orElseThrow(() -> notFound("Job not found."));
    }

    private Job lockJob(UUID id) {
        return repository.lockJob(id.toString()).orElseThrow(() -> notFound("Job not found."));
    }

    private Job lockOwnerJob(String owner, UUID id) {
        return repository.lockOwnerJob(id.toString(), owner).orElseThrow(() -> notFound("Job not found."));
    }

    private static void requireNotCancelled(Job job) {
        if (job.cancelled()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The job was cancelled.");
        }
    }

    private static Instant instant(Long time) {
        return time == null ? null : Instant.ofEpochMilli(time);
    }

    private static ResponseStatusException invalidInvite() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "The invite is invalid, expired, or already used.");
    }

    private static ResponseStatusException staleLease() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "The batch lease is expired or belongs to another worker.");
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static ResponseStatusException notFound(String reason) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, reason);
    }

    private static class Totals {
        private int rows;
        private int numericRows;
        private BigDecimal sum = BigDecimal.ZERO;

        void add(GroupPartial partial) {
            rows += partial.rowCount();
            numericRows += partial.numericCount();
            sum = sum.add(new BigDecimal(partial.sum()));
        }

        String value(Operation operation) {
            return switch (operation) {
                case COUNT -> Integer.toString(rows);
                case SUM -> sum.stripTrailingZeros().toPlainString();
                case AVERAGE -> numericRows == 0 ? null : sum.divide(BigDecimal.valueOf(numericRows), 12, RoundingMode.HALF_UP)
                        .stripTrailingZeros().toPlainString();
            };
        }
    }
}
