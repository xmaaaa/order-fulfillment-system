package com.ofs.ai;

import com.ofs.ai.aftersales.AfterSalesTools;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 【代码控制工具循环的演示入口，不是人工审批入口】
 * manual 表示开发者手写模型/工具循环，不表示真人逐步批准。
 * 模型提出工具调用后，由本类 Java 代码执行工具、回填结果、再次请求模型；当前只记录日志后直接执行。
 * 对照 ChatController：那里由 Spring AI 自动完成同一个循环。两个 Controller 互不调用，任选一个入口。
 *
 * 工具执行后是否需要真人确认，是工具本身的业务规则，与使用哪个聊天入口无关：
 * 1. OrderTools.payOrder/shipOrder → PendingActionStore（内存）→ 人调 POST /confirm 后立即尝试执行。
 * 2. AfterSalesTools.proposeAfterSales → TaskStore（文件）→ 人调 approve，再调 resume 执行。
 * 两套确认流程相互独立，均不会由本类自动批准。工具返回“待确认”后，模型可结束本轮回答。
 */
@RestController
public class ManualAgentController {

    private static final Logger log = LoggerFactory.getLogger(ManualAgentController.class);

    private final ChatModel chatModel;                  // 底层模型（DeepSeek），比 ChatClient 更贴近协议
    private final ToolCallingManager toolCallingManager; // 负责真正执行工具调用的组件
    private final OrderTools orderTools;
    private final KnowledgeTools knowledgeTools;
    private final AfterSalesTools afterSalesTools;

    public ManualAgentController(ChatModel chatModel,
                                 ToolCallingManager toolCallingManager,
                                 OrderTools orderTools,
                                 KnowledgeTools knowledgeTools, AfterSalesTools afterSalesTools) {
        this.chatModel = chatModel;
        this.toolCallingManager = toolCallingManager;
        this.orderTools = orderTools;
        this.knowledgeTools = knowledgeTools;
        this.afterSalesTools = afterSalesTools;
    }

    @GetMapping("/agent/manual")
    public String manual(@RequestParam String message) {

        // ★ 关键：internalToolExecutionEnabled(false) → 框架不自动执行工具，把控制权交回我们
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(ToolCallbacks.from(orderTools, knowledgeTools, afterSalesTools))
                .internalToolExecutionEnabled(false)
                .build();

        Prompt prompt = new Prompt(List.of(new UserMessage(message)), options);
        ChatResponse response = chatModel.call(prompt);

        int round = 0;
        // 代码控制循环：检查工具请求 → 执行工具 → 回填结果 → 再问模型，没有真人等待环节。
        while (response.hasToolCalls()) {
            round++;
            if (round > 8) return "工具调用达到 8 轮上限。售后任务可凭任务 ID 查询或恢复；不要重复创建。";

            // 模型已提出工具调用，但尚未执行。此处可以加入确定性的权限/参数校验。
            List<AssistantMessage.ToolCall> calls = response.getResult().getOutput().getToolCalls();
            for (AssistantMessage.ToolCall c : calls) {
                log.info("[代码控制循环·第{}轮] 模型请求工具: {} 参数={}", round, c.name(), c.arguments());
            }
            log.info("[代码控制循环·第{}轮] 执行工具；敏感工具只登记待确认操作或任务", round);

            // 调用工具 ≠ 完成业务操作：支付/发货工具返回 actionId，售后提案工具返回 taskId。
            // 不在此处调用 confirm/approve/resume，真人确认通过各自的 HTTP 接口完成。
            ToolExecutionResult toolResult = toolCallingManager.executeToolCalls(prompt, response);

            // 带着工具结果组成下一轮 prompt，继续问模型
            prompt = new Prompt(toolResult.conversationHistory(), options);
            response = chatModel.call(prompt);
        }

        // 循环结束（模型不再要求调工具）→ 这就是最终答复
        return response.getResult().getOutput().getText();
    }
}
