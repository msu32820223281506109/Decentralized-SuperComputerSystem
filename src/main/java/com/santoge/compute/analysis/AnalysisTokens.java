package com.santoge.compute.analysis;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.santoge.compute.analysis.AnalysisApi.LoginRequest;
import com.santoge.compute.analysis.AnalysisApi.TokenResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class AnalysisTokens {

    private final PasswordEncoder passwords = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final JwtEncoder encoder;
    private final Clock clock;
    private final String owner;
    private final String passwordHash;
    private final boolean ownerConfigured;
    private final Duration tokenLifetime;

    AnalysisTokens(JwtEncoder encoder, Clock clock,
                   @Value("${analysis.owner.username}") String owner,
                   @Value("${analysis.owner.password}") String password,
                   @Value("${analysis.jwt.minutes}") int tokenMinutes) {
        if (owner.isBlank() || owner.length() > 128 || tokenMinutes < 1) {
            throw new IllegalArgumentException("Configure a valid analysis username and a positive token lifetime.");
        }
        this.encoder = encoder;
        this.clock = clock;
        this.owner = owner;
        this.ownerConfigured = !password.isBlank();
        this.passwordHash = passwords.encode(ownerConfigured ? password : UUID.randomUUID().toString());
        this.tokenLifetime = Duration.ofMinutes(tokenMinutes);
    }

    TokenResponse login(LoginRequest request) {
        boolean correctPassword = passwords.matches(request.password(), passwordHash);
        if (!ownerConfigured || !correctPassword || !owner.equals(request.username())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid username or password.");
        }
        return issue(owner, "owner", Map.of());
    }

    TokenResponse worker(UUID workerId, UUID jobId) {
        return issue(workerId.toString(), "worker", Map.of("job_id", jobId.toString()));
    }

    TokenResponse poolWorker(String workerId, String ownerId) {
        return issue(workerId, AnalysisSecurity.POOL_WORKER_SCOPE, Map.of("owner_id", ownerId));
    }

    private TokenResponse issue(String subject, String scope, Map<String, Object> attributes) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(tokenLifetime).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder().issuer(AnalysisSecurity.ISSUER).subject(subject)
                .issuedAt(now).expiresAt(expiresAt).claim("scope", scope).claims(values -> values.putAll(attributes));
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
        return new TokenResponse(token, "Bearer", expiresAt);
    }
}
