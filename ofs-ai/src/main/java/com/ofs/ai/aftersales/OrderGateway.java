package com.ofs.ai.aftersales;

import java.math.BigDecimal;

public interface OrderGateway {
    record OrderSnapshot(String orderId, String userId, String state, long version, BigDecimal totalAmount) {}
    OrderSnapshot read(String orderId);
    void cancelUnpaid(String orderId, String owner, long expectedVersion);
}

