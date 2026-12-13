CREATE TABLE IF NOT EXISTS analysis_datasets (
    id VARCHAR(36) PRIMARY KEY,
    owner_id VARCHAR(128) NOT NULL,
    headers_json TEXT NOT NULL,
    file_count INT NOT NULL,
    row_count INT NOT NULL,
    batch_count INT NOT NULL,
    created_at BIGINT NOT NULL
);

CREATE TABLE IF NOT EXISTS analysis_dataset_batches (
    dataset_id VARCHAR(36) NOT NULL,
    batch_id INT NOT NULL,
    row_count INT NOT NULL,
    rows_json MEDIUMTEXT NOT NULL,
    PRIMARY KEY (dataset_id, batch_id),
    FOREIGN KEY (dataset_id) REFERENCES analysis_datasets(id)
);

CREATE TABLE IF NOT EXISTS analysis_jobs (
    id VARCHAR(36) PRIMARY KEY,
    owner_id VARCHAR(128) NOT NULL,
    dataset_id VARCHAR(36) NOT NULL,
    analysis_operation VARCHAR(8) NOT NULL,
    value_column VARCHAR(128),
    group_column VARCHAR(128),
    scheduling_mode VARCHAR(8) NOT NULL,
    row_count INT NOT NULL,
    batch_count INT NOT NULL,
    completed_batches INT NOT NULL DEFAULT 0,
    processed_rows INT NOT NULL DEFAULT 0,
    reassignments INT NOT NULL DEFAULT 0,
    created_at BIGINT NOT NULL,
    started_at BIGINT,
    finished_at BIGINT,
    FOREIGN KEY (dataset_id) REFERENCES analysis_datasets(id)
);

CREATE TABLE IF NOT EXISTS analysis_worker_invites (
    code VARCHAR(36) PRIMARY KEY,
    job_id VARCHAR(36) NOT NULL,
    expires_at BIGINT NOT NULL,
    used_at BIGINT,
    FOREIGN KEY (job_id) REFERENCES analysis_jobs(id)
);

CREATE TABLE IF NOT EXISTS analysis_workers (
    id VARCHAR(36) PRIMARY KEY,
    job_id VARCHAR(36) NOT NULL,
    name VARCHAR(60) NOT NULL,
    average_batch_millis DOUBLE PRECISION,
    completed_batches INT NOT NULL DEFAULT 0,
    processed_rows INT NOT NULL DEFAULT 0,
    FOREIGN KEY (job_id) REFERENCES analysis_jobs(id)
);

CREATE TABLE IF NOT EXISTS analysis_batches (
    job_id VARCHAR(36) NOT NULL,
    batch_id INT NOT NULL,
    row_count INT NOT NULL,
    attempts INT NOT NULL DEFAULT 0,
    worker_id VARCHAR(36),
    lease_id VARCHAR(36),
    lease_until BIGINT,
    result_json MEDIUMTEXT,
    PRIMARY KEY (job_id, batch_id),
    FOREIGN KEY (job_id) REFERENCES analysis_jobs(id),
    FOREIGN KEY (worker_id) REFERENCES analysis_workers(id)
);
