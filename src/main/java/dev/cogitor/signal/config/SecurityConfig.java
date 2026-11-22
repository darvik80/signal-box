package dev.cogitor.signal.config;

import dev.cogitor.signal.mcp.AccessTokenFilter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * A single administrator protects the whole UI. The password comes from
 * {@code SIGNALBOX_ADMIN_PASSWORD}; when it is not set a random one is generated at startup and logged once.
 *
 * <p>The MCP endpoint is the one exception: it authenticates a bearer token of its own, so that a machine
 * integration never needs the administrator password and never receives a redirect to the sign-in page.
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SecurityConfig {

    private static final String DEFAULT_USER = "admin";

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, AppProperties properties,
                                                   ObjectProvider<AccessTokenFilter> bearerFilter) throws Exception {
        String endpoint = properties.mcp().path();
        http.authorizeHttpRequests(requests -> requests
                .requestMatchers("/webjars/**", "/css/**", "/js/**", "/favicon.ico", "/favicon.svg",
                        "/error", "/login").permitAll()
                // the token filter in front of the chain answers unauthenticated calls itself
                .requestMatchers(endpoint).permitAll()
                .requestMatchers("/actuator/**").hasRole("ADMIN")
                .anyRequest().authenticated());
        // A protocol call is stateless and carries no CSRF token; the browser UI keeps the protection.
        http.csrf(csrf -> csrf.ignoringRequestMatchers(endpoint));
        http.formLogin(form -> form.loginPage("/login").defaultSuccessUrl("/", false));
        http.logout(logout -> logout.logoutSuccessUrl("/"));
        http.exceptionHandling(denials -> denials.accessDeniedHandler(new SignInAccessDeniedHandler()));
        AccessTokenFilter tokens = bearerFilter.getIfAvailable();
        if (tokens != null) {
            // Inside the chain, after the security context has been cleared, so a presented token cannot be
            // shadowed by a leftover session and anonymous authentication never reaches the endpoint.
            http.addFilterBefore(tokens, AnonymousAuthenticationFilter.class);
        }
        return http.build();
    }

    @Bean
    public AdminCredentials adminCredentials(AppProperties properties) {
        AppProperties.Security security = properties.security();
        String username = security == null || security.adminUser() == null || security.adminUser().isBlank()
                ? DEFAULT_USER
                : security.adminUser().trim();
        String password = security == null ? null : security.adminPassword();
        if (password == null || password.isBlank()) {
            password = generatePassword();
            log.warn("SIGNALBOX_ADMIN_PASSWORD is not set; generated password for user '{}': {}", username, password);
        }
        return new AdminCredentials(username, password);
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    public UserDetailsService userDetailsService(AdminCredentials credentials, PasswordEncoder passwordEncoder) {
        return new InMemoryUserDetailsManager(User.withUsername(credentials.username())
                .password(passwordEncoder.encode(credentials.password()))
                .roles("ADMIN")
                .build());
    }

    private static String generatePassword() {
        byte[] random = new byte[18];
        new SecureRandom().nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    /**
     * Resolved administrator account; the password is kept in memory only.
     */
    public record AdminCredentials(String username, String password) {
    }
}
