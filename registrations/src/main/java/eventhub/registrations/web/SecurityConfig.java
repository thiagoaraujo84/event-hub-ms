package eventhub.registrations.web;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.web.SecurityFilterChain;

import eventhub.common.web.JwtSecurity;
import eventhub.common.web.ProblemDetailHandler;

/** Regras de autorização de Inscrições; JWT, papéis e respostas 401/403 vêm de {@link JwtSecurity}. */
@Configuration
@EnableWebSecurity
class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http, ProblemDetailHandler problems) throws Exception {
        JwtSecurity.apply(http, problems)
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/registrations").hasRole("PARTICIPANT")
                        .requestMatchers(HttpMethod.POST, "/api/registrations/*/cancel").hasRole("PARTICIPANT")
                        .requestMatchers("/api/**").hasAnyRole(JwtSecurity.ROLES)
                        .anyRequest().denyAll());
        return http.build();
    }
}
