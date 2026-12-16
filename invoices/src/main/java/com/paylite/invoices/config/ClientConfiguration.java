package com.paylite.invoices.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class ClientConfiguration {

    @Bean
    RestClient paymentRestClient(
            RestClient.Builder builder,
            @Value("${paylite.payment.base-url}") String baseUrl,
            @Value("${paylite.payment.connect-timeout:PT3S}") Duration connectTimeout,
            @Value("${paylite.payment.read-timeout:PT15S}") Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(readTimeout);
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }

    @Bean
    RestClient exchangeRateRestClient(RestClient.Builder builder,
                                      @Value("${paylite.exchange.base-url}") String baseUrl,
                                      @Value("${paylite.exchange.connect-timeout:PT2S}") Duration connectTimeout,
                                      @Value("${paylite.exchange.read-timeout:PT3S}") Duration readTimeout) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(readTimeout);
        return builder.baseUrl(baseUrl).requestFactory(requestFactory).build();
    }
}
