package com.ofs.ai;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 【人工确认 A：内存中的单次操作】
 * 支付/发货工具 → PendingActionStore（Map，act-...）→ POST /confirm → 复查状态并立即尝试执行。
 * 待确认项 10 分钟过期、重启丢失；取出删除后若执行请求失败，不会恢复该项。
 * 本接口不处理 task-... 售后任务，也不需要再调用 resume。
 * 持久化售后审批另见 aftersales.AfterSalesController；ManualAgentController 是代码循环演示而非审批入口。
 */
@RestController
public class ConfirmController {

    private static final Logger log = LoggerFactory.getLogger(ConfirmController.class);

    private final OrderTools orderTools;

    public ConfirmController(OrderTools orderTools) {
        this.orderTools = orderTools;
    }

    @PostMapping("/confirm")
    public String confirm(@RequestParam String actionId) {
        log.info("✅ [人工确认] 执行 actionId={}", actionId);
        return orderTools.confirm(actionId);
    }
}
