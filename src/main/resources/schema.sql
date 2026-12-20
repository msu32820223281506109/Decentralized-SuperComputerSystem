CREATE TABLE IF NOT EXISTS compute_jobs (
    id VARCHAR(36) PRIMARY KEY,
    width INT NOT NULL,
    height INT NOT NULL,
    max_iterations INT NOT NULL,
    scheduling_mode VARCHAR(8) NOT NULL,
    total_tiles INT NOT NULL,
    completed_tiles INT NOT NULL DEFAULT 0,
    reassignments INT NOT NULL DEFAULT 0,
    created_at BIGINT NOT NULL,
    started_at BIGINT,
    finished_at BIGINT
);

CREATE TABLE IF NOT EXISTS compute_workers (
    token VARCHAR(36) PRIMARY KEY,
    name VARCHAR(60) NOT NULL,
    average_tile_millis DOUBLE PRECISION
);

CREATE TABLE IF NOT EXISTS compute_tiles (
    job_id VARCHAR(36) NOT NULL,
    tile_index INT NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    worker_token VARCHAR(36),
    lease_id VARCHAR(36),
    lease_until BIGINT,
    completion_order INT,
    iterations VARBINARY(2048),
    PRIMARY KEY (job_id, tile_index)
);
