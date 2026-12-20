package com.santoge.compute;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbookType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:analysis-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "analysis.owner.username=owner",
        "analysis.owner.password=analysis-test-owner",
        "analysis.jwt.minutes=30",
        "analysis.rate.login=5",
        "analysis.lease-seconds=15",
        "analysis.pool.online-seconds=45"
})
class AnalysisApiTest {

    private static final String API = "/api/v1/analysis";
    private static final String LOGIN = API + "/auth/login";
    private static final String DATASETS = API + "/datasets";
    private static final String JOBS = API + "/jobs";
    private static final String POOL = API + "/worker-pool";
    private final HttpClient http = HttpClient.newHttpClient();

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private TestClock clock;

    private String owner;

    @BeforeEach
    void login() throws Exception {
        clock.advance(Duration.ofMinutes(1));
        signInOwner();
    }

    private void signInOwner() throws Exception {
        owner = expect(send("POST", LOGIN, null,
                Map.of("username", "owner", "password", "analysis-test-owner")), 200).path("accessToken").asString();
    }

    @Test
    void swaggerDocumentsTheBearerContractAndTokenExpiryIsEnforced() throws Exception {
        JsonNode spec = expect(send("GET", "/v3/api-docs", null, null), 200);
        assertThat(spec.path("components").path("securitySchemes").path("analysisBearer").path("scheme").asString())
                .isEqualTo("bearer");
        assertThat(spec.path("paths").properties()).isNotEmpty()
                .allSatisfy(path -> assertThat(path.getKey()).startsWith(API + "/"));
        JsonNode upload = spec.path("paths").path(DATASETS).path("post");
        assertThat(upload.path("security").get(0).has("analysisBearer")).isTrue();
        JsonNode fileSchema = upload.path("requestBody").path("content").path("multipart/form-data").path("schema");
        assertThat(fileSchema.toString()).contains("files", "binary");
        assertThat(spec.path("paths").path(LOGIN).path("post").has("security")).isFalse();
        expect(send("GET", DATASETS, null, null), 401);
        expect(send("GET", DATASETS, owner, null), 200);
        clock.advance(Duration.ofMinutes(30));
        expect(send("GET", DATASETS, owner, null), 401);
    }

    @Test
    void loginThrottlingReturnsRetryAfter() throws Exception {
        Map<String, String> wrong = Map.of("username", "owner", "password", "incorrect");
        for (int attempt = 0; attempt < 4; attempt++) {
            expect(send("POST", LOGIN, null, wrong), 401);
        }
        HttpResponse<String> limited = send("POST", LOGIN, null, wrong);
        expect(limited, 429);
        assertThat(limited.headers().firstValue("Retry-After")).contains("60");
    }

    @Test
    void batchClaimsAndSubmissionsContinuePastThePreviousWorkerLimit() throws Exception {
        String token = enroll("Batch worker").path("accessToken").asString();
        String job = job(expect(upload("amount\n10\n"), 201), "SUM", "amount", null);
        JsonNode lease = poolClaim(token).path("claim");
        List<Part> results = List.of(group(null, 1, 1, "10"));

        for (int request = 0; request < 181; request++) {
            submit(job, token, lease, results, 204);
            assertThat(poolClaim(token).path("claim").path("status").asString()).isEqualTo("WAITING");
        }
        assertThat(expect(send("GET", job + "/results", owner, null), 200).path("totalRows").asInt()).isEqualTo(1);
    }

    @Test
    void twoWorkersCombineCsvsWithQuotedFieldsAndDifferentHeaderOrder() throws Exception {
        JsonNode dataset = expect(upload("\uFEFFproduct,amount\r\n\"Desk, oak\",40.00\r\n\"Desk, oak\",20\r\nNotebook,\r\n",
                "amount,product\r\n90,\"Desk, oak\"\r\ninvalid,Notebook\r\n"), 201);
        assertThat(dataset.path("rowCount").asInt()).isEqualTo(5);
        assertThat(dataset.path("batchCount").asInt()).isEqualTo(2);
        String job = job(dataset, "AVERAGE", "amount", "product");

        String first = worker(job, "Laptop");
        String second = worker(job, "Phone");
        expect(send("GET", job, first, null), 403);
        expect(send("POST", JOBS + "/" + UUID.randomUUID() + "/claims", first, null), 403);
        expect(send("GET", job + "/results", owner, null), 409);

        JsonNode firstClaim = expect(send("POST", job + "/claims", first, null), 200);
        JsonNode secondClaim = expect(send("POST", job + "/claims", second, null), 200);
        assertThat(firstClaim.path("batches").get(0).path("rows").get(0).path("group").asString()).isEqualTo("Desk, oak");
        assertThat(firstClaim.path("batches").get(0).path("rows").get(0).path("value").asString()).isEqualTo("40.00");
        assertThat(secondClaim.path("batches").get(0).path("rows").get(1).path("value").asString()).isEqualTo("invalid");
        assertThat(firstClaim.path("leaseId")).isNotEqualTo(secondClaim.path("leaseId"));

        submit(job, first, firstClaim, List.of(group("Desk, oak", 2, 2, "60.00"), group("Notebook", 1, 0, "0")), 204);
        submit(job, first, firstClaim, List.of(group("Notebook", 1, 0, "0.0"), group("Desk, oak", 2, 2, "60")), 204);
        submit(job, second, secondClaim, List.of(group("Desk, oak", 1, 1, "90"), group("Notebook", 1, 0, "0")), 204);
        assertThat(expect(send("POST", job + "/claims", second, null), 200).path("status").asString())
                .isEqualTo("COMPLETED");
        JsonNode report = expect(send("GET", job + "/results", owner, null), 200);
        assertThat(report.path("totalRows").asInt()).isEqualTo(5);
        assertThat(report.path("skippedNumericRows").asInt()).isEqualTo(2);
        assertThat(report.path("groups").get(0).path("value").asString()).isEqualTo("50");
        assertThat(report.path("groups").get(1).path("value").isNull()).isTrue();
        JsonNode status = expect(send("GET", job, owner, null), 200);
        assertThat(status.path("processedRows").asInt()).isEqualTo(5);
        assertThat(status.path("workers").size()).isEqualTo(2);
    }

    @Test
    void recoversExpiredBatchesAndRejectsAnOldLease() throws Exception {
        JsonNode dataset = expect(upload("amount\n10\n"), 201);
        String job = job(dataset, "SUM", "amount", null);
        String disconnected = worker(job, "Phone");
        String remaining = worker(job, "Laptop");
        JsonNode oldClaim = expect(send("POST", job + "/claims", disconnected, null), 200);
        assertThat(expect(send("POST", job + "/claims", remaining, null), 200).path("status").asString())
                .isEqualTo("WAITING");
        clock.advance(Duration.ofSeconds(15));
        List<Part> result = List.of(group(null, 1, 1, "10"));
        submit(job, disconnected, oldClaim, result, 409);
        JsonNode replacement = expect(send("POST", job + "/claims", remaining, null), 200);
        assertThat(replacement.path("leaseId")).isNotEqualTo(oldClaim.path("leaseId"));
        submit(job, remaining, replacement, List.of(group(null, 2, 1, "10")), 400);
        submit(job, remaining, replacement, result, 204);
        assertThat(expect(send("GET", job, owner, null), 200).path("reassignments").asInt()).isEqualTo(1);
        assertThat(expect(send("GET", job + "/results", owner, null), 200).path("groups").get(0).path("value").asString())
                .isEqualTo("10");
    }

    @Test
    void rejectsASecondCsvWithDifferentColumnsWithoutSavingAPartialDataset() throws Exception {
        int before = expect(send("GET", DATASETS, owner, null), 200).size();
        expect(upload("amount\n10\n", "product\nLaptop\n"), 400);
        assertThat(expect(send("GET", DATASETS, owner, null), 200).size()).isEqualTo(before);
    }

    @Test
    void importsExcelOpenDocumentAndTsvWithMatchingColumnsAndNumericValues() throws Exception {
        JsonNode dataset = expect(uploadFiles(
                workbook("modern.xlsx", new XSSFWorkbook()),
                workbook("legacy.xls", new HSSFWorkbook()),
                workbook("macros.xlsm", new XSSFWorkbook(XSSFWorkbookType.XLSM)),
                openDocument(),
                textFile("sales.tsv", "amount\tproduct\n12.5\tDesk\n")), 201);
        assertThat(dataset.path("columns").toString()).isEqualTo("[\"product\",\"amount\"]");
        assertThat(dataset.path("rowCount").asInt()).isEqualTo(6);
        assertThat(dataset.path("batchCount").asInt()).isEqualTo(5);

        String job = job(dataset, "SUM", "amount", null);
        String token = worker(job, "Spreadsheet worker");
        int receivedRows = 0;
        while (receivedRows < 6) {
            JsonNode claim = expect(send("POST", job + "/claims", token, null), 200);
            var batches = claim.path("batches");
            assertThat(batches.size()).isPositive();
            for (JsonNode batch : batches) {
                JsonNode rows = batch.path("rows");
                assertThat(rows.size()).isPositive();
                for (JsonNode row : rows) assertThat(row.path("value").asString()).isEqualTo("12.5");
                expect(send("PUT", job + "/batches/" + batch.path("batchId").asInt() + "/result", token,
                        Map.of("leaseId", claim.path("leaseId").asString(), "elapsedMillis", 50, "groups",
                                List.of(group(null, rows.size(), rows.size(), new BigDecimal("12.5")
                                        .multiply(BigDecimal.valueOf(rows.size())).toPlainString())))), 204);
                receivedRows += rows.size();
            }
        }
        JsonNode report = expect(send("GET", job + "/results", owner, null), 200);
        assertThat(report.path("groups").get(0).path("value").asString()).isEqualTo("75");
    }

    @Test
    void rollsBackWhenAnExcelFileIsInvalid() throws Exception {
        int before = expect(send("GET", DATASETS, owner, null), 200).size();
        expect(uploadFiles(textFile("sales.csv", "product,amount\nDesk,12.5\n"),
                textFile("damaged.xlsx", "invalid workbook")), 400);
        assertThat(expect(send("GET", DATASETS, owner, null), 200).size()).isEqualTo(before);
    }

    @Test
    void enrolledWorkersShareWorkAndPickUpNewJobsWithTheSameTokens() throws Exception {
        JsonNode laptop = enroll("Pool laptop");
        JsonNode phone = enroll("Pool phone");
        String laptopToken = laptop.path("accessToken").asString();
        String phoneToken = phone.path("accessToken").asString();
        assertThat(poolClaim(laptopToken).path("claim").path("status").asString()).isEqualTo("WAITING");
        expect(send("GET", POOL, laptopToken, null), 403);
        expect(send("POST", POOL + "/claims", owner, null), 403);

        JsonNode dataset = expect(upload("amount\n10\n", "amount\n20.50\n"), 201);
        String sumJob = job(dataset, "SUM", "amount", null);
        var firstRequest = http.sendAsync(request(POOL + "/claims", laptopToken).POST(HttpRequest.BodyPublishers.noBody())
                .build(), HttpResponse.BodyHandlers.ofString());
        var secondRequest = http.sendAsync(request(POOL + "/claims", phoneToken).POST(HttpRequest.BodyPublishers.noBody())
                .build(), HttpResponse.BodyHandlers.ofString());
        JsonNode first = expect(firstRequest.get(), 200);
        JsonNode second = expect(secondRequest.get(), 200);
        assertThat(JOBS + "/" + first.path("jobId").asString()).isEqualTo(sumJob);
        assertThat(JOBS + "/" + second.path("jobId").asString()).isEqualTo(sumJob);
        assertThat(first.path("claim").path("batches").get(0).path("batchId").asInt())
                .isNotEqualTo(second.path("claim").path("batches").get(0).path("batchId").asInt());
        assertThat(poolClaim(laptopToken)).isEqualTo(first);
        finishSingleRowSum(sumJob, laptopToken, first.path("claim"));
        finishSingleRowSum(sumJob, phoneToken, second.path("claim"));
        assertThat(expect(send("GET", sumJob + "/results", owner, null), 200).path("groups").get(0).path("value").asString())
                .isEqualTo("30.5");
        expect(send("POST", sumJob + "/cancel", owner, null), 409);

        String countJob = job(dataset, "COUNT", null, null);
        JsonNode countClaim = poolClaim(laptopToken);
        assertThat(JOBS + "/" + countClaim.path("jobId").asString()).isEqualTo(countJob);
        expect(send("PUT", countJob + "/batches/0/result", phoneToken,
                Map.of("leaseId", countClaim.path("claim").path("leaseId").asString(), "elapsedMillis", 50,
                        "groups", List.of(group(null, 1, 0, "0")))), 403);
        submit(countJob, laptopToken, countClaim.path("claim"), List.of(group(null, 1, 0, "0")), 204);
        submit(countJob, laptopToken, poolClaim(laptopToken).path("claim"), List.of(group(null, 1, 0, "0")), 204);
        assertThat(expect(send("GET", countJob + "/results", owner, null), 200).path("groups").get(0).path("value").asString())
                .isEqualTo("2");
    }

    @Test
    void poolReassignsExpiredWorkAndReportsDevicesComingAndGoing() throws Exception {
        JsonNode disconnected = enroll("Disconnecting device");
        JsonNode remaining = enroll("Remaining device");
        String disconnectedToken = disconnected.path("accessToken").asString();
        String remainingToken = remaining.path("accessToken").asString();
        String job = job(expect(upload("amount\n10\n"), 201), "SUM", "amount", null);
        JsonNode oldClaim = poolClaim(disconnectedToken).path("claim");
        assertThat(poolClaim(remainingToken).path("claim").path("status").asString()).isEqualTo("WAITING");

        clock.advance(Duration.ofSeconds(15));
        assertThat(poolClaim(remainingToken).path("claim").path("leaseId")).isNotEqualTo(oldClaim.path("leaseId"));
        submit(job, disconnectedToken, oldClaim, List.of(group(null, 1, 1, "10")), 409);
        finishSingleRowSum(job, remainingToken, poolClaim(remainingToken).path("claim"));
        assertThat(expect(send("GET", job, owner, null), 200).path("reassignments").asInt()).isEqualTo(1);
        assertThat(expect(send("GET", POOL, owner, null), 200).path("onlineWorkers").asInt()).isEqualTo(2);

        clock.advance(Duration.ofMinutes(30));
        expect(send("POST", POOL + "/claims", remainingToken, null), 401);
        signInOwner();
        assertThat(expect(send("GET", POOL, owner, null), 200).path("onlineWorkers").asInt()).isZero();
        var renewal = Map.of("renewalKey", remaining.path("renewalKey").asString());
        String renewedToken = expect(send("POST", POOL + "/sessions", null, renewal), 200).path("accessToken").asString();
        assertThat(poolClaim(renewedToken).path("claim").path("status").asString()).isEqualTo("WAITING");
        JsonNode status = expect(send("GET", POOL, owner, null), 200);
        assertThat(status.path("onlineWorkers").asInt()).isEqualTo(1);
        assertThat(status.toString()).doesNotContain(remaining.path("renewalKey").asString());

        expect(send("DELETE", POOL + "/workers/" + remaining.path("workerId").asString(), owner, null), 204);
        expect(send("POST", POOL + "/sessions", null, renewal), 401);
        expect(send("POST", POOL + "/claims", renewedToken, null), 403);
    }

    @Test
    void ownerCanCancelQueuedJobsAndRepeatTheRequestSafely() throws Exception {
        JsonNode dataset = expect(upload("amount\n10\n"), 201);
        String job = job(dataset, "SUM", "amount", null);
        String worker = worker(job, "Job worker");
        String unusedInvite = expect(send("POST", job + "/invites", owner, null), 201).path("code").asString();

        expect(send("POST", job + "/cancel", null, null), 401);
        expect(send("POST", job + "/cancel", worker, null), 403);
        JsonNode cancelled = expect(send("POST", job + "/cancel", owner, null), 200);
        assertThat(cancelled.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(cancelled.path("completedBatches").asInt()).isZero();
        assertThat(cancelled.path("startedAt").isNull()).isTrue();
        assertThat(expect(send("POST", job + "/cancel", owner, null), 200)).isEqualTo(cancelled);
        assertThat(expect(send("GET", job, owner, null), 200)).isEqualTo(cancelled);
        JsonNode claim = expect(send("POST", job + "/claims", worker, null), 200);
        assertThat(claim.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(claim.path("batches").size()).isZero();
        expect(send("POST", job + "/invites", owner, null), 409);
        expect(send("POST", API + "/worker-sessions", null, Map.of("code", unusedInvite, "name", "Late join")), 409);
    }

    @Test
    void cancellingRunningJobRejectsLateWorkAndFreesThePoolForTheNextJob() throws Exception {
        String token = enroll("Pool worker").path("accessToken").asString();
        JsonNode dataset = expect(upload("amount\n10\n", "amount\n20\n"), 201);
        String job = job(dataset, "SUM", "amount", null);
        finishSingleRowSum(job, token, poolClaim(token).path("claim"));
        JsonNode inFlight = poolClaim(token).path("claim");

        JsonNode cancelled = expect(send("POST", job + "/cancel", owner, null), 200);
        assertThat(cancelled.path("status").asString()).isEqualTo("CANCELLED");
        assertThat(cancelled.path("completedBatches").asInt()).isEqualTo(1);
        assertThat(cancelled.path("workers").get(0).path("processedRows").asInt()).isEqualTo(1);
        submit(job, token, inFlight, List.of(group(null, 1, 1, "20")), 409);
        expect(send("GET", job + "/results", owner, null), 409);

        String nextJob = job(dataset, "COUNT", null, null);
        JsonNode nextClaim = poolClaim(token);
        assertThat(JOBS + "/" + nextClaim.path("jobId").asString()).isEqualTo(nextJob);
        submit(nextJob, token, nextClaim.path("claim"), List.of(group(null, 1, 0, "0")), 204);
        submit(nextJob, token, poolClaim(token).path("claim"), List.of(group(null, 1, 0, "0")), 204);
        assertThat(expect(send("GET", nextJob, owner, null), 200).path("status").asString()).isEqualTo("COMPLETED");
    }

    private JsonNode enroll(String name) throws Exception {
        String code = expect(send("POST", POOL + "/invites", owner, null), 201).path("code").asString();
        var request = Map.of("code", code, "name", name);
        JsonNode response = expect(send("POST", POOL + "/enroll", null, request), 201);
        expect(send("POST", POOL + "/enroll", null, request), 401);
        return response;
    }

    private JsonNode poolClaim(String token) throws Exception {
        return expect(send("POST", POOL + "/claims", token, null), 200);
    }

    private void finishSingleRowSum(String job, String token, JsonNode claim) throws Exception {
        String amount = claim.path("batches").get(0).path("rows").get(0).path("value").asString();
        submit(job, token, claim, List.of(group(null, 1, 1, amount)), 204);
    }

    private String job(JsonNode dataset, String operation, String valueColumn, String groupBy) throws Exception {
        var request = json.createObjectNode().put("datasetId", dataset.path("id").asString())
                .put("operation", operation).put("schedulingMode", "ADAPTIVE");
        if (valueColumn != null) {
            request.put("valueColumn", valueColumn);
        }
        if (groupBy != null) {
            request.put("groupBy", groupBy);
        }
        return JOBS + "/" + expect(send("POST", JOBS, owner, request), 201).path("id").asString();
    }

    private String worker(String job, String name) throws Exception {
        String code = expect(send("POST", job + "/invites", owner, null), 201).path("code").asString();
        var join = Map.of("code", code, "name", name);
        String token = expect(send("POST", API + "/worker-sessions", null, join), 201).path("accessToken").asString();
        expect(send("POST", API + "/worker-sessions", null, join), 401);
        return token;
    }

    private void submit(String job, String token, JsonNode claim, List<Part> groups, int status) throws Exception {
        int batch = claim.path("batches").get(0).path("batchId").asInt();
        expect(send("PUT", job + "/batches/" + batch + "/result", token,
                Map.of("leaseId", claim.path("leaseId").asString(), "elapsedMillis", 50, "groups", groups)), status);
    }

    private HttpResponse<String> upload(String... files) throws Exception {
        UploadFile[] data = new UploadFile[files.length];
        for (int index = 0; index < files.length; index++) data[index] = textFile(index + ".csv", files[index]);
        return uploadFiles(data);
    }

    private HttpResponse<String> uploadFiles(UploadFile... files) throws Exception {
        String boundary = UUID.randomUUID().toString();
        var parts = new ArrayList<HttpRequest.BodyPublisher>();
        for (UploadFile file : files) {
            parts.add(HttpRequest.BodyPublishers.ofString("--" + boundary
                    + "\r\nContent-Disposition: form-data; name=\"files\"; filename=\"" + file.name()
                    + "\"\r\nContent-Type: application/octet-stream\r\n\r\n"));
            parts.add(HttpRequest.BodyPublishers.ofByteArray(file.bytes()));
            parts.add(HttpRequest.BodyPublishers.ofString("\r\n"));
        }
        parts.add(HttpRequest.BodyPublishers.ofString("--" + boundary + "--\r\n"));
        HttpRequest request = request(DATASETS, owner)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.concat(parts.toArray(HttpRequest.BodyPublisher[]::new))).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static UploadFile textFile(String name, String content) {
        return new UploadFile(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private static UploadFile workbook(String name, Workbook workbook) throws Exception {
        try (workbook; var bytes = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet("Sales");
            var headers = sheet.createRow(0);
            headers.createCell(0).setCellValue("product");
            headers.createCell(1).setCellValue("amount");
            var row = sheet.createRow(1);
            row.createCell(0).setCellValue("Desk");
            var currency = workbook.createCellStyle();
            currency.setDataFormat(workbook.createDataFormat().getFormat("\"$\"0.00"));
            var amount = row.createCell(1);
            amount.setCellValue(12.5);
            amount.setCellStyle(currency);
            workbook.createSheet("Other information").createRow(0).createCell(0).setCellValue("Ignore this sheet");
            workbook.write(bytes);
            return new UploadFile(name, bytes.toByteArray());
        }
    }

    private static UploadFile openDocument() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("content.xml"));
            zip.write("""
                    <office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0"
                        xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0"
                        xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0">
                      <office:body><office:spreadsheet><table:table table:name="Sales">
                        <table:table-row>
                          <table:table-cell><text:p>amount</text:p></table:table-cell>
                          <table:table-cell><text:p>product</text:p></table:table-cell>
                        </table:table-row>
                        <table:table-row table:number-rows-repeated="2">
                          <table:table-cell office:value-type="currency" office:value="12.50"><text:p>$12.50</text:p></table:table-cell>
                          <table:table-cell><text:p>Desk</text:p></table:table-cell>
                          <table:table-cell table:number-columns-repeated="1022"/>
                        </table:table-row>
                      </table:table></office:spreadsheet></office:body>
                    </office:document-content>
                    """.getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return new UploadFile("sales.ods", bytes.toByteArray());
    }

    private record UploadFile(String name, byte[] bytes) {}

    private HttpResponse<String> send(String method, String path, String token, Object payload) throws Exception {
        HttpRequest.Builder builder = request(path, token);
        var body = HttpRequest.BodyPublishers.noBody();
        if (payload != null) {
            builder.header("Content-Type", "application/json");
            body = HttpRequest.BodyPublishers.ofString(json.writeValueAsString(payload));
        }
        return http.send(builder.method(method, body).build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path, String token) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(20));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request;
    }

    private JsonNode expect(HttpResponse<String> response, int expected) {
        assertThat(response.statusCode()).withFailMessage("Expected %s but received %s: %s",
                expected, response.statusCode(), response.body()).isEqualTo(expected);
        return response.body().isEmpty() ? json.nullNode() : json.readTree(response.body());
    }

    private static Part group(String group, int rows, int numbers, String total) {
        return new Part(group, rows, numbers, total);
    }

    private record Part(String group, int rowCount, int numericCount, String sum) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ClockConfiguration {

        @Bean
        @Primary
        TestClock testClock() {
            return new TestClock(new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z")), ZoneOffset.UTC);
        }
    }

    static final class TestClock extends Clock {

        private final AtomicReference<Instant> current;
        private final ZoneId zone;

        TestClock(AtomicReference<Instant> current, ZoneId zone) {
            this.current = current;
            this.zone = zone;
        }

        void advance(Duration duration) {
            current.updateAndGet(instant -> instant.plus(duration));
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId nextZone) {
            return new TestClock(current, nextZone);
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
