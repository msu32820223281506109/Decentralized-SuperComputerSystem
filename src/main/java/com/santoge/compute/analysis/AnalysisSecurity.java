package com.santoge.compute.analysis;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@SecurityScheme(name = AnalysisSecurity.BEARER_SCHEME, type = SecuritySchemeType.HTTP,
        scheme = "bearer", bearerFormat = "JWT")
class AnalysisSecurity {

    static final String API = "/api/v1/analysis";
    static final String BEARER_SCHEME = "analysisBearer";
    static final String ISSUER = "urn:santoge:analysis";
    static final String LOGIN_PATH = API + "/auth/login";
    static final String JOIN_PATH = API + "/worker-sessions";
    static final String POOL_PATH = API + "/worker-pool";
    static final String POOL_ENROLL_PATH = POOL_PATH + "/enroll";
    static final String POOL_RENEW_PATH = POOL_PATH + "/sessions";
    static final String POOL_WORKER_SCOPE = "pool_worker";

    @Bean
    SecurityFilterChain apiSecurity(HttpSecurity http, Clock clock,
                                    @Value("${analysis.rate.login}") int loginLimit,
                                    @Value("${analysis.rate.invite}") int inviteLimit,
                                    @Value("${analysis.rate.upload}") int uploadLimit,
                                    @Value("${analysis.rate.create-job}") int jobLimit,
                                    @Value("${analysis.rate.owner}") int ownerLimit,
                                    @Value("${analysis.rate.worker}") int workerLimit) throws Exception {
        return http.securityMatcher("/api/**")
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, LOGIN_PATH, JOIN_PATH, POOL_ENROLL_PATH, POOL_RENEW_PATH)
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, API + "/jobs/{jobId}/claims").hasAuthority("SCOPE_worker")
                        .requestMatchers(HttpMethod.POST, POOL_PATH + "/claims")
                        .hasAuthority("SCOPE_" + POOL_WORKER_SCOPE)
                        .requestMatchers(HttpMethod.PUT, API + "/jobs/{jobId}/batches/{batchId}/result")
                        .hasAnyAuthority("SCOPE_worker", "SCOPE_" + POOL_WORKER_SCOPE)
                        .anyRequest().hasAuthority("SCOPE_owner"))
                .oauth2ResourceServer(resource -> resource.jwt(Customizer.withDefaults()))
                .addFilterAfter(new AnalysisRateLimit(clock, loginLimit, inviteLimit, uploadLimit, jobLimit,
                        ownerLimit, workerLimit), BearerTokenAuthenticationFilter.class)
                .build();
    }

    @Bean
    SecretKey analysisSigningKey(@Value("${analysis.jwt.secret}") String encoded) {
        byte[] bytes;
        if (encoded.isBlank()) {
            bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
        } else {
            bytes = Base64.getDecoder().decode(encoded.strip());
        }
        if (bytes.length < 32) {
            throw new IllegalArgumentException("ANALYSIS_JWT_SECRET must encode at least 32 bytes in Base64.");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtEncoder analysisJwtEncoder(SecretKey key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    JwtDecoder analysisJwtDecoder(SecretKey key, Clock clock) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        JwtTimestampValidator timestamps = new JwtTimestampValidator(Duration.ZERO);
        timestamps.setClock(clock);
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(timestamps,
                new JwtClaimValidator<>("iss", ISSUER::equals),
                new JwtClaimValidator<>("sub", subject -> subject instanceof String name && !name.isBlank()),
                new JwtClaimValidator<>("exp", expiresAt -> expiresAt instanceof java.time.Instant instant
                        && instant.isAfter(clock.instant()))));
        return decoder;
    }
}
