package com.ofs.ai.aftersales;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

/**
 * 【人工确认 B 的模型工具入口：只提案和查询，不批准、不执行】
 * 同时供 /chat（框架循环）和 /agent/manual（代码循环）使用，是两个可选入口，不是两次审批。
 * 返回 AfterSalesTask 作为工具结果交给模型组织回答；人工后续操作另走 AfterSalesController。
 */
@Component
public class AfterSalesTools {
    private final AfterSalesService service;
    public AfterSalesTools(AfterSalesService service) { this.service = service; }

    @Tool(description = "申请取消订单/售后：创建可恢复任务并返回任务ID及审批计划。只提案，不执行。已支付退款、已发货退货目前转人工。审批必须由用户在独立接口完成，不能用其他工具绕过。")
    public AfterSalesTask proposeAfterSales(String orderId) { return service.propose(orderId); }

    @Tool(description = "查询售后任务及审计记录，严格按结果说明状态；EXECUTING 表示结果未确认，不能宣称成功。")
    public AfterSalesTask queryAfterSales(String taskId) { return service.get(taskId); }
}

