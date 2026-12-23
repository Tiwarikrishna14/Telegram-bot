package com.smartai.telegrambot.config;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

@Configuration
public class RestClientConfig {
    @Bean
    RestClient telegramRestClient() {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        var requests = new JdkClientHttpRequestFactory(http);
        requests.setReadTimeout(Duration.ofSeconds(65));
        // A best-effort typing action must not wait for the long polling timeout.
        var actions = new JdkClientHttpRequestFactory(http);
        actions.setReadTimeout(Duration.ofSeconds(1));
        return RestClient.builder()
                .requestFactory(
                        (uri, method) ->
                                (uri.getPath().endsWith("/sendChatAction") ? actions : requests)
                                        .createRequest(uri, method))
                .build();
    }
}
