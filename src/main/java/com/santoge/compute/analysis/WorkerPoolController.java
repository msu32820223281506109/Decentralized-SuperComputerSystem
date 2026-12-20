package com.santoge.compute.analysis;

import java.util.UUID;

import com.santoge.compute.analysis.AnalysisApi.PoolClaimResponse;
import com.santoge.compute.analysis.AnalysisApi.PoolInviteResponse;
import com.santoge.compute.analysis.AnalysisApi.PoolStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(AnalysisSecurity.POOL_PATH)
@Tag(name = "Worker pool")
@SecurityRequirement(name = AnalysisSecurity.BEARER_SCHEME)
@ApiResponse(responseCode = "401", description = "Bearer token missing or expired")
@ApiResponse(responseCode = "403", description = "The token cannot perform this operation")
class WorkerPoolController {

    private final WorkerPoolService pool;

    WorkerPoolController(WorkerPoolService pool) {
        this.pool = pool;
    }

    @PostMapping("/invites")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create a one-time invite for a device to join the owner's pool")
    @ApiResponse(responseCode = "201", description = "Invite created", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "429", description = "Request rate limit reached")
    PoolInviteResponse invite(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return pool.invite(jwt.getSubject());
    }

    @GetMapping
    @Operation(summary = "List enrolled devices and their latest online status")
    @ApiResponse(responseCode = "200", description = "Pool status", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "429", description = "Request rate limit reached")
    PoolStatus status(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return pool.status(jwt.getSubject());
    }

    @DeleteMapping("/workers/{workerId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove a device from the pool and revoke its access")
    @ApiResponse(responseCode = "204", description = "Device removed")
    @ApiResponse(responseCode = "404", description = "Active device not found in the owner's pool")
    @ApiResponse(responseCode = "429", description = "Request rate limit reached")
    void disable(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt, @PathVariable UUID workerId) {
        pool.disable(jwt.getSubject(), workerId);
    }

    @PostMapping("/claims")
    @Operation(summary = "Check in and automatically claim work from the next eligible job",
            description = "Use a pool worker token. Each poll updates the device's last-seen time.")
    @ApiResponse(responseCode = "200", description = "Available work or a waiting status", useReturnTypeSchema = true)
    PoolClaimResponse claim(@Parameter(hidden = true) @AuthenticationPrincipal Jwt jwt) {
        return pool.claim(jwt.getClaimAsString("owner_id"), jwt.getSubject());
    }
}
