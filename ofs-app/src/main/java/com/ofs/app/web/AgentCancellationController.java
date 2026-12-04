package com.ofs.app.web;

import com.ofs.domain.order.domain.model.Order;
import com.ofs.domain.order.domain.model.OrderId;
import com.ofs.domain.order.domain.service.OrderDomainService;
import com.ofs.domain.shared.event.OrderEventPayloads;
import com.ofs.domain.transaction.localmessage.LocalMessageTxSupport;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Compare-and-set at the business write, not merely a read-before-write check in the Agent. */
@RestController
@RequestMapping("/internal/agent/orders")
public class AgentCancellationController {
    private final OrderDomainService orders;
    private final LocalMessageTxSupport outbox;

    public AgentCancellationController(OrderDomainService orders, LocalMessageTxSupport outbox) {
        this.orders = orders;
        this.outbox = outbox;
    }

    @PostMapping("/{id}/cancel-unpaid")
    public Map<String, Object> cancel(@PathVariable String id, @RequestBody Cancellation request) {
        outbox.executeInLocalTx(() -> {
            orders.cancelUnpaid(new OrderId(id), request.userId(), request.expectedVersion());
        }, () -> {
            Order order = orders.getOrder(new OrderId(id));
            return new LocalMessageTxSupport.OutboxRecord(id, "OrderCancelled",
                    OrderEventPayloads.cancelled(id, order.getUserId(), order.getVersion()), "order.cancelled");
        });
        return Map.of("state", "CANCELLED");
    }

    public record Cancellation(String userId, long expectedVersion) {}
}
