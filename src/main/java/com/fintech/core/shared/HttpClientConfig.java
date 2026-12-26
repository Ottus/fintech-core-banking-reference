package com.fintech.core.shared;

import org.springframework.boot.http.client.InetAddressFilter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class HttpClientConfig {

    @Bean
    public InetAddressFilter externalInetAddressFilter() {
        return InetAddressFilter.externalAddresses();
    }
}
