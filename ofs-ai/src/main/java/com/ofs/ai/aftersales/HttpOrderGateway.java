package com.ofs.ai.aftersales;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import java.util.Map;

@Component
public class HttpOrderGateway implements OrderGateway {
    private final RestClient client;
    private final String apiKey;

    @org.springframework.beans.factory.annotation.Autowired
    public HttpOrderGateway(@Value("${order-system.base-url:http://localhost:8888}") String baseUrl,
            @Value("${after-sales.api-key:}") String apiKey) {
        this(clientBuilder(baseUrl), apiKey);
    }

    HttpOrderGateway(RestClient.Builder builder, String apiKey) {
        client = builder.defaultHeader("X-Agent-Key", apiKey).build();
        this.apiKey = apiKey;
    }

    private static RestClient.Builder clientBuilder(String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        return RestClient.builder().baseUrl(baseUrl).requestFactory(factory);
    }
    public OrderSnapshot read(String id) {
        OrderSnapshot order = client.get().uri("/order/{id}", id).retrieve().body(OrderSnapshot.class);
        if (order == null || !id.equals(order.orderId()) || order.state() == null || order.totalAmount() == null) {
            throw new IllegalStateException("Invalid order response");
        }
        return order;
    }
    public void cancelUnpaid(String id, String owner, long version) {
        if (apiKey.isBlank()) throw new IllegalStateException("Agent API key not configured");
        client.post().uri("/internal/agent/orders/{id}/cancel-unpaid", id)
                .body(Map.of("userId", owner, "expectedVersion", version))
                .retrieve().toBodilessEntity();
    }
}

