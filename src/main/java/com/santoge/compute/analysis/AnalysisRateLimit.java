package com.santoge.compute.analysis;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

final class AnalysisRateLimit extends OncePerRequestFilter {

    private final Clock clock;
    private final int loginLimit;
    private final int inviteLimit;
    private final int uploadLimit;
    private final int jobLimit;
    private final int ownerLimit;
    private final int workerLimit;
    private final Cache<Key, Window> windows = Caffeine.newBuilder()
            .expireAfterAccess(Duration.ofMinutes(2)).maximumSize(10000).build();

    AnalysisRateLimit(Clock clock, int loginLimit, int inviteLimit, int uploadLimit, int jobLimit,
                      int ownerLimit, int workerLimit) {
        if (Math.min(Math.min(loginLimit, inviteLimit), Math.min(uploadLimit, jobLimit)) < 1
                || ownerLimit < 1 || workerLimit < 1) {
            throw new IllegalArgumentException("Analysis rate limits must be positive.");
        }
        this.clock = clock;
        this.loginLimit = loginLimit;
        this.inviteLimit = inviteLimit;
        this.uploadLimit = uploadLimit;
        this.jobLimit = jobLimit;
        this.ownerLimit = ownerLimit;
        this.workerLimit = workerLimit;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Bucket bucket = bucket(request);
        if (bucket != null) {
            long seconds = clock.instant().getEpochSecond();
            long minute = Math.floorDiv(seconds, 60);
            Window window = windows.asMap().compute(bucket.key(), (key, previous) -> {
                if (previous == null || previous.minute() != minute) {
                    return new Window(minute, 1);
                }
                return new Window(minute, Math.min(bucket.limit() + 1, previous.count() + 1));
            });
            if (window.count() > bucket.limit()) {
                response.setStatus(429);
                response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(60 - Math.floorMod(seconds, 60)));
                response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                response.getWriter().write("""
                        {"status":429,"title":"Too Many Requests","detail":"Retry after the rate limit window resets."}
                        """);
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private Bucket bucket(HttpServletRequest request) {
        String path = request.getServletPath();
        boolean post = "POST".equals(request.getMethod());
        if (post && AnalysisSecurity.LOGIN_PATH.equals(path)) {
            return new Bucket(new Key("login", request.getRemoteAddr()), loginLimit);
        }
        if (post && (AnalysisSecurity.JOIN_PATH.equals(path) || AnalysisSecurity.POOL_ENROLL_PATH.equals(path)
                || AnalysisSecurity.POOL_RENEW_PATH.equals(path))) {
            return new Bucket(new Key("join", request.getRemoteAddr()), inviteLimit);
        }
        if (!(SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken jwt)) {
            return null;
        }
        String subject = jwt.getToken().getSubject();
        String scope = jwt.getToken().getClaimAsString("scope");
        if ("worker".equals(scope) || AnalysisSecurity.POOL_WORKER_SCOPE.equals(scope)) {
            return new Bucket(new Key("worker", subject), workerLimit);
        }
        if (post && (AnalysisSecurity.API + "/datasets").equals(path)) {
            return new Bucket(new Key("upload", subject), uploadLimit);
        }
        if (post && (AnalysisSecurity.API + "/jobs").equals(path)) {
            return new Bucket(new Key("create-job", subject), jobLimit);
        }
        return new Bucket(new Key("owner", subject), ownerLimit);
    }

    private record Key(String group, String principal) {
    }

    private record Bucket(Key key, int limit) {
    }

    private record Window(long minute, int count) {
    }
}
