package com.fintech.core.payment;

import com.fintech.core.IntegrationTestSupport;
import com.fintech.core.payment.internal.SsrfProtectedRestClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.http.client.FilteredHostException;
import org.springframework.boot.http.client.InetAddressFilter;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.client.RestClient;

import java.net.InetAddress;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SsrfFilterTest extends IntegrationTestSupport {

    @Autowired
    private SsrfProtectedRestClient ssrfProtectedRestClient;

    @Autowired
    private RestClient.Builder restClientBuilder;

    @Autowired
    private InetAddressFilter inetAddressFilter;

    @LocalServerPort
    private int localServerPort;

    @Test
    void blocksImdsLoopbackAndPrivateRfc1918AddressesBeforeConnecting() throws Exception {
        assertThat(inetAddressFilter.matches(InetAddress.getByName("169.254.169.254"))).isFalse();
        assertThat(inetAddressFilter.matches(InetAddress.getByName("127.0.0.1"))).isFalse();
        assertThat(inetAddressFilter.matches(InetAddress.getByName("10.0.0.1"))).isFalse();
        assertThat(inetAddressFilter.matches(InetAddress.getByName("192.168.1.1"))).isFalse();
        assertThat(inetAddressFilter.matches(InetAddress.getByName("172.16.0.1"))).isFalse();

        // Cloud metadata endpoint
        assertThatThrownBy(() -> ssrfProtectedRestClient.get(
                URI.create("http://169.254.169.254/latest/meta-data/")))
                .isInstanceOf(FilteredHostException.class);

        // Live local Tomcat port on loopback MUST be rejected by InetAddressFilter before connecting
        assertThatThrownBy(() -> ssrfProtectedRestClient.get(
                URI.create("http://127.0.0.1:" + localServerPort + "/api/v1/auth/me")))
                .isInstanceOf(FilteredHostException.class);

        // Standard port 8080 loopback
        RestClient directClient = restClientBuilder.build();
        assertThatThrownBy(() -> directClient.get()
                .uri("http://127.0.0.1:8080/api/v1/auth/me")
                .retrieve()
                .body(String.class))
                .isInstanceOf(FilteredHostException.class);

        // RFC1918 private network addresses
        assertThatThrownBy(() -> ssrfProtectedRestClient.get(
                URI.create("http://10.0.0.1/internal")))
                .isInstanceOf(FilteredHostException.class);

        assertThatThrownBy(() -> ssrfProtectedRestClient.get(
                URI.create("http://192.168.1.1/admin")))
                .isInstanceOf(FilteredHostException.class);
    }
}
