package com.fintech.core.auth.internal;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.server.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatchers;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@EnableConfigurationProperties(JwtProperties.class)
public class SecurityConfig implements ApplicationListener<WebServerInitializedEvent> {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final Environment environment;
    private final int configuredManagementPort;
    private volatile int resolvedManagementPort = -1;

    public SecurityConfig(
            JwtAuthenticationFilter jwtAuthenticationFilter,
            Environment environment,
            @Value("${management.server.port:8081}") int configuredManagementPort) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.environment = environment;
        this.configuredManagementPort = configuredManagementPort;
    }

    @Override
    public void onApplicationEvent(WebServerInitializedEvent event) {
        String namespace = WebServerApplicationContext.getServerNamespace(event.getApplicationContext());
        if ("management".equals(namespace)) {
            this.resolvedManagementPort = event.getWebServer().getPort();
        }
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) {
        PathPatternRequestMatcher.Builder mvc = PathPatternRequestMatcher.withDefaults();
        RequestMatcher mgmtPortMatcher = this::isManagementPort;

        RequestMatcher mgmtHealthMatcher = RequestMatchers.allOf(
                mgmtPortMatcher,
                RequestMatchers.anyOf(
                        mvc.matcher(HttpMethod.GET, "/actuator/health"),
                        mvc.matcher(HttpMethod.GET, "/actuator/health/**")));

        RequestMatcher mgmtAdminActuatorMatcher = RequestMatchers.allOf(
                mgmtPortMatcher,
                RequestMatchers.anyOf(
                        mvc.matcher("/actuator/info"),
                        mvc.matcher("/actuator/prometheus"),
                        mvc.matcher("/actuator/**")));

        boolean isProd = environment.acceptsProfiles(Profiles.of("prod"));

        http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(eh -> eh.authenticationEntryPoint(
                        new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers(mgmtHealthMatcher).permitAll();
                    auth.requestMatchers(mgmtAdminActuatorMatcher).hasRole("ADMIN");
                    auth.requestMatchers("/actuator/**").denyAll();

                    auth.requestMatchers(
                            HttpMethod.POST,
                            "/api/v1/auth/register",
                            "/api/v1/auth/login",
                            "/api/v1/auth/refresh",
                            "/api/v1/payments/webhooks/nip").permitAll();

                    if (!isProd) {
                        auth.requestMatchers(
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html").permitAll();
                    }

                    auth.requestMatchers("/api/v1/**").authenticated();
                    auth.anyRequest().denyAll();
                });

        return http.build();
    }

    private boolean isManagementPort(HttpServletRequest request) {
        int effectiveMgmtPort = resolvedManagementPort > 0 ? resolvedManagementPort : configuredManagementPort;
        return effectiveMgmtPort > 0 && request.getLocalPort() == effectiveMgmtPort;
    }
}
