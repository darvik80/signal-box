package dev.cogitor.signal.config;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.access.AccessDeniedException;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A stale sign-in token sends the browser back to the form instead of leaving it on a dead page,
 * while a refusal on any other request keeps the standard error page.
 */
class SignInAccessDeniedHandlerTest {

    private final SignInAccessDeniedHandler handler = new SignInAccessDeniedHandler();

    private final AccessDeniedException denied = new AccessDeniedException("token mismatch");

    @Test
    void servesTheSignInFormAgainWhenTheTokenIsNotRecognised() throws ServletException, IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();

        handler.handle(post("/login"), response, denied);

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl()).isEqualTo("/login");
    }

    @Test
    void staysBelowTheDeploymentPrefix() throws ServletException, IOException {
        MockHttpServletRequest request = post("/signal/login");
        request.setContextPath("/signal");
        MockHttpServletResponse response = new MockHttpServletResponse();

        handler.handle(request, response, denied);

        assertThat(response.getRedirectedUrl()).isEqualTo("/signal/login");
    }

    @Test
    void keepsTheStandardErrorPageForOtherDenials() throws ServletException, IOException {
        MockHttpServletResponse action = new MockHttpServletResponse();
        handler.handle(post("/messages/reprocess-filter"), action, denied);

        assertThat(action.getRedirectedUrl()).isNull();

        MockHttpServletResponse page = new MockHttpServletResponse();
        handler.handle(new MockHttpServletRequest("GET", "/login"), page, denied);

        assertThat(page.getRedirectedUrl()).isNull();
    }

    /**
     * The refusal a signed-in administrator meets on a page they are not allowed to see.
     */
    @Test
    void doesNotInterruptAnAuthenticatedRefusal() throws ServletException, IOException {
        MockHttpServletRequest request = post("/settings");
        request.setSession(new MockHttpSession());
        MockHttpServletResponse response = new MockHttpServletResponse();

        handler.handle(request, response, denied);

        assertThat(response.getRedirectedUrl()).isNull();
    }

    private static MockHttpServletRequest post(String path) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setServletPath(path);
        return request;
    }
}
