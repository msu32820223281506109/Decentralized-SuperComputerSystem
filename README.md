# Distributed Compute

The Spring Boot API distributes tabular data analysis across a pool of devices. Upload files as a dataset and create a job. Enrolled workers automatically claim available batches from the owner's jobs. Spring Boot stores the parsed rows, reassigns expired work, and combines the results.

## Configure the owner login

Spring Boot reads `.env` from the repository root. If the file is missing, run `Copy-Item .env.example .env`, then set `ANALYSIS_OWNER_USERNAME` and `ANALYSIS_OWNER_PASSWORD` in `.env` without surrounding quotes. Keep your existing username to retain access to its datasets, jobs, and workers. Restart Spring Boot after editing the file, then use those credentials on the owner sign-in screen.

Git ignores `.env`. Spring Boot also accepts the same settings as environment variables, which take precedence over `.env`.

## Run the analysis API against MySQL

Create the `santogeanalysis` database and a `santoge_app` account with access to it. Start the backend from the repository root in PowerShell with JDK 17 or newer.

```powershell
$env:JDBC_DATABASE_URL = 'jdbc:mysql://127.0.0.1:3306/santogeanalysis'
$env:DATABASE_USER = 'santoge_app'
$env:DATABASE_PASSWORD = [System.Net.NetworkCredential]::new('', (Read-Host 'MySQL app password' -AsSecureString)).Password
.\mvnw.cmd spring-boot:run
```

Spring Boot creates the tables from `analysis-schema.sql`. The same API can run with local H2 when the JDBC environment variables are absent.

Access tokens expire after 30 minutes, and invitations expire after five minutes or one redemption. A device uses its renewal key to renew its access token. Set `ANALYSIS_JWT_SECRET` to a Base64-encoded random key of at least 32 bytes when you need access tokens to survive an application restart. Without a configured key, the app generates one at startup.

## Run the Workmesh frontend

Start Spring Boot as shown above, then run the React frontend in a second PowerShell window. Use Node.js 22.12 or newer.

```powershell
cd frontend
npm.cmd ci
npm.cmd run dev
```

Open [Workmesh](http://localhost:5173/). Sign in with the analysis owner account. Choose **New analysis** to upload data files or reuse an existing dataset. Select Count, Sum, or Average, then start the job. Open **Worker pool** to create a one-time invite for each device. A device automatically claims batches while its worker console is open. Open a job from **Job history** to see its progress, per-device contributions, and combined results.

To try with two devices on the same network, open Workmesh on the owner device using its Wi-Fi address and port. If you run Vite, start it with `npm.cmd run dev -- --host 0.0.0.0` and use the **Network** address it prints. If you sign in on localhost, enter the reachable address in the invite dialog before copying the link. Workers can open the link directly or paste the full link or its code into the worker console. For a quick test on one computer, open each invite in a separate browser profile so each worker gets its own enrollment.

To package the frontend and API as one application, run `npm.cmd ci` and `npm.cmd run build` in `frontend`, then run `.\mvnw.cmd package` from the repository root. Spring Boot packages `frontend/dist` and serves the app at [http://localhost:8080/](http://localhost:8080/) when you run the resulting JAR. Run `npm.cmd test` in `frontend` to verify decimal aggregation.

## Try CSV analysis in Swagger

Open [Swagger UI](http://localhost:8080/swagger-ui.html). The routes below start with `/api/v1/analysis`.
For extra time to copy IDs during this walkthrough, set `ANALYSIS_LEASE_SECONDS` to `120` before starting Spring Boot.

1. Send `POST /auth/login` with username `owner` and the analysis API password. Paste the returned `accessToken` into the `analysisBearer` entry under **Authorize**.
2. Send `POST /worker-pool/invites` twice with the owner token. Redeem each invite `code` at `POST /worker-pool/enroll` with a distinct device `name`. Save each device's `accessToken` and `renewalKey`.
3. Use the owner token to send two files together to `POST /datasets`. In Swagger, use **Add string item** for the second file. Both files can have the header `product,amount`, with `Desk,10.00` in the first and `Desk,20.50` in the second. Copy the dataset `id`.
4. Send `POST /jobs` with that `datasetId`, `operation` set to `SUM`, `valueColumn` set to `amount`, `groupBy` set to `product`, and `schedulingMode` set to `ADAPTIVE`.
5. Authorize with the first device's token and send `POST /worker-pool/claims`. The response contains the chosen `jobId` and a `claim` with its `leaseId` and batches. Submit the partial at `PUT /jobs/{jobId}/batches/{batchId}/result`. Repeat with the second device's token.
6. Restore the owner token. Use `GET /worker-pool` to see devices that checked in recently. Fetch `GET /jobs/{jobId}/results`. The report should show `30.5` for `Desk` and two processed rows. The same devices can claim work when you create another job.

For the first worker, use the following request body with its actual lease ID. The second worker sends `20.50` as the sum under its own lease.

```json
{
  "leaseId": "00000000-0000-0000-0000-000000000000",
  "elapsedMillis": 50,
  "groups": [{ "group": "Desk", "rowCount": 1, "numericCount": 1, "sum": "10.00" }]
}
```

### Dataset and worker contract

- A pool worker calls `POST /worker-pool/claims` without specifying a job. It receives its unfinished assignment or a batch from the oldest job with available work in its owner's queue. A `WAITING` response means it can poll again after a short delay.
- Owners can cancel a queued or running job from its details or with `POST /jobs/{jobId}/cancel`. Workers can then pick up other jobs. Workmesh keeps the dataset and any progress it already recorded.
- Claims and accepted results update the last-seen time. `GET /worker-pool` reports a device online for 45 seconds after its latest check-in, configurable with `ANALYSIS_POOL_ONLINE_SECONDS`.
- When a pool token expires, send the device's `renewalKey` to `POST /worker-pool/sessions` to receive a fresh token. The owner can revoke a device with `DELETE /worker-pool/workers/{workerId}`. Its unfinished batches become available when their leases expire.
- Upload up to five files totaling 100 MiB and 1,000,000 data rows per dataset. Supported formats are UTF-8 CSV and TSV, Excel XLS, XLSX and XLSM, and OpenDocument ODS. Files may use different formats and column orders if their headers match. Upload failure rolls back the dataset.
- The importer reads the first worksheet of each workbook and uses its first nonempty row as the header. It uses stored cell values and cached formula results. Password-protected workbooks require an unencrypted copy for import.
- `COUNT` counts all rows. `SUM` and `AVERAGE` use a selected value column. Each can optionally group by another column. The browser worker sums signed decimal values with up to 45 integer digits and 12 fractional digits, excluding unnecessary leading and trailing zeros. The server calculates averages from the combined sum and numeric count.
- Each claim returns up to 200 selected rows per batch. For ungrouped jobs, send one partial with `group` set to `null`. For `COUNT`, send `numericCount` as `0` and `sum` as `"0"`.
- The app rate-limits sign-in, uploads, job creation, other owner requests, worker enrollment, and token renewal. A throttled request returns `429` and a `Retry-After` header. The `ANALYSIS_RATE_*` settings in `application.properties` allow tuning. Batch claims and result submissions are exempt and require an authorized worker token.

## Verify

```powershell
.\mvnw.cmd test
```

The integration tests start the API on a random port with H2. They cover Swagger, Bearer expiry, rate limiting, CSV parsing, mixed spreadsheet and TSV uploads, invalid upload rollback, grouped results, concurrent claims, worker recovery, device renewal, and revocation.
