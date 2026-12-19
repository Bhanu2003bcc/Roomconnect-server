package com.roomconnect.shared.config;

import java.time.Duration;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class RestClientConfig {
    @Bean
    public RestClient restClient() {
        return buildRestClient(Duration.ofSeconds(5), Duration.ofSeconds(10));
    }

    @Bean(name = "salesforceRestClient")
    public RestClient salesforceRestClient(SalesforceProperties salesforceProperties) {
        return buildRestClient(
                salesforceProperties.getConnectTimeout(),
                salesforceProperties.getReadTimeout()
        );
    }

    @Bean(name = "aiRestClient")
    public RestClient aiRestClient(AiProperties aiProperties) {
        return buildRestClient(
                aiProperties.getConnectTimeout(),
                aiProperties.getReadTimeout()
        );
    }

    private RestClient buildRestClient(Duration connectTimeout, Duration readTimeout) {
        var httpClient = java.net.http.HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .build();

        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);

        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }
}