package com.santoge.compute.analysis;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import com.santoge.compute.analysis.AnalysisApi.ClaimResponse;
import com.santoge.compute.analysis.AnalysisApi.ClaimStatus;
import com.santoge.compute.analysis.AnalysisApi.PoolClaimResponse;
import com.santoge.compute.analysis.AnalysisApi.PoolEnrollmentResponse;
import com.santoge.compute.analysis.AnalysisApi.PoolInviteResponse;
import com.santoge.compute.analysis.AnalysisApi.PoolStatus;
import com.santoge.compute.analysis.AnalysisApi.PoolWorkerStatus;
import com.santoge.compute.analysis.AnalysisApi.SubmitResultRequest;
import com.santoge.compute.analysis.AnalysisApi.TokenResponse;
import com.santoge.compute.analysis.AnalysisApi.WorkerSessionRequest;
import com.santoge.compute.analysis.AnalysisRepository.Job;
import com.santoge.compute.analysis.WorkerPoolRepository.Invite;
import com.santoge.compute.analysis.WorkerPoolRepository.Worker;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
class WorkerPoolService {

    private static final Duration INVITE_LIFETIME = Duration.ofMinutes(5);
    private static final PoolClaimResponse WAITING = new PoolClaimResponse(null,
            new ClaimResponse(ClaimStatus.WAITING, null, null, null, List.of()));

    private final WorkerPoolRepository pool;
    private final AnalysisRepository jobs;
    private final AnalysisService analysis;
    private final AnalysisTokens tokens;
    private final Clock clock;
    private final long onlineMillis;
    private final SecureRandom random = new SecureRandom();

    WorkerPoolService(WorkerPoolRepository pool, AnalysisRepository jobs, AnalysisService analysis,
                      AnalysisTokens tokens, Clock clock, @Value("${analysis.pool.online-seconds}") int onlineSeconds) {
        if (onlineSeconds < 1) {
            throw new IllegalArgumentException("The worker pool online window must be positive.");
        }
        this.pool = pool;
        this.jobs = jobs;
        this.analysis = analysis;
        this.tokens = tokens;
        this.clock = clock;
        this.onlineMillis = Duration.ofSeconds(onlineSeconds).toMillis();
    }

    PoolInviteResponse invite(String owner) {
        UUID code = UUID.randomUUID();
        long expiresAt = clock.millis() + INVITE_LIFETIME.toMillis();
        pool.insertInvite(code.toString(), owner, expiresAt);
        return new PoolInviteResponse(code, Instant.ofEpochMilli(expiresAt));
    }

    @Transactional
    public PoolEnrollmentResponse enroll(WorkerSessionRequest request) {
        String code = request.code().toString();
        Invite invite = pool.lockInvite(code).orElseThrow(WorkerPoolService::invalidInvite);
        long now = clock.millis();
        if (invite.usedAt() != null || invite.expiresAt() <= now) {
            throw invalidInvite();
        }
        UUID id = UUID.randomUUID();
        byte[] keyBytes = new byte[32];
        random.nextBytes(keyBytes);
        String key = Base64.getUrlEncoder().withoutPadding().encodeToString(keyBytes);
        pool.enroll(code, id.toString(), invite.owner(), request.name().strip(), hash(key), now);
        TokenResponse token = tokens.poolWorker(id.toString(), invite.owner());
        return new PoolEnrollmentResponse(id, key, token.accessToken(), token.tokenType(), token.expiresAt());
    }

    TokenResponse renew(String renewalKey) {
        Worker worker = pool.workerByKey(hash(renewalKey)).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.UNAUTHORIZED, "The worker renewal key is invalid or revoked."));
        return tokens.poolWorker(worker.id(), worker.owner());
    }

    PoolStatus status(String owner) {
        long cutoff = clock.millis() - onlineMillis;
        List<PoolWorkerStatus> workers = pool.workers(owner).stream()
                .map(worker -> new PoolWorkerStatus(UUID.fromString(worker.id()), worker.name(),
                        Instant.ofEpochMilli(worker.lastSeenAt()), worker.lastSeenAt() >= cutoff))
                .toList();
        return new PoolStatus(workers.stream().filter(PoolWorkerStatus::online).count(), workers);
    }

    void disable(String owner, UUID worker) {
        if (pool.disable(worker.toString(), owner, clock.millis()) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Active pool worker not found.");
        }
    }

    @Transactional
    public PoolClaimResponse claim(String owner, String workerId) {
        Worker worker = lockWorker(owner, workerId);
        long now = clock.millis();
        pool.touch(workerId, now);
        String selected = pool.activeJob(workerId, now).or(() -> pool.nextJob(owner, now)).orElse(null);
        if (selected == null) {
            return WAITING;
        }

        // Lock the job before inserting a worker record that references it.
        Job job = jobs.lockJob(selected).orElse(null);
        if (job == null || job.finishedAt() != null) {
            return WAITING;
        }
        String jobWorker = pool.jobWorker(workerId, job.id()).orElseGet(() -> linkToJob(worker, job.id()));
        ClaimResponse claim = analysis.claimLockedJob(job, jobWorker);
        return claim.status() == ClaimStatus.WORK
                ? new PoolClaimResponse(UUID.fromString(job.id()), claim)
                : WAITING;
    }

    @Transactional
    public void submit(String owner, String workerId, UUID jobId, int batchId, SubmitResultRequest result) {
        lockWorker(owner, workerId);
        String jobWorker = pool.jobWorker(workerId, jobId.toString()).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.FORBIDDEN, "This pool worker has no assignment for the job."));
        analysis.submit(jobId, batchId, jobWorker, result);
        pool.touch(workerId, clock.millis());
    }

    private Worker lockWorker(String owner, String id) {
        return pool.lockWorker(id, owner).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.FORBIDDEN, "This device is not enrolled in the worker pool."));
    }

    private String linkToJob(Worker worker, String jobId) {
        String jobWorker = UUID.randomUUID().toString();
        jobs.insertWorker(jobId, jobWorker, worker.name());
        pool.linkWorker(worker.id(), jobId, jobWorker);
        return jobWorker;
    }

    private static String hash(String key) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable.", failure);
        }
    }

    private static ResponseStatusException invalidInvite() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "The pool invite is invalid, expired, or already used.");
    }
}
