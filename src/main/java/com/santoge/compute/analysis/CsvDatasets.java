package com.santoge.compute.analysis;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.santoge.compute.analysis.AnalysisApi.DatasetResponse;
import com.santoge.compute.analysis.AnalysisRepository.Dataset;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.apache.commons.csv.DuplicateHeaderMode;
import org.apache.commons.io.input.BOMInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
class CsvDatasets {

    private static final int BATCH_ROWS = 200;
    private static final int MAX_FILES = 5;
    private static final long MAX_UPLOAD_BYTES = 10L * 1024 * 1024;
    private static final int MAX_ROWS = 100000;
    private static final int MAX_COLUMNS = 128;
    private static final int MAX_FIELD_CHARS = 2048;
    private static final int MAX_ROW_CHARS = 8192;
    private static final CSVFormat CSV = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true)
            .setIgnoreEmptyLines(true).setTrim(true).setAllowMissingColumnNames(false)
            .setDuplicateHeaderMode(DuplicateHeaderMode.DISALLOW).get();
    private static final TypeReference<List<String>> HEADERS = new TypeReference<>() {};

    private final AnalysisRepository repository;
    private final ObjectMapper json;
    private final Clock clock;

    CsvDatasets(AnalysisRepository repository, ObjectMapper json, Clock clock) {
        this.repository = repository;
        this.json = json;
        this.clock = clock;
    }

    @Transactional
    public DatasetResponse upload(String owner, List<MultipartFile> files) {
        checkFiles(files);
        String id = UUID.randomUUID().toString();
        long createdAt = clock.millis();
        List<String> columns = List.of();
        int totalRows = 0;
        int batchId = 0;
        for (int fileIndex = 0; fileIndex < files.size(); fileIndex++) {
            MultipartFile file = files.get(fileIndex);
            try (BOMInputStream stream = BOMInputStream.builder().setInputStream(file.getInputStream()).get();
                 InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8.newDecoder()
                         .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT));
                 CSVParser parser = CSV.parse(reader)) {
                List<String> headers = parser.getHeaderNames();
                if (headers.isEmpty() || headers.size() > MAX_COLUMNS
                        || headers.stream().anyMatch(header -> header.isBlank() || header.length() > 128)) {
                    throw badRequest("Each CSV needs between 1 and 128 named columns.");
                }
                if (fileIndex == 0) {
                    columns = List.copyOf(headers);
                    repository.createDataset(id, owner, json.writeValueAsString(columns), files.size(), createdAt);
                } else if (headers.size() != columns.size() || !headers.containsAll(columns)) {
                    throw badRequest("All CSV files in one dataset must have the same column names.");
                }
                List<List<String>> batch = new ArrayList<>(BATCH_ROWS);
                for (CSVRecord record : parser) {
                    if (++totalRows > MAX_ROWS) {
                        throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "A dataset can have up to 100000 rows.");
                    }
                    batch.add(readRow(record, columns));
                    if (batch.size() == BATCH_ROWS) {
                        repository.insertDatasetBatch(id, batchId++, batch.size(), json.writeValueAsString(batch));
                        batch.clear();
                    }
                }
                if (!batch.isEmpty()) {
                    repository.insertDatasetBatch(id, batchId++, batch.size(), json.writeValueAsString(batch));
                }
            } catch (IOException | UncheckedIOException | IllegalArgumentException invalidCsv) {
                throw badRequest("Invalid UTF-8 CSV in file " + (fileIndex + 1) + ".");
            }
        }
        if (totalRows == 0) {
            throw badRequest("Upload at least one data row.");
        }
        repository.finishDataset(id, totalRows, batchId);
        return new DatasetResponse(UUID.fromString(id), columns, files.size(), totalRows, batchId,
                Instant.ofEpochMilli(createdAt));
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

    private static List<String> readRow(CSVRecord record, List<String> columns) {
        if (!record.isConsistent()) {
            throw badRequest("Row " + record.getRecordNumber() + " has the wrong number of columns.");
        }
        List<String> row = columns.stream().map(record::get).toList();
        if (row.stream().anyMatch(value -> value.length() > MAX_FIELD_CHARS)
                || row.stream().mapToInt(String::length).sum() > MAX_ROW_CHARS) {
            throw badRequest("A CSV field or row exceeds the supported length.");
        }
        return row;
    }

    private static void checkFiles(List<MultipartFile> files) {
        if (files.isEmpty() || files.size() > MAX_FILES) {
            throw badRequest("Upload between 1 and 5 CSV files.");
        }
        if (files.stream().mapToLong(MultipartFile::getSize).sum() > MAX_UPLOAD_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "CSV uploads can total up to 10 MiB.");
        }
        for (MultipartFile file : files) {
            String name = file.getOriginalFilename();
            if (file.isEmpty() || name == null || !name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
                throw badRequest("Each file must be a non-empty .csv file.");
            }
        }
    }

    private static ResponseStatusException badRequest(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }
}
