package dev.cogitor.signal.web;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Serves the themed sign-in page. Spring Security only posts to {@code /login}; the form itself belongs to
 * this application so that the screen an administrator sees first carries the same theme as the UI behind it.
 */
@Controller
public class SignInController {

    @GetMapping("/login")
    public String signIn(Authentication authentication) {
        if (isSignedIn(authentication)) {
            return "redirect:/";
        }
        return "login";
    }

    /**
     * Anonymous requests carry an anonymous token, and that is the only state in which the form is useful.
     */
    private static boolean isSignedIn(Authentication authentication) {
        return authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
    }
}
