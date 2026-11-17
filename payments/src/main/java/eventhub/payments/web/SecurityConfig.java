package eventhub.payments.web;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

import eventhub.common.web.JwtSecurity;
import eventhub.common.web.ProblemDetailHandler;

/**
 * Regras de autorização de Pagamentos; JWT, papéis e respostas 401/403 vêm de {@link JwtSecurity}. O webhook do Asaas é
 * a única rota sem JWT (só `POST` no caminho exato), autenticado pelo token do provedor no controller (FR-021).
 */
@Configuration
@EnableWebSecurity
class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, ProblemDetailHandler problems) throws Exception {
        JwtSecurity.apply(http, problems)
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/webhooks/asaas").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/registrations/*/payment").hasRole("PARTICIPANT")
                        .requestMatchers("/api/**").hasAnyRole(JwtSecurity.ROLES)
                        .anyRequest().denyAll());
        return http.build();
    }
}
