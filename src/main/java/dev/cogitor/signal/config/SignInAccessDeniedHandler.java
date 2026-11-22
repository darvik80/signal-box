package dev.cogitor.signal.config;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;

import java.io.IOException;

/**
 * The sign-in form carries the token of the session that rendered it. A tab left open across a
 * restart, or past the session timeout, therefore submits a token the server has nothing to compare
 * it with, and the attempt used to end on a dead 403 page instead of at the password field. Before
 * credentials are accepted there is nothing to be authorised, so a refusal on the sign-in
 * submission can only mean that the token is stale: the form is served again with a fresh one. A
 * forged submission gains nothing from that, while every denial on an authenticated request keeps
 * the standard error page.
 */
@Slf4j
class SignInAccessDeniedHandler implements AccessDeniedHandler {

    private static final String SIGN_IN = "/login";
    private static final String POST = "POST";

    private final AccessDeniedHandler fallback = new AccessDeniedHandlerImpl();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
            throws ServletException, IOException {
        if (isSignInSubmission(request)) {
            log.debug("Sign-in carried a token this server did not issue; serving the form again");
            response.sendRedirect(request.getContextPath() + SIGN_IN);
            return;
        }
        fallback.handle(request, response, denied);
    }

    /**
     * The submission of the sign-in form, wherever the application is deployed below the root.
     */
    private static boolean isSignInSubmission(HttpServletRequest request) {
        return POST.equalsIgnoreCase(request.getMethod()) && SIGN_IN.equals(pathOf(request));
    }

    /**
     * The requested path with the deployment prefix removed, so a move below the root keeps working.
     */
    private static String pathOf(HttpServletRequest request) {
        String uri = request.getRequestURI();
        String context = request.getContextPath();
        return context.isEmpty() ? uri : uri.substring(context.length());
    }
}
