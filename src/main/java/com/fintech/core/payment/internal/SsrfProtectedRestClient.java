package com.fintech.core.payment.internal;

import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.Objects;

@Component
public final class SsrfProtectedRestClient {

    private final RestClient restClient;

    public SsrfProtectedRestClient(RestClient.Builder restClientBuilder) {
        this.restClient = restClientBuilder.build();
    }

    public String get(URI uri) {
        Objects.requireNonNull(uri, "uri must not be null");
        return restClient.get()
                .uri(uri)
                .retrieve()
                .body(String.class);
    }
}
