package com.ofs.ai.aftersales;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * 【人工确认 B：持久化售后任务的管理接口】
 * AfterSalesTools 或 POST /agent/tasks 创建 task-...，TaskStore 保存文件检查点。
 * approve 只记录批准，resume 才推进执行/结果查询；当前没有审批后自动调度。
 * 这些方法直接调用 Java 服务并向 HTTP 调用方返回任务 JSON，不调用模型，也不通过 Tool。
 * 与内存 act-... 的 ConfirmController 独立；ManualAgentController 只是另一种聊天循环入口。
 */
@RestController
@RequestMapping("/agent/tasks")
public class AfterSalesController {
    private final AfterSalesService service;
    public AfterSalesController(AfterSalesService service) {
        this.service = service;
    }
    @PostMapping
    public AfterSalesTask create(@RequestBody Create request) {
        return service.propose(request.orderId());
    }
    @GetMapping("/{id}")
    public AfterSalesTask get(@PathVariable String id) {
        return service.get(id);
    }
    /** 仅批准计划，不修改订单；下一步仍需显式请求 /resume。 */
    @PostMapping("/{id}/approve")
    public AfterSalesTask approve(@PathVariable String id, @RequestBody Approval request) {
        return service.approve(id, request.version());
    }
    /** 推进已批准任务；结果不确定的任务只查询，不盲目重发。未批准任务不会执行。 */
    @PostMapping("/{id}/resume")
    public AfterSalesTask resume(@PathVariable String id) {
        return service.resume(id);
    }
    @PostMapping("/{id}/withdraw")
    public AfterSalesTask withdraw(@PathVariable String id) {
        return service.withdraw(id);
    }
    @PostMapping("/{id}/replan")
    public AfterSalesTask replan(@PathVariable String id) {
        return service.replan(id);
    }
    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public java.util.Map<String, String> badRequest(IllegalArgumentException e) {
        return java.util.Map.of("error", e.getMessage());
    }
    public record Create(String orderId) {}
    public record Approval(long version) {}
}

