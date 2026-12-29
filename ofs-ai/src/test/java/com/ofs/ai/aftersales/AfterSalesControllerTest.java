package com.ofs.ai.aftersales;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.nio.file.Path;
import java.util.Arrays;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AfterSalesControllerTest {
    @TempDir Path directory;

    @Test void onlyAuthenticatedHumanCanApproveOrResumeAndModelHasNoExecutionTool() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var orders = new AfterSalesServiceTest.FakeOrders();
        try (var store = new TaskStore(directory.toString(), mapper)) {
            var service = new AfterSalesService(store, orders, "user1");
            var task = service.propose("ORD-1");
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new AfterSalesController(service))
                    .addFilters(new AfterSalesAuthenticationFilter("secret")).build();
            mvc.perform(get("/agent/tasks/{id}", task.id())).andExpect(status().isForbidden());
            mvc.perform(post("/agent/tasks/{id}/approve", task.id())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1}"))
                    .andExpect(status().isForbidden());
            mvc.perform(post("/agent/tasks/{id}/resume", task.id())
                    .header("X-Agent-Key", "wrong")).andExpect(status().isForbidden());
            assertThat(orders.writes).isZero();
            mvc.perform(post("/agent/tasks/{id}/approve", task.id()).header("X-Agent-Key", "secret")
                    .contentType(MediaType.APPLICATION_JSON).content("{\"version\":1}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
            mvc.perform(post("/agent/tasks/{id}/resume", task.id()).header("X-Agent-Key", "secret"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
            assertThat(orders.writes).isEqualTo(1);
            assertThat(Arrays.stream(AfterSalesTools.class.getDeclaredMethods())
                    .filter(m -> m.isAnnotationPresent(Tool.class)).map(java.lang.reflect.Method::getName))
                    .containsExactlyInAnyOrder("proposeAfterSales", "queryAfterSales");
            assertThat(com.ofs.ai.OrderTools.class.getMethod("cancelOrder", String.class).isAnnotationPresent(Tool.class))
                    .isFalse();
        }
    }

    @Test void missingConfigurationFailsClosed() throws Exception {
        try (var store = new TaskStore(directory.toString(), new ObjectMapper().findAndRegisterModules())) {
            var service = new AfterSalesService(store, new AfterSalesServiceTest.FakeOrders(), "user1");
            MockMvc mvc = MockMvcBuilders.standaloneSetup(new AfterSalesController(service))
                    .addFilters(new AfterSalesAuthenticationFilter("")).build();
            mvc.perform(post("/agent/tasks").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"orderId\":\"ORD-1\"}")).andExpect(status().isServiceUnavailable());
        }
    }
}

