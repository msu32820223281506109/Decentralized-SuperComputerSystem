package com.santoge.compute.analysis;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import com.santoge.compute.analysis.AnalysisApi.DatasetResponse;
import com.santoge.compute.analysis.AnalysisRepository.Dataset;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
class TabularDatasets {

    private static final int BATCH_ROWS = 200;
    private static final int MAX_FILES = 5;
    private static final long MAX_UPLOAD_BYTES = 100L * 1024 * 1024;
    private static final int MAX_ROWS = 1_000_000;
    static final int MAX_COLUMNS = 128;
    private static final int MAX_FIELD_CHARS = 2048;
    private static final int MAX_ROW_CHARS = 8192;
    private static final TypeReference<List<String>> HEADERS = new TypeReference<>() {};

    private final AnalysisRepository repository;
    private final ObjectMapper json;
    private final Clock clock;

    TabularDatasets(AnalysisRepository repository, ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public DatasetResponse upload(String owner, List<MultipartFile> files) {
        checkFiles(files);
        Import dataset = new Import(owner, files.size());
        for (int fileIndex = 0; fileIndex < files.size(); fileIndex++) {
            try {
                TabularFiles.read(files.get(fileIndex), dataset::accept);
                dataset.finishFile();
            } catch (IOException | UncheckedIOException invalidFile) {
                throw badRequest("Could not read file " + (fileIndex + 1)
                        + ". Use UTF-8 for CSV and TSV, or an unencrypted Excel or ODS workbook.");
            }
        }
        return dataset.finish();
    }

    List<DatasetResponse> list(String owner, int limit) {
        return repository.datasets(owner, limit).stream().map(this::response).toList();
    }

    List<String> columns(String headersJson) {
        return json.readValue(headersJson, HEADERS);
    }

    private DatasetResponse response(Dataset dataset) {
        return new DatasetResponse(UUID.fromString(dataset.id()), columns(dataset.headersJson()), dataset.fileCount(),
                dataset.rowCount(), dataset.batchCount(), Instant.ofEpochMilli(dataset.createdAt()));
    }

    private static void checkFiles(List<MultipartFile> files) {
        if (files.isEmpty() || files.size() > MAX_FILES) {
            throw badRequest("Upload between 1 and 5 data files.");
        }
        if (files.stream().mapToLong(MultipartFile::getSize).sum() > MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Uploads can total up to 100 MiB.");
        }
        for (MultipartFile file : files) {
            if (file.isEmpty() || !TabularFiles.supports(file.getOriginalFilename())) {
                throw badRequest("Choose non-empty CSV, TSV, XLS, XLSX, XLSM, or ODS files.");
            }
        }
    }

    static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private final class Import {
        private final String id = UUID.randomUUID().toString();
        private final long createdAt = clock.millis();
        private final String owner;
        private final int fileCount;
        private final List<List<String>> batch = new ArrayList<>(BATCH_ROWS);
        private List<String> columns;
        private int[] indexes;
        private int totalRows;
        private int batchId;

        Import(String owner, int fileCount) {
            this.owner = owner;
            this.fileCount = fileCount;
        }

        void accept(List<String> fields) {
            if (indexes == null) {
                acceptHeaders(fields);
                return;
            }
            if (fields.size() > indexes.length) {
                throw badRequest("A row has more values than the header declares.");
            }
            if (++totalRows > MAX_ROWS) {
                throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "A dataset can have up to 1,000,000 rows.");
            }
            List<String> row = new ArrayList<>(indexes.length);
            int length = 0;
            for (int index : indexes) {
                String value = index < fields.size() ? fields.get(index) : "";
                length += value.length();
                if (value.length() > MAX_FIELD_CHARS || length > MAX_ROW_CHARS) {
                    throw badRequest("A data field or row exceeds the supported length.");
                }
                row.add(value);
            }
            batch.add(row);
            if (batch.size() == BATCH_ROWS) flush();
        }

        private void acceptHeaders(List<String> fields) {
            List<String> headers = fields.stream().map(String::trim).toList();
            if (headers.isEmpty() || headers.size() > MAX_COLUMNS
                    || new HashSet<>(headers).size() != headers.size()
                    || headers.stream().anyMatch(header -> header.isBlank() || header.length() > 128)) {
                throw badRequest("Each file needs between 1 and 128 unique, named columns in its first data row.");
            }
            if (columns == null) {
                columns = headers;
                repository.createDataset(id, owner, json.writeValueAsString(columns), fileCount, createdAt);
            } else if (headers.size() != columns.size() || !headers.containsAll(columns)) {
                throw badRequest("All files in one dataset must have the same column names.");
            }
            indexes = columns.stream().mapToInt(headers::indexOf).toArray();
        }

        void finishFile() {
            if (indexes == null) throw badRequest("Each file needs a header row.");
            flush();
            indexes = null;
        }

        private void flush() {
            if (!batch.isEmpty()) {
                repository.insertDatasetBatch(id, batchId++, batch.size(), json.writeValueAsString(batch));
                batch.clear();
            }
        }

        DatasetResponse finish() {
            if (totalRows == 0) throw badRequest("Upload at least one data row.");
            repository.finishDataset(id, totalRows, batchId);
            return new DatasetResponse(UUID.fromString(id), columns, fileCount, totalRows, batchId,
                    Instant.ofEpochMilli(createdAt));
        }
    }
}
