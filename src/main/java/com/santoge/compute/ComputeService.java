package com.santoge.compute;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.santoge.compute.ComputeApi.ClaimResponse;
import com.santoge.compute.ComputeApi.CreateJobRequest;
import com.santoge.compute.ComputeApi.JobResponse;
import com.santoge.compute.ComputeApi.JobStatus;
import com.santoge.compute.ComputeApi.RenderSpec;
import com.santoge.compute.ComputeApi.SchedulingMode;
import com.santoge.compute.ComputeApi.SubmitTileRequest;
import com.santoge.compute.ComputeApi.TileResult;
import com.santoge.compute.ComputeApi.TileResults;
import com.santoge.compute.ComputeApi.WorkerResponse;
import com.santoge.compute.ComputeRepository.CompletedTile;
import com.santoge.compute.ComputeRepository.Job;
import com.santoge.compute.ComputeRepository.Tile;
import com.santoge.compute.ComputeRepository.Worker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class ComputeService {

    private static final int FIXED_BATCH_SIZE = 4;
    private static final int MAX_BATCH_SIZE = 8;
    private static final int TARGET_BATCH_MILLIS = 300;

    private final ComputeRepository repository;
    private final Clock clock;
    private final long leaseMillis;

    ComputeService(ComputeRepository repository, Clock clock, @Value("${app.compute.lease-millis}") long leaseMillis) {
        if (leaseMillis < 1) {
            throw new IllegalArgumentException("The worker lease must be at least one millisecond.");
        }
        this.repository = repository;
        this.clock = clock;
        this.leaseMillis = leaseMillis;
    }

    @Transactional
    public JobResponse createJob(CreateJobRequest request) {
        int totalTiles = Mandelbrot.tileCount(request.width(), request.height());
        return response(repository.insertJob(UUID.randomUUID(), request, totalTiles, clock.millis()));
    }

    List<JobResponse> listJobs(int limit) {
        return repository.recentJobs(limit).stream().map(ComputeService::response).toList();
    }

    JobResponse getJob(UUID id) {
        return response(findJob(id));
    }

    TileResults getTiles(UUID id, int after, int limit) {
        RenderSpec render = render(findJob(id));
        List<CompletedTile> rows = repository.completedTiles(id, after, limit);
        List<TileResult> results = rows.stream()
                .map(tile -> new TileResult(Mandelbrot.region(render, tile.index()), tile.workerName(), tile.iterations()))
                .toList();
        int nextAfter = rows.isEmpty() ? after : rows.get(rows.size() - 1).completionOrder();
        return new TileResults(results, nextAfter);
    }

    WorkerResponse registerWorker(String requestedName) {
        UUID token = UUID.randomUUID();
        String name = requestedName.strip();
        repository.insertWorker(token, name);
        return new WorkerResponse(name, token);
    }

    @Transactional
    public Optional<ClaimResponse> claim(UUID id, UUID workerToken) {
        Worker worker = requireWorker(workerToken);
        Job job = lockJob(id);
        long now = clock.millis();
        List<Tile> active = repository.activeTiles(id, workerToken, now);
        if (!active.isEmpty()) {
            Tile first = active.get(0);
            return Optional.of(claimResponse(job, first.leaseId(), first.leaseUntil(), active));
        }

        List<Tile> available = repository.availableTiles(id, now, batchSize(job, worker));
        if (available.isEmpty()) {
            return Optional.empty();
        }
        UUID leaseId = UUID.randomUUID();
        long expiresAt = now + leaseMillis;
        repository.assignTiles(id, workerToken, leaseId, expiresAt, now, available);
        return Optional.of(claimResponse(job, leaseId, expiresAt, available));
    }

    @Transactional
    public void submit(UUID id, int index, UUID workerToken, SubmitTileRequest request) {
        requireWorker(workerToken);
        Job job = lockJob(id);
        Tile tile = repository.lockTile(id, index).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Tile not found."));
        long now = clock.millis();
        boolean ownsLease = workerToken.equals(tile.workerToken()) && request.leaseId().equals(tile.leaseId());
        if (ownsLease && tile.completionOrder() > 0 && Arrays.equals(tile.iterations(), request.iterations())) {
            return;
        }
        if (!ownsLease || tile.completionOrder() > 0 || tile.leaseUntil() <= now) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This tile submission has no active lease.");
        }
        RenderSpec render = render(job);
        Mandelbrot.verify(render, Mandelbrot.region(render, index), request.iterations());
        repository.completeTile(job, tile, request.iterations(), request.elapsedMillis(), now);
    }

    private Worker requireWorker(UUID token) {
        if (token != null) {
            Optional<Worker> worker = repository.findWorker(token);
            if (worker.isPresent()) {
                return worker.get();
            }
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Supply a registered X-Worker-Token.");
    }

    private Job findJob(UUID id) {
        return repository.findJob(id).orElseThrow(ComputeService::jobNotFound);
    }

    private Job lockJob(UUID id) {
        return repository.lockJob(id).orElseThrow(ComputeService::jobNotFound);
    }

    private static ResponseStatusException jobNotFound() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Job not found.");
    }

    private static int batchSize(Job job, Worker worker) {
        if (job.schedulingMode() == SchedulingMode.FIXED) {
            return FIXED_BATCH_SIZE;
        }
        if (worker.averageTileMillis() == null) {
            return 1;
        }
        int size = (int) (TARGET_BATCH_MILLIS / worker.averageTileMillis());
        return Math.max(1, Math.min(size, MAX_BATCH_SIZE));
    }

    private static ClaimResponse claimResponse(Job job, UUID leaseId, long expiresAt, List<Tile> tiles) {
        RenderSpec render = render(job);
        return new ClaimResponse(leaseId, Instant.ofEpochMilli(expiresAt), render,
                tiles.stream().map(tile -> Mandelbrot.region(render, tile.index())).toList());
    }

    private static JobResponse response(Job job) {
        JobStatus status = JobStatus.QUEUED;
        if (job.finishedAt() != null) {
            status = JobStatus.COMPLETED;
        } else if (job.startedAt() != null) {
            status = JobStatus.RUNNING;
        }
        return new JobResponse(job.id(), render(job), job.schedulingMode(), status, job.totalTiles(),
                job.completedTiles(), job.reassignments(), Instant.ofEpochMilli(job.createdAt()),
                instant(job.startedAt()), instant(job.finishedAt()));
    }

    private static Instant instant(Long time) {
        return time == null ? null : Instant.ofEpochMilli(time);
    }

    private static RenderSpec render(Job job) {
        return Mandelbrot.renderSpec(job.width(), job.height(), job.maxIterations());
    }
}
