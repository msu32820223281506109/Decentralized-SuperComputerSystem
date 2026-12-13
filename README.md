# Distributed Compute

The Spring Boot API coordinates Mandelbrot rendering across browser workers. Each browser computes image tiles, and the React dashboard assembles the completed tiles into one image. The coordinator leases work, records completed tiles, and reassigns expired leases.

## Run locally

Build the dashboard with Node.js 20.19+ or 22.12+, then start the application with JDK 17 or newer. The Maven Wrapper downloads Maven on its first run. Local jobs and results are stored in an embedded H2 database under `.data/`.

```powershell
npm.cmd --prefix frontend ci
npm.cmd --prefix frontend run build
.\mvnw.cmd spring-boot:run
```

Open [the dashboard](http://localhost:8080). On macOS or Linux use `npm` and `sh ./mvnw spring-boot:run`.

1. Create a render and open its job link in another tab. For two physical devices on the same network, open the app using the host computer's network address before sharing the link.
2. Give each worker a distinct name and click **Join as worker**. Keep **Slow demo** on to see tiles arrive individually.
3. Disconnect one worker while it is rendering. After the lease expires, check that **Reassigned tiles** increases and the other worker finishes the image.

Turn off **Slow demo** when measuring performance. Render time runs from the first claim to the last accepted tile.

## Swagger

For manual API testing, restart with a longer lease so you have time to copy the job and lease IDs.

```powershell
$env:COMPUTE_LEASE_MILLIS = '120000'
.\mvnw.cmd spring-boot:run
```

Without the override, the lease is 15 seconds. On macOS or Linux use `COMPUTE_LEASE_MILLIS=120000 sh ./mvnw spring-boot:run`.

- [Swagger UI](http://localhost:8080/swagger-ui.html)
- [OpenAPI JSON](http://localhost:8080/v3/api-docs)

## Try the API in Swagger

1. Under **Jobs**, send `POST /api/v1/jobs` with `{"width":2,"height":2,"maxIterations":10,"schedulingMode":"FIXED"}`. Copy the job `id`.
2. Under **Workers**, send `POST /api/v1/workers` with `{"name":"Laptop"}`. Copy the `token` into Swagger's **Authorize** dialog.
3. Send `POST /api/v1/workers/jobs/{jobId}/claims` with that job ID. Copy the `leaseId`. The sample job has one tile at index `0`.
4. Send `POST /api/v1/workers/jobs/{jobId}/tiles/{tileIndex}/result` with index `0` and the JSON below, replacing the sample UUID with your lease ID. The server returns `204`.
5. Read `GET /api/v1/jobs/{jobId}` to see `COMPLETED`, then fetch `GET /api/v1/jobs/{jobId}/tiles` to retrieve the tile. Pass `nextAfter` as `after` in later requests to read new results.

```json
{
  "leaseId": "00000000-0000-0000-0000-000000000000",
  "elapsedMillis": 50,
  "iterations": "AwAKAAMACgA="
}
```

## Worker contract

The `render` object provides the full image dimensions, viewport, and iteration limit. A tile specifies its position and dimensions in image pixels. Sample each pixel at its center, with the imaginary coordinate increasing from `minImaginary` at the top toward `maxImaginary` at the bottom. Start with `z = 0` and count updates of `z = z² + c` until `|z|² > 4` or the iteration limit is reached. Encode the counts as unsigned 16-bit little-endian values, in row-major order, then Base64-encode the bytes in `iterations`. Send the tile's compute duration as `elapsedMillis`, rounded up to at least one millisecond.

- `FIXED` claims up to four tiles. `ADAPTIVE` starts with one tile and uses the worker's reported durations to target about 300 ms per batch, up to eight tiles.
- An unexpired claim can be requested again with the same worker token. It returns the outstanding tiles and the original expiry time. A later claim can pick up expired work. An identical result submission is safe to retry.
- The server checks payload length and all iteration ranges. It recomputes each pixel for tiles with up to eight pixels and samples larger tiles. A separate full-image reference is needed for benchmark validation.

## Verify

```powershell
.\mvnw.cmd test
```

The integration tests start the API on a random port and exercise Swagger, job completion, duplicate submissions, concurrent claims, expired leases and adaptive batch sizing. A MySQL-compatible deployment can supply `JDBC_DATABASE_URL`, `DATABASE_USER`, and `DATABASE_PASSWORD`. The local tests use H2.
