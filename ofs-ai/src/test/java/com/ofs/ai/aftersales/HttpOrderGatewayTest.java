package com.ofs.ai.aftersales;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class HttpOrderGatewayTest {
    @Test void clientAutomaticallyAttachesCredentialToRequests() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://order.test");
        var server = MockRestServiceServer.bindTo(builder).build();
        var gateway = new HttpOrderGateway(builder, "secret");
        server.expect(requestTo("http://order.test/order/ORD-1"))
                .andExpect(header("X-Agent-Key", "secret"))
                .andRespond(withSuccess("""
                        {"orderId":"ORD-1","userId":"user1","state":"SUBMITTED","version":1,"totalAmount":99}
                        """, MediaType.APPLICATION_JSON));
        server.expect(requestTo("http://order.test/internal/agent/orders/ORD-1/cancel-unpaid"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Agent-Key", "secret"))
                .andExpect(content().json("{\"userId\":\"user1\",\"expectedVersion\":1}"))
                .andRespond(withSuccess());
        gateway.read("ORD-1");
        gateway.cancelUnpaid("ORD-1", "user1", 1);
        server.verify();
    }

    @Test void unconfiguredCredentialPreventsOutgoingWrite() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://order.test");
        var server = MockRestServiceServer.bindTo(builder).build();
        var gateway = new HttpOrderGateway(builder, "");
        assertThatThrownBy(() -> gateway.cancelUnpaid("ORD-1", "user1", 1))
                .isInstanceOf(IllegalStateException.class);
        server.verify();
    }
}

