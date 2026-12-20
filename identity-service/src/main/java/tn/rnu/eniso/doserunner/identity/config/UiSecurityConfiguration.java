package tn.rnu.eniso.doserunner.identity.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import tn.rnu.eniso.doserunner.commons.sec.DoseRunnerSecurityProperties;
import tn.rnu.eniso.doserunner.identity.facade.AuthFacade;
import tn.rnu.eniso.doserunner.identity.facade.dto.TokenResponse;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Second security chain, for the Thymeleaf pages only: session + form login + CSRF.
 * <p>
 * It matches {@code /login}, {@code /logout}, {@code /ui/**} and {@code /css/**}, and runs before the stateless JWT
 * API chain from commons ({@code doseRunnerApiSecurityFilterChain}, ordered last). Everything else
 * ({@code /auth/**}, {@code /admin/**}, {@code /.well-known/**}, actuator) still goes to the API chain, so a browser
 * session never authorizes a REST call: the API only accepts a Bearer token.
 * <p>
 * A successful login also sets the {@code DR_TOKEN} cookie (the same RS256 JWT as {@code POST /auth/login}) and
 * sends the user to the page of their role. Behind the Istio gateway every UI shares one origin, so the other
 * services' pages read that cookie (commons' UI chain). Logout deletes it.
 */
@Configuration(proxyBeanMethods = false)
public class UiSecurityConfiguration {

    public static final String LOGIN_PAGE = "/login";
    public static final String HOME = "/ui/admin/users";

    /** The page each role lands on after login; the first role the user has wins. */
    static final List<Map.Entry<String, String>> HOME_BY_ROLE = List.of(
            Map.entry("ROLE_ADMIN", HOME),
            Map.entry("ROLE_PHARMACIST", "/ui/pharmacy/queue"),
            Map.entry("ROLE_NURSE", "/ui/orders/new"),
            Map.entry("ROLE_OPERATOR", "/ui/fleet"),
            Map.entry("ROLE_AUDITOR", "/ui/audit"));

    @Bean
    @Order(10)
    SecurityFilterChain uiSecurityFilterChain(HttpSecurity http, AuthFacade auth) throws Exception {
        http
                .securityMatcher(LOGIN_PAGE, "/logout", "/ui", "/ui/**", "/css/**")
                .authorizeHttpRequests(a -> a
                        .requestMatchers(LOGIN_PAGE, "/css/**").permitAll()
                        .requestMatchers("/ui/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .formLogin(form -> form
                        .loginPage(LOGIN_PAGE)
                        .successHandler(setTokenCookie(auth))
                        .permitAll())
                .logout(logout -> logout
                        .deleteCookies(DoseRunnerSecurityProperties.TOKEN_COOKIE)
                        .logoutSuccessUrl(LOGIN_PAGE + "?logout")
                        .permitAll())
                .exceptionHandling(ex -> ex.accessDeniedPage("/ui/forbidden"));
        return http.build();
    }

    static AuthenticationSuccessHandler setTokenCookie(AuthFacade auth) {
        return (request, response, authentication) -> {
            TokenResponse token = auth.tokenFor(authentication.getName());
            ResponseCookie cookie = ResponseCookie.from(DoseRunnerSecurityProperties.TOKEN_COOKIE, token.accessToken())
                    .httpOnly(true)
                    .secure(request.isSecure())
                    .sameSite("Lax")
                    .path("/")
                    .maxAge(Duration.ofSeconds(token.expiresIn()))
                    .build();
            response.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
            response.sendRedirect(homeFor(authentication));
        };
    }

    static String homeFor(Authentication authentication) {
        Set<String> roles = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
        return HOME_BY_ROLE.stream().filter(e -> roles.contains(e.getKey()))
                .map(Map.Entry::getValue).findFirst().orElse("/ui/forbidden");
    }
}
