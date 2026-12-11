package com.paylite.invoices.config;

import org.springframework.beans.factory.annotation.Value;


import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.JdkClientHttpRequestFactory;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
public class ClientConfiguration {

    @Bean
    RestClient paymentRestClient(RestClient.Builder builder,
                                 @Value("${paylite.payment.base-url}") String baseUrl) {
        return builder.baseUrl(baseUrl).build();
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
