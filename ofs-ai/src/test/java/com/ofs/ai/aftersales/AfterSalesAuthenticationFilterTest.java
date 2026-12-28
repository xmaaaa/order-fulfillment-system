package com.ofs.ai.aftersales;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.assertThat;

class AfterSalesAuthenticationFilterTest {
    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"wrong"})
    void invalidCredentialsNeverReachBusinessCode(String credential) throws Exception {
        var request = new MockHttpServletRequest("POST", "/agent/tasks/some-task/resume");
        if (credential != null) request.addHeader("X-Agent-Key", credential);
        var response = new MockHttpServletResponse();
        var invoked = new AtomicBoolean();
        new AfterSalesAuthenticationFilter("secret").doFilter(request, response, (req, res) -> invoked.set(true));
        assertThat(response.getStatus()).isEqualTo(403);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(invoked).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/agent/tasks", "/agent/tasks/", "/agent/tasks;v=1/task", "/agent/tasks/task"})
    void entireNamespaceIsProtectedIncludingContextPath(String path) throws Exception {
        var request = new MockHttpServletRequest("POST", "/ofs" + path);
        request.setContextPath("/ofs");
        var response = new MockHttpServletResponse();
        new AfterSalesAuthenticationFilter("secret").doFilter(request, response, (req, res) -> {
            throw new AssertionError("Unauthenticated request reached the controller");
        });
        assertThat(response.getStatus()).isEqualTo(403);
    }

    @Test void validCredentialContinuesFilterChain() throws Exception {
        var request = new MockHttpServletRequest("POST", "/agent/tasks/task");
        request.addHeader("X-Agent-Key", "secret");
        var response = new MockHttpServletResponse();
        var invoked = new AtomicBoolean();
        new AfterSalesAuthenticationFilter("secret").doFilter(request, response, (req, res) -> invoked.set(true));
        assertThat(invoked).isTrue();
    }

    @Test void unsetKeyDisablesProtectedEndpointsButDoesNotAffectOtherPaths() throws Exception {
        var filter = new AfterSalesAuthenticationFilter("");
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("GET", "/agent/tasks"), response, (req, res) -> {
            throw new AssertionError("Unconfigured authentication must reject requests");
        });
        assertThat(response.getStatus()).isEqualTo(503);

        for (String path : new String[]{"/actuator/health", "/agent/tasks-other"}) {
            var invoked = new AtomicBoolean();
            filter.doFilter(new MockHttpServletRequest("GET", path), new MockHttpServletResponse(),
                    (req, res) -> invoked.set(true));
            assertThat(invoked).isTrue();
        }
    }
}



