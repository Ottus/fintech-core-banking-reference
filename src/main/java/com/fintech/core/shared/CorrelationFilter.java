package com.fintech.core.shared;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationFilter extends OncePerRequestFilter {

    public static final String HEADER_NAME = "X-Correlation-ID";
    private static final int MAX_CORRELATION_ID_LENGTH = 64;

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String correlationId = resolveSafeCorrelationId(request.getHeader(HEADER_NAME));

        response.setHeader(HEADER_NAME, correlationId);
        CorrelationInfo info = new CorrelationInfo(correlationId, null);

        AtomicReference<ServletException> servletEx = new AtomicReference<>();
        AtomicReference<IOException> ioEx = new AtomicReference<>();

        MDC.put("correlationId", correlationId);
        try {
            ScopedValue.where(CorrelationContext.CURRENT, info).run(() -> {
                try {
                    filterChain.doFilter(request, response);
                } catch (ServletException ex) {
                    servletEx.set(ex);
                } catch (IOException ex) {
                    ioEx.set(ex);
                }
            });
        } finally {
            MDC.remove("correlationId");
        }

        if (servletEx.get() != null) {
            throw servletEx.get();
        }
        if (ioEx.get() != null) {
            throw ioEx.get();
        }
    }

    private static String resolveSafeCorrelationId(String incoming) {
        if (incoming == null || incoming.isBlank() || incoming.length() > MAX_CORRELATION_ID_LENGTH) {
            return UUID.randomUUID().toString();
        }
        StringBuilder clean = new StringBuilder(incoming.length());
        for (int i = 0; i < incoming.length(); i++) {
            char ch = incoming.charAt(i);
            boolean allowed = (ch >= 'A' && ch <= 'Z')
                    || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9')
                    || ch == '.'
                    || ch == '_'
                    || ch == '-';
            if (!allowed) {
                return UUID.randomUUID().toString();
            }
            clean.append(ch);
        }
        return clean.toString();
    }
}
