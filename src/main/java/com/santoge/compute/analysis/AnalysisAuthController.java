package com.santoge.compute.analysis;

import com.santoge.compute.analysis.AnalysisApi.LoginRequest;
import com.santoge.compute.analysis.AnalysisApi.PoolEnrollmentResponse;
import com.santoge.compute.analysis.AnalysisApi.PoolRenewalRequest;
import com.santoge.compute.analysis.AnalysisApi.TokenResponse;
import com.santoge.compute.analysis.AnalysisApi.WorkerSessionRequest;
import com.santoge.compute.analysis.AnalysisApi.WorkerSessionResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Analysis authentication")
class AnalysisAuthController {

    private final AnalysisTokens tokens;
    private final AnalysisService analysis;
    private final WorkerPoolService pool;

    AnalysisAuthController(AnalysisTokens tokens, AnalysisService analysis, WorkerPoolService pool) {
        this.tokens = tokens;
        this.analysis = analysis;
        this.pool = pool;
    }

    @PostMapping(AnalysisSecurity.LOGIN_PATH)
    @Operation(summary = "Sign in as the analysis job owner")
    @ApiResponse(responseCode = "200", description = "Owner token issued", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Invalid username or password")
    @ApiResponse(responseCode = "429", description = "Login rate limit reached")
    TokenResponse login(@Valid @RequestBody LoginRequest request) {
        return tokens.login(request);
    }

    @PostMapping(AnalysisSecurity.JOIN_PATH)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Exchange a single-use invite for a job-scoped worker token")
    @ApiResponse(responseCode = "201", description = "Worker token issued", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Invalid, expired, or used invite")
    @ApiResponse(responseCode = "429", description = "Worker invite exchange rate limit reached")
    WorkerSessionResponse join(@Valid @RequestBody WorkerSessionRequest request) {
        return analysis.join(request);
    }

    @PostMapping(AnalysisSecurity.POOL_ENROLL_PATH)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Enroll a device using a one-time pool invite")
    @ApiResponse(responseCode = "201", description = "Device enrolled with a token and renewal key", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Invalid, expired, or used pool invite")
    @ApiResponse(responseCode = "429", description = "Worker enrollment rate limit reached")
    PoolEnrollmentResponse enroll(@Valid @RequestBody WorkerSessionRequest request) {
        return pool.enroll(request);
    }

    @PostMapping(AnalysisSecurity.POOL_RENEW_PATH)
    @Operation(summary = "Renew a pool worker's Bearer token with its device key")
    @ApiResponse(responseCode = "200", description = "Worker token renewed", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "Invalid or revoked renewal key")
    @ApiResponse(responseCode = "429", description = "Worker renewal rate limit reached")
    TokenResponse renew(@Valid @RequestBody PoolRenewalRequest request) {
        return pool.renew(request.renewalKey());
    }
}
