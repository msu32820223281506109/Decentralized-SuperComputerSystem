package com.santoge.compute;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import com.santoge.compute.ComputeApi.CreateJobRequest;
import com.santoge.compute.ComputeApi.SchedulingMode;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class ComputeRepository {

    private static final RowMapper<Job> JOB_MAPPER = (row, number) -> new Job(
            UUID.fromString(row.getString("id")), row.getInt("width"), row.getInt("height"),
            row.getInt("max_iterations"), SchedulingMode.valueOf(row.getString("scheduling_mode")),
            row.getInt("total_tiles"), row.getInt("completed_tiles"), row.getInt("reassignments"),
            row.getLong("created_at"), row.getObject("started_at", Long.class),
            row.getObject("finished_at", Long.class));

    private static final RowMapper<Tile> TILE_MAPPER = (row, number) -> new Tile(
            row.getInt("tile_index"), row.getInt("attempts"), nullableUuid(row, "worker_token"),
            nullableUuid(row, "lease_id"), row.getLong("lease_until"),
            row.getInt("completion_order"), row.getBytes("iterations"));

    private final JdbcTemplate jdbc;
    private final JdbcClient queries;

    ComputeRepository(JdbcTemplate jdbc, JdbcClient queries) {
        this.jdbc = jdbc;
        this.queries = queries;
    }

    Job insertJob(UUID jobId, CreateJobRequest job, int totalTiles, long now) {
        String id = jobId.toString();
        jdbc.update("""
                INSERT INTO compute_jobs (id, width, height, max_iterations, scheduling_mode, total_tiles, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, job.width(), job.height(), job.maxIterations(), job.schedulingMode().name(), totalTiles, now);
        List<Object[]> tiles = IntStream.range(0, totalTiles)
                .mapToObj(index -> new Object[]{id, index})
                .toList();
        jdbc.batchUpdate("INSERT INTO compute_tiles (job_id, tile_index) VALUES (?, ?)", tiles);
        return new Job(jobId, job.width(), job.height(), job.maxIterations(), job.schedulingMode(),
                totalTiles, 0, 0, now, null, null);
    }

    List<Job> recentJobs(int limit) {
        return queries.sql("SELECT * FROM compute_jobs ORDER BY created_at DESC, id LIMIT :limit")
                .param("limit", limit).query(JOB_MAPPER).list();
    }

    Optional<Job> findJob(UUID id) {
        return queries.sql("SELECT * FROM compute_jobs WHERE id = :id")
                .param("id", id.toString()).query(JOB_MAPPER).optional();
    }

    Optional<Job> lockJob(UUID id) {
        return queries.sql("SELECT * FROM compute_jobs WHERE id = :id FOR UPDATE")
                .param("id", id.toString()).query(JOB_MAPPER).optional();
    }

    void insertWorker(UUID token, String name) {
        jdbc.update("INSERT INTO compute_workers (token, name) VALUES (?, ?)", token.toString(), name);
    }

    Optional<Worker> findWorker(UUID token) {
        return queries.sql("SELECT average_tile_millis FROM compute_workers WHERE token = :token")
                .param("token", token.toString())
                .query((row, number) -> new Worker(row.getObject("average_tile_millis", Double.class))).optional();
    }

    List<Tile> activeTiles(UUID jobId, UUID workerToken, long now) {
        return queries.sql("""
                SELECT * FROM compute_tiles
                WHERE job_id = :job AND worker_token = :worker AND lease_until > :now AND completion_order IS NULL
                ORDER BY tile_index FOR UPDATE
                """)
                .param("job", jobId.toString()).param("worker", workerToken.toString()).param("now", now)
                .query(TILE_MAPPER).list();
    }

    List<Tile> availableTiles(UUID jobId, long now, int limit) {
        return queries.sql("""
                SELECT * FROM compute_tiles
                WHERE job_id = :job AND completion_order IS NULL AND (lease_until IS NULL OR lease_until <= :now)
                ORDER BY tile_index LIMIT :limit FOR UPDATE
                """)
                .param("job", jobId.toString()).param("now", now).param("limit", limit)
                .query(TILE_MAPPER).list();
    }

    void assignTiles(UUID jobId, UUID worker, UUID lease, long expiresAt, long now, List<Tile> tiles) {
        String id = jobId.toString();
        List<Object[]> assignments = tiles.stream()
                .map(tile -> new Object[]{worker.toString(), lease.toString(), expiresAt, id, tile.index()})
                .toList();
        jdbc.batchUpdate("""
                UPDATE compute_tiles SET worker_token = ?, lease_id = ?, lease_until = ?, attempts = attempts + 1
                WHERE job_id = ? AND tile_index = ?
                """, assignments);
        int reassignments = (int) tiles.stream().filter(tile -> tile.attempts() > 0).count();
        jdbc.update("""
                UPDATE compute_jobs SET started_at = COALESCE(started_at, ?), reassignments = reassignments + ?
                WHERE id = ?
                """, now, reassignments, id);
    }

    Optional<Tile> lockTile(UUID jobId, int index) {
        return queries.sql("SELECT * FROM compute_tiles WHERE job_id = :job AND tile_index = :index FOR UPDATE")
                .param("job", jobId.toString()).param("index", index).query(TILE_MAPPER).optional();
    }

    void completeTile(Job job, Tile tile, byte[] iterations, int elapsedMillis, long now) {
        int completed = job.completedTiles() + 1;
        Long finishedAt = completed == job.totalTiles() ? now : null;
        String id = job.id().toString();
        jdbc.update("""
                UPDATE compute_tiles SET completion_order = ?, iterations = ? WHERE job_id = ? AND tile_index = ?
                """, completed, iterations, id, tile.index());
        jdbc.update("UPDATE compute_jobs SET completed_tiles = ?, finished_at = ? WHERE id = ?",
                completed, finishedAt, id);
        jdbc.update("""
                UPDATE compute_workers
                SET average_tile_millis = COALESCE(average_tile_millis * 0.75 + ? * 0.25, ?)
                WHERE token = ?
                """, elapsedMillis, elapsedMillis, tile.workerToken().toString());
    }

    List<CompletedTile> completedTiles(UUID jobId, int after, int limit) {
        return queries.sql("""
                SELECT t.tile_index, t.completion_order, t.iterations, w.name
                FROM compute_tiles t JOIN compute_workers w ON w.token = t.worker_token
                WHERE t.job_id = :job AND t.completion_order > :after
                ORDER BY t.completion_order LIMIT :limit
                """)
                .param("job", jobId.toString()).param("after", after).param("limit", limit)
                .query((row, number) -> new CompletedTile(row.getInt("tile_index"), row.getInt("completion_order"),
                        row.getBytes("iterations"), row.getString("name"))).list();
    }

    private static UUID nullableUuid(ResultSet row, String column) throws SQLException {
        String value = row.getString(column);
        return value == null ? null : UUID.fromString(value);
    }

    record Job(UUID id, int width, int height, int maxIterations, SchedulingMode schedulingMode, int totalTiles,
               int completedTiles, int reassignments, long createdAt, Long startedAt, Long finishedAt) {
    }

    record Worker(Double averageTileMillis) {
    }

    record Tile(int index, int attempts, UUID workerToken, UUID leaseId, long leaseUntil, int completionOrder,
                byte[] iterations) {
    }

    record CompletedTile(int index, int completionOrder, byte[] iterations, String workerName) {
    }
}
