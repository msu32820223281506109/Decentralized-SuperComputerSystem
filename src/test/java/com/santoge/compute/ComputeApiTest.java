package com.santoge.compute;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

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
        "spring.datasource.url=jdbc:h2:mem:compute-test;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "app.compute.lease-millis=15000"
})
class ComputeApiTest {

    private static final String JOBS = "/api/v1/jobs";
    private static final String WORKERS = "/api/v1/workers";
    private static final String TWO_BY_TWO_RESULT = "AwAKAAMACgA=";

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build();

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private TestClock clock;

    @Test
    void documentsTheJobAndWorkerRoutesInSwagger() throws Exception {
        HttpResponse<String> ui = send("/swagger-ui.html", null, null);
        assertThat(ui.statusCode()).isEqualTo(200);
        assertThat(ui.body()).contains("Swagger UI");

        JsonNode spec = read(send("/v3/api-docs", null, null), 200);
        assertThat(spec.path("paths").path(JOBS).path("post").path("tags").get(0).asString()).isEqualTo("Jobs");
        JsonNode claim = spec.path("paths").path(WORKERS + "/jobs/{jobId}/claims").path("post");
        assertThat(claim.path("security").get(0).has("workerToken")).isTrue();
        assertThat(spec.path("components").path("securitySchemes").path("workerToken").path("name").asString())
                .isEqualTo("X-Worker-Token");
        assertThat(claim.path("responses").has("204")).isTrue();
    }

    @Test
    void validatesAndPersistsAJobThroughTheHttpApi() throws Exception {
        String job = createJob(2, 2, 10, "FIXED");
        String worker = registerWorker();
        assertThat(send(claimPath(job), "", null).statusCode()).isEqualTo(401);
        JsonNode claim = claim(job, worker);
        assertThat(claim(job, worker)).isEqualTo(claim);
        assertThat(read(send(job, null, null), 200).path("status").asString()).isEqualTo("RUNNING");

        assertThat(send(resultPath(job, 0), result(claim, "AQABAAEAAQA=", 50), worker).statusCode()).isEqualTo(400);
        assertThat(send(resultPath(job, 0), result(claim, TWO_BY_TWO_RESULT, 50), registerWorker()).statusCode())
                .isEqualTo(409);
        assertThat(send(resultPath(job, 0), result(claim, TWO_BY_TWO_RESULT, 50), worker).statusCode()).isEqualTo(204);
        assertThat(send(resultPath(job, 0), result(claim, TWO_BY_TWO_RESULT, 50), worker).statusCode()).isEqualTo(204);
        assertThat(send(claimPath(job), "", worker).statusCode()).isEqualTo(204);

        JsonNode jobState = read(send(job, null, null), 200);
        assertThat(jobState.path("status").asString()).isEqualTo("COMPLETED");
        assertThat(jobState.path("completedTiles").asInt()).isEqualTo(1);
        JsonNode tiles = read(send(job + "/tiles?after=0", null, null), 200);
        assertThat(tiles.path("tiles").get(0).path("iterations").asString()).isEqualTo(TWO_BY_TWO_RESULT);
        assertThat(tiles.path("tiles").get(0).path("workerName").asString()).isEqualTo("Test Worker");
        assertThat(tiles.path("nextAfter").asInt()).isEqualTo(1);
        assertThat(read(send(job + "/tiles?after=1", null, null), 200).path("tiles").isEmpty()).isTrue();
    }

    @Test
    void reassignsAnExpiredTileAndRejectsTheOldLease() throws Exception {
        String job = createJob(2, 2, 10, "FIXED");
        String disconnected = registerWorker();
        String replacement = registerWorker();
        JsonNode oldClaim = claim(job, disconnected);
        assertThat(send(claimPath(job), "", replacement).statusCode()).isEqualTo(204);

        clock.advance(Duration.ofSeconds(15));
        assertThat(send(resultPath(job, 0), result(oldClaim, TWO_BY_TWO_RESULT, 50), disconnected).statusCode())
                .isEqualTo(409);
        JsonNode newClaim = claim(job, replacement);
        assertThat(newClaim.path("leaseId")).isNotEqualTo(oldClaim.path("leaseId"));
        assertThat(send(resultPath(job, 0), result(newClaim, TWO_BY_TWO_RESULT, 50), replacement).statusCode())
                .isEqualTo(204);
        assertThat(read(send(job, null, null), 200).path("reassignments").asInt()).isEqualTo(1);
    }

    @Test
    void concurrentClaimsAreDisjointAndOutOfOrderResultsAppearInTheFeed() throws Exception {
        String job = createJob(34, 2, 1, "ADAPTIVE");
        String firstWorker = registerWorker();
        String secondWorker = registerWorker();
        var firstRequest = http.sendAsync(request(claimPath(job), "", firstWorker), HttpResponse.BodyHandlers.ofString());
        var secondRequest = http.sendAsync(request(claimPath(job), "", secondWorker), HttpResponse.BodyHandlers.ofString());
        JsonNode first = read(firstRequest.get(), 200);
        JsonNode second = read(secondRequest.get(), 200);
        int firstIndex = first.path("tiles").get(0).path("index").asInt();
        int secondIndex = second.path("tiles").get(0).path("index").asInt();
        assertThat(new int[]{firstIndex, secondIndex}).containsExactlyInAnyOrder(0, 1);

        JsonNode right = firstIndex == 1 ? first : second;
        JsonNode left = firstIndex == 0 ? first : second;
        submitOnes(job, right, firstIndex == 1 ? firstWorker : secondWorker, 50);
        JsonNode early = read(send(job + "/tiles?after=0", null, null), 200);
        assertThat(early.path("tiles").get(0).path("tile").path("index").asInt()).isEqualTo(1);

        submitOnes(job, left, firstIndex == 0 ? firstWorker : secondWorker, 50);
        JsonNode late = read(send(job + "/tiles?after=" + early.path("nextAfter").asInt(), null, null), 200);
        assertThat(late.path("tiles").get(0).path("tile").path("index").asInt()).isZero();
    }

    @Test
    void adaptiveBatchSizeUsesTheWorkerMeasurement() throws Exception {
        String job = createJob(320, 32, 1, "ADAPTIVE");
        String faster = registerWorker();
        String slower = registerWorker();
        submitOnes(job, claim(job, faster), faster, 50);
        submitOnes(job, claim(job, slower), slower, 300);
        assertThat(claim(job, faster).path("tiles").size()).isEqualTo(6);
        assertThat(claim(job, slower).path("tiles").size()).isEqualTo(1);
    }

    private String createJob(int width, int height, int iterations, String mode) throws Exception {
        HttpResponse<String> response = send(JOBS, """
                {"width":%d,"height":%d,"maxIterations":%d,"schedulingMode":"%s"}
                """.formatted(width, height, iterations, mode), null);
        assertThat(read(response, 201).path("status").asString()).isEqualTo("QUEUED");
        return response.headers().firstValue("Location").orElseThrow();
    }

    private String registerWorker() throws Exception {
        return read(send(WORKERS, "{\"name\":\"Test Worker\"}", null), 201).path("token").asString();
    }

    private JsonNode claim(String job, String worker) throws Exception {
        return read(send(claimPath(job), "", worker), 200);
    }

    private void submitOnes(String job, JsonNode claim, String worker, int elapsedMillis) throws Exception {
        JsonNode tile = claim.path("tiles").get(0);
        byte[] counts = new byte[tile.path("width").asInt() * tile.path("height").asInt() * 2];
        for (int offset = 0; offset < counts.length; offset += 2) {
            counts[offset] = 1;
        }
        String path = resultPath(job, tile.path("index").asInt());
        String body = result(claim, Base64.getEncoder().encodeToString(counts), elapsedMillis);
        assertThat(send(path, body, worker).statusCode()).isEqualTo(204);
    }

    private static String claimPath(String job) {
        return WORKERS + job.substring("/api/v1".length()) + "/claims";
    }

    private static String resultPath(String job, int tile) {
        return WORKERS + job.substring("/api/v1".length()) + "/tiles/" + tile + "/result";
    }

    private static String result(JsonNode claim, String iterations, int elapsedMillis) {
        return """
                {"leaseId":"%s","iterations":"%s","elapsedMillis":%d}
                """.formatted(claim.path("leaseId").asString(), iterations, elapsedMillis);
    }

    private JsonNode read(HttpResponse<String> response, int status) {
        assertThat(response.statusCode()).withFailMessage("HTTP %s: %s", response.statusCode(), response.body())
                .isEqualTo(status);
        return json.readTree(response.body());
    }

    private HttpResponse<String> send(String path, String body, String token) throws Exception {
        return http.send(request(path, body, token), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest request(String path, String body, String token) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (token != null) {
            builder.header("X-Worker-Token", token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
        }
        return builder.build();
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
        public Clock withZone(ZoneId zone) {
            return new TestClock(current, zone);
        }

        @Override
        public Instant instant() {
            return current.get();
        }
    }
}
