package com.paylite.ledger.filter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
public class CorrelationIdFilter extends OncePerRequestFilter {
    public static final String HEADER = "X-Correlation-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String id = req.getHeader(HEADER);
        if (id == null || !id.matches("[A-Za-z0-9._-]{1,64}")) id = UUID.randomUUID().toString();
        long start = System.nanoTime();
        MDC.put("correlationId", id);
        try {
            res.setHeader(HEADER, id);
            chain.doFilter(req, res);
            logCompletion(req, res.getStatus(), elapsedMillis(start));
        } catch (IOException | ServletException | RuntimeException | Error e) {
            // The servlet container may still change the HTTP status after this filter exits.
            log.error("event=http_aborted route={} exception={} durationMs={}",
                    route(req), e.getClass().getSimpleName(), elapsedMillis(start));
            throw e;
        } finally {
            MDC.remove("ledgerErrorCode");
            MDC.remove("correlationId");
        }
    }

    private static long elapsedMillis(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private static String route(HttpServletRequest req) {
        // Spring supplies the route template. Security can reject a request before MVC matches it.
        Object pattern = req.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        return pattern == null ? "unmapped" : pattern.toString();
    }

    private static void logCompletion(HttpServletRequest req, int status, long durationMs) {
        String code = MDC.get("ledgerErrorCode");
        if (code == null) {
            code = switch (status) {
                case 401 -> "UNAUTHORIZED";
                case 403 -> "FORBIDDEN";
                default -> "-";
            };
        }
        String method = req.getMethod();
        if (!method.matches("[A-Z]{1,16}")) method = "OTHER";
        Level level = status >= 500 ? Level.ERROR : status >= 400 ? Level.WARN : Level.INFO;
        log.atLevel(level).log("event=http_completed method={} route={} status={} code={} durationMs={}",
                method, route(req), status, code, durationMs);
    }
}
