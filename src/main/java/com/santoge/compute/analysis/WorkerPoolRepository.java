package com.santoge.compute.analysis;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class WorkerPoolRepository {

    private static final RowMapper<Worker> WORKER = (row, number) -> new Worker(
            row.getString("id"), row.getString("owner_id"), row.getString("name"), row.getLong("last_seen_at"));

    private final JdbcClient queries;
    private final JdbcTemplate jdbc;

    WorkerPoolRepository(JdbcClient queries, JdbcTemplate jdbc) {
        this.queries = queries;
        this.jdbc = jdbc;
    }

    void insertInvite(String code, String owner, long expiresAt) {
        jdbc.update("INSERT INTO analysis_pool_invites (code, owner_id, expires_at) VALUES (?, ?, ?)",
                code, owner, expiresAt);
    }

    Optional<Invite> lockInvite(String code) {
        return queries.sql("""
                SELECT owner_id, expires_at, used_at FROM analysis_pool_invites WHERE code = :code FOR UPDATE
                """).param("code", code).query((row, number) -> new Invite(row.getString("owner_id"),
                row.getLong("expires_at"), row.getObject("used_at", Long.class))).optional();
    }

    void enroll(String code, String id, String owner, String name, String renewalHash, long now) {
        jdbc.update("""
                INSERT INTO analysis_pool_workers (id, owner_id, name, renewal_hash, last_seen_at)
                VALUES (?, ?, ?, ?, ?)
                """, id, owner, name, renewalHash, now);
        jdbc.update("UPDATE analysis_pool_invites SET used_at = ? WHERE code = ?", now, code);
    }

    Optional<Worker> workerByKey(String renewalHash) {
        return queries.sql("""
                SELECT id, owner_id, name, last_seen_at FROM analysis_pool_workers
                WHERE renewal_hash = :hash AND disabled_at IS NULL
                """).param("hash", renewalHash).query(WORKER).optional();
    }

    Optional<Worker> lockWorker(String id, String owner) {
        return queries.sql("""
                SELECT id, owner_id, name, last_seen_at FROM analysis_pool_workers
                WHERE id = :id AND owner_id = :owner AND disabled_at IS NULL FOR UPDATE
                """).param("id", id).param("owner", owner).query(WORKER).optional();
    }

    List<Worker> workers(String owner) {
        return queries.sql("""
                SELECT id, owner_id, name, last_seen_at FROM analysis_pool_workers
                WHERE owner_id = :owner AND disabled_at IS NULL ORDER BY last_seen_at DESC, id
                """).param("owner", owner).query(WORKER).list();
    }

    int disable(String id, String owner, long now) {
        return jdbc.update("""
                UPDATE analysis_pool_workers SET disabled_at = ?
                WHERE id = ? AND owner_id = ? AND disabled_at IS NULL
                """, now, id, owner);
    }

    void touch(String id, long now) {
        jdbc.update("UPDATE analysis_pool_workers SET last_seen_at = ? WHERE id = ?", now, id);
    }

    Optional<String> activeJob(String poolWorker, long now) {
        return queries.sql("""
                SELECT membership.job_id FROM analysis_pool_job_workers membership
                JOIN analysis_jobs job ON job.id = membership.job_id
                JOIN analysis_batches batch ON batch.job_id = membership.job_id
                    AND batch.worker_id = membership.job_worker_id
                WHERE membership.pool_worker_id = :worker AND batch.lease_until > :now
                    AND batch.result_json IS NULL AND job.finished_at IS NULL
                ORDER BY batch.lease_until, membership.job_id LIMIT 1
                """).param("worker", poolWorker).param("now", now).query(String.class).optional();
    }

    Optional<String> nextJob(String owner, long now) {
        return queries.sql("""
                SELECT job.id FROM analysis_jobs job
                WHERE job.owner_id = :owner AND job.finished_at IS NULL
                    AND EXISTS (
                        SELECT 1 FROM analysis_batches batch
                        WHERE batch.job_id = job.id AND batch.result_json IS NULL
                            AND (batch.lease_until IS NULL OR batch.lease_until <= :now)
                    )
                ORDER BY job.created_at, job.id LIMIT 1
                """).param("owner", owner).param("now", now).query(String.class).optional();
    }

    Optional<String> jobWorker(String poolWorker, String job) {
        return queries.sql("""
                SELECT job_worker_id FROM analysis_pool_job_workers WHERE pool_worker_id = :worker AND job_id = :job
                """).param("worker", poolWorker).param("job", job).query(String.class).optional();
    }

    void linkWorker(String poolWorker, String job, String jobWorker) {
        jdbc.update("""
                INSERT INTO analysis_pool_job_workers (pool_worker_id, job_id, job_worker_id) VALUES (?, ?, ?)
                """, poolWorker, job, jobWorker);
    }

    record Invite(String owner, long expiresAt, Long usedAt) {
    }

    record Worker(String id, String owner, String name, long lastSeenAt) {
    }
}
