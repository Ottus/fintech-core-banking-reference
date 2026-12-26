package com.fintech.core.auth.internal;

import com.fintech.core.auth.AuthenticatedActor;
import com.fintech.core.shared.CorrelationContext;
import com.fintech.core.shared.CorrelationInfo;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtService jwtService;

    public JwtAuthenticationFilter(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String authHeader = new ServletServerHttpRequest(request)
                .getHeaders()
                .getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            filterChain.doFilter(request, response);
            return;
        }

        String token = authHeader.substring(BEARER_PREFIX.length()).trim();
        Optional<AuthenticatedActor> maybeActor = jwtService.authenticateToken(token);
        if (maybeActor.isEmpty()) {
            SecurityContextHolder.clearContext();
            filterChain.doFilter(request, response);
            return;
        }

        AuthenticatedActor actor = maybeActor.get();
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                actor,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_" + actor.role().name())));
        authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
        SecurityContextHolder.getContext().setAuthentication(authentication);

        CorrelationInfo updatedInfo = CorrelationContext.current()
                .map(info -> info.withActorId(actor.userId()))
                .orElseGet(() -> new CorrelationInfo(CorrelationContext.correlationIdOrDefault(), actor.userId()));

        AtomicReference<ServletException> servletEx = new AtomicReference<>();
        AtomicReference<IOException> ioEx = new AtomicReference<>();
        ScopedValue.where(CorrelationContext.CURRENT, updatedInfo).run(() -> {
            try {
                filterChain.doFilter(request, response);
            } catch (ServletException ex) {
                servletEx.set(ex);
            } catch (IOException ex) {
                ioEx.set(ex);
            }
        });

        if (servletEx.get() != null) {
            throw servletEx.get();
        }
        if (ioEx.get() != null) {
            throw ioEx.get();
        }
    }
}
