# Distributed Compute

The Spring Boot API distributes CSV analysis across workers. Upload files as a dataset, choose an operation and columns, and let workers process batches. Spring Boot stores the parsed rows, reassigns expired work, and combines the results.

## Run the CSV API against MySQL

Create the `santogeanalysis` database and a `santoge_app` account with access to it. Start the backend from the repository root in PowerShell with JDK 17 or newer.

```powershell
$env:JDBC_DATABASE_URL = 'jdbc:mysql://127.0.0.1:3306/santogeanalysis'
$env:DATABASE_USER = 'santoge_app'
$env:DATABASE_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'MySQL app password' -AsSecureString)).Password
$env:ANALYSIS_OWNER_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'New analysis API password' -AsSecureString)).Password
.\mvnw.cmd spring-boot:run
```

Spring Boot creates the tables from `analysis-schema.sql`. Set `ANALYSIS_OWNER_USERNAME` to override the default owner username `owner`. The same API can run with local H2 when the JDBC environment variables are absent.

Tokens expire after 30 minutes, and worker invites expire after five minutes or one redemption. Set `ANALYSIS_JWT_SECRET` to a Base64-encoded random key of at least 32 bytes when you need tokens to survive an application restart. Without a configured key, the app generates one at startup.

## Try CSV analysis in Swagger

Open [Swagger UI](http://localhost:8080/swagger-ui.html). The routes below start with `/api/v1/analysis`.
For extra time to copy IDs during this walkthrough, set `ANALYSIS_LEASE_SECONDS` to `120` before starting Spring Boot.

1. Send `POST /auth/login` with username `owner` and the analysis API password. Paste the returned `accessToken` into the `analysisBearer` entry under **Authorize**.
2. Use `POST /datasets` to upload two CSV files. Both files can have the header `product,amount`, with `Desk,10.00` in the first file and `Desk,20.50` in the second. Copy the returned `id`.
3. Send `POST /jobs` with that `datasetId`, `operation` set to `SUM`, `valueColumn` set to `amount`, `groupBy` set to `product`, and `schedulingMode` set to `ADAPTIVE`.
4. Send `POST /jobs/{jobId}/invites` twice with the owner token. Exchange each invite `code` at `POST /worker-sessions` and supply a distinct worker `name`.
5. Authorize using the first worker token. Send `POST /jobs/{jobId}/claims` and copy its `leaseId` and `batchId`. Submit the partial at `PUT /jobs/{jobId}/batches/{batchId}/result`. Repeat with the second worker token.
6. Restore the owner token. Check `GET /jobs/{jobId}` and fetch `GET /jobs/{jobId}/results`. The report should show `30.5` for `Desk` and two processed rows.

For the first worker, use the following request body with its actual lease ID. The second worker sends `20.50` as the sum under its own lease.

```json
{
  "leaseId": "00000000-0000-0000-0000-000000000000",
  "elapsedMillis": 50,
  "groups": [{ "group": "Desk", "rowCount": 1, "numericCount": 1, "sum": "10.00" }]
}
```

### CSV and worker contract

- Upload up to five UTF-8 CSV files totaling 10 MiB and 100,000 rows. Files must share column names and may put the columns in a different order. Upload failure rolls back the dataset.
- `COUNT` counts all rows. `SUM` and `AVERAGE` use a selected value column. Each can optionally group by another column. The worker reports the count and decimal sum of valid numeric cells. The server calculates averages from the combined sum and numeric count.
- Each claim returns up to 200 selected rows per batch. For ungrouped jobs, send one partial with `group` set to `null`. For `COUNT`, send `numericCount` as `0` and `sum` as `"0"`.
- Uploads, job creation, owner requests, invite exchanges, and worker requests have separate rate limits per minute. A throttled request returns `429` and a `Retry-After` header. The `ANALYSIS_RATE_*` settings in `application.properties` allow tuning.

## Verify

```powershell
.\mvnw.cmd test
```

The integration tests start the API on a random port with H2. They cover Swagger, Bearer expiry, rate limiting, CSV parsing, grouped results, and worker recovery.
