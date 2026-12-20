package com.santoge.compute.analysis;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;

import com.santoge.compute.analysis.AnalysisApi.CreateJobRequest;
import com.santoge.compute.analysis.AnalysisApi.Operation;
import com.santoge.compute.analysis.AnalysisApi.SchedulingMode;
import com.santoge.compute.analysis.AnalysisApi.WorkerProgress;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AnalysisRepository {

    private static final RowMapper<Dataset> DATASET = (row, number) -> new Dataset(
            row.getString("id"), row.getString("headers_json"), row.getInt("file_count"),
            row.getInt("row_count"), row.getInt("batch_count"), row.getLong("created_at"));

    private static final RowMapper<Job> JOB = (row, number) -> new Job(row.getString("id"),
            row.getString("dataset_id"), Operation.valueOf(row.getString("analysis_operation")),
            row.getString("value_column"), row.getString("group_column"),
            SchedulingMode.valueOf(row.getString("scheduling_mode")),
            row.getInt("row_count"), row.getInt("batch_count"), row.getInt("completed_batches"),
            row.getInt("processed_rows"), row.getInt("reassignments"), row.getLong("created_at"),
            row.getObject("started_at", Long.class), row.getObject("finished_at", Long.class));

    private static final RowMapper<Batch> BATCH = (row, number) -> new Batch(
            row.getInt("batch_id"), row.getInt("row_count"), row.getInt("attempts"),
            row.getString("worker_id"), row.getString("lease_id"), row.getLong("lease_until"),
            row.getString("result_json"));

    private final JdbcClient queries;
    private final JdbcTemplate jdbc;

    AnalysisRepository(JdbcClient queries, JdbcTemplate jdbc) {
        this.queries = queries;
        this.jdbc = jdbc;
    }

    void createDataset(String id, String owner, String headersJson, int fileCount, long now) {
        jdbc.update("""
                INSERT INTO analysis_datasets (id, owner_id, headers_json, file_count, row_count, batch_count, created_at)
                VALUES (?, ?, ?, ?, 0, 0, ?)
                """, id, owner, headersJson, fileCount, now);
    }

    void insertDatasetBatch(String id, int batchId, int rowCount, String rowsJson) {
        jdbc.update("""
                INSERT INTO analysis_dataset_batches (dataset_id, batch_id, row_count, rows_json) VALUES (?, ?, ?, ?)
                """, id, batchId, rowCount, rowsJson);
    }

    void finishDataset(String id, int rowCount, int batchCount) {
        jdbc.update("UPDATE analysis_datasets SET row_count = ?, batch_count = ? WHERE id = ?", rowCount, batchCount, id);
    }

    List<Dataset> datasets(String owner, int limit) {
        return queries.sql("""
                SELECT * FROM analysis_datasets WHERE owner_id = :owner ORDER BY created_at DESC, id LIMIT :limit
                """).param("owner", owner).param("limit", limit).query(DATASET).list();
    }

    Optional<Dataset> dataset(String id, String owner) {
        return queries.sql("SELECT * FROM analysis_datasets WHERE id = :id AND owner_id = :owner")
                .param("id", id).param("owner", owner).query(DATASET).optional();
    }

    String datasetHeaders(String id) {
        return queries.sql("SELECT headers_json FROM analysis_datasets WHERE id = :id")
                .param("id", id).query(String.class).single();
    }

    String datasetRows(String datasetId, int batchId) {
        return queries.sql("""
                SELECT rows_json FROM analysis_dataset_batches WHERE dataset_id = :dataset AND batch_id = :batch
                """).param("dataset", datasetId).param("batch", batchId).query(String.class).single();
    }

    void createJob(String id, String owner, Dataset dataset, CreateJobRequest request, long now) {
        jdbc.update("""
                INSERT INTO analysis_jobs
                (id, owner_id, dataset_id, analysis_operation, value_column, group_column, scheduling_mode,
                 row_count, batch_count, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, owner, dataset.id(), request.operation().name(), request.valueColumn(), request.groupBy(),
                request.schedulingMode().name(), dataset.rowCount(), dataset.batchCount(), now);
        jdbc.update("""
                INSERT INTO analysis_batches (job_id, batch_id, row_count)
                SELECT ?, batch_id, row_count FROM analysis_dataset_batches WHERE dataset_id = ?
                """, id, dataset.id());
    }

    Optional<Job> ownerJob(String id, String owner) {
        return queries.sql("SELECT * FROM analysis_jobs WHERE id = :id AND owner_id = :owner")
                .param("id", id).param("owner", owner).query(JOB).optional();
    }

    List<Job> ownerJobs(String owner, int limit) {
        return queries.sql("""
                SELECT * FROM analysis_jobs WHERE owner_id = :owner ORDER BY created_at DESC, id LIMIT :limit
                """).param("owner", owner).param("limit", limit).query(JOB).list();
    }

    Optional<Job> lockJob(String id) {
        return queries.sql("SELECT * FROM analysis_jobs WHERE id = :id FOR UPDATE")
                .param("id", id).query(JOB).optional();
    }

    Optional<Job> lockOwnerJob(String id, String owner) {
        return queries.sql("SELECT * FROM analysis_jobs WHERE id = :id AND owner_id = :owner FOR UPDATE")
                .param("id", id).param("owner", owner).query(JOB).optional();
    }

    void cancelJob(String id, long now) {
        jdbc.update("UPDATE analysis_jobs SET finished_at = ? WHERE id = ? AND finished_at IS NULL", now, id);
    }

    void insertInvite(String code, String id, long expiresAt) {
        jdbc.update("INSERT INTO analysis_worker_invites (code, job_id, expires_at) VALUES (?, ?, ?)",
                code, id, expiresAt);
    }

    Optional<Invite> lockInvite(String code) {
        return queries.sql("""
                SELECT job_id, expires_at, used_at FROM analysis_worker_invites WHERE code = :code FOR UPDATE
                """).param("code", code).query((row, number) -> new Invite(row.getString("job_id"),
                row.getLong("expires_at"), row.getObject("used_at", Long.class))).optional();
    }

    void createWorker(String code, String jobId, String workerId, String name, long now) {
        insertWorker(jobId, workerId, name);
        jdbc.update("UPDATE analysis_worker_invites SET used_at = ? WHERE code = ?", now, code);
    }

    void insertWorker(String jobId, String workerId, String name) {
        jdbc.update("INSERT INTO analysis_workers (id, job_id, name) VALUES (?, ?, ?)", workerId, jobId, name);
    }

    List<WorkerProgress> workers(String jobId) {
        return queries.sql("""
                SELECT id, name, completed_batches, processed_rows FROM analysis_workers WHERE job_id = :id
                ORDER BY completed_batches DESC, name, id
                """).param("id", jobId).query((row, number) -> new WorkerProgress(UUID.fromString(row.getString("id")),
                row.getString("name"), row.getInt("completed_batches"), row.getInt("processed_rows"))).list();
    }

    double averageBatchMillis(String jobId, String workerId) {
        return queries.sql("""
                SELECT COALESCE(average_batch_millis, 0) FROM analysis_workers WHERE id = :id AND job_id = :job
                """)
                .param("id", workerId).param("job", jobId).query(Double.class).single();
    }

    List<Batch> activeBatches(String jobId, String workerId, long now) {
        return queries.sql("""
                SELECT * FROM analysis_batches
                WHERE job_id = :job AND worker_id = :worker AND lease_until > :now AND result_json IS NULL
                ORDER BY batch_id FOR UPDATE
                """).param("job", jobId).param("worker", workerId).param("now", now).query(BATCH).list();
    }

    List<Batch> availableBatches(String jobId, long now, int limit) {
        return queries.sql("""
                SELECT * FROM analysis_batches
                WHERE job_id = :job AND result_json IS NULL AND (lease_until IS NULL OR lease_until <= :now)
                ORDER BY batch_id LIMIT :limit FOR UPDATE
                """).param("job", jobId).param("now", now).param("limit", limit).query(BATCH).list();
    }

    void assign(String jobId, String workerId, String lease, long expiresAt, long now, List<Batch> batches) {
        List<Object[]> assignments = batches.stream()
                .map(batch -> new Object[]{workerId, lease, expiresAt, jobId, batch.id()})
                .toList();
        jdbc.batchUpdate("""
                UPDATE analysis_batches SET worker_id = ?, lease_id = ?, lease_until = ?, attempts = attempts + 1
                WHERE job_id = ? AND batch_id = ?
                """, assignments);
        int reassignments = (int) batches.stream().filter(batch -> batch.attempts() > 0).count();
        jdbc.update("""
                UPDATE analysis_jobs SET started_at = COALESCE(started_at, ?), reassignments = reassignments + ?
                WHERE id = ?
                """, now, reassignments, jobId);
    }

    Optional<Batch> lockBatch(String jobId, int batchId) {
        return queries.sql("SELECT * FROM analysis_batches WHERE job_id = :job AND batch_id = :batch FOR UPDATE")
                .param("job", jobId).param("batch", batchId).query(BATCH).optional();
    }

    void accept(Job job, Batch batch, String result, int elapsedMillis, long now) {
        Long finishedAt = job.completedBatches() + 1 == job.batchCount() ? now : null;
        jdbc.update("UPDATE analysis_batches SET result_json = ? WHERE job_id = ? AND batch_id = ?",
                result, job.id(), batch.id());
        jdbc.update("""
                UPDATE analysis_jobs SET completed_batches = completed_batches + 1,
                    processed_rows = processed_rows + ?, finished_at = ?
                WHERE id = ?
                """, batch.rowCount(), finishedAt, job.id());
        jdbc.update("""
                UPDATE analysis_workers SET completed_batches = completed_batches + 1, processed_rows = processed_rows + ?,
                    average_batch_millis = COALESCE(average_batch_millis * 0.75 + ? * 0.25, ?)
                WHERE id = ?
                """, batch.rowCount(), elapsedMillis, elapsedMillis, batch.workerId());
    }

    Stream<String> results(String jobId) {
        return queries.sql("SELECT result_json FROM analysis_batches WHERE job_id = :job ORDER BY batch_id")
                .param("job", jobId).query(String.class).stream();
    }

    record Dataset(String id, String headersJson, int fileCount, int rowCount, int batchCount, long createdAt) {
    }

    record Job(String id, String datasetId, Operation operation, String valueColumn, String groupBy,
               SchedulingMode mode, int rowCount, int batchCount, int completedBatches, int processedRows,
               int reassignments, long createdAt, Long startedAt, Long finishedAt) {
        boolean cancelled() {
            // A job ends early only when its owner cancels it.
            return finishedAt != null && completedBatches < batchCount;
        }
    }

    record Invite(String jobId, long expiresAt, Long usedAt) {
    }

    record Batch(int id, int rowCount, int attempts, String workerId, String leaseId, long leaseUntil,
                 String resultJson) {
    }
}
