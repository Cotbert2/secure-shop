package ec.edu.espe.order.security;

import ec.edu.espe.order.logging.AuditLog;
import java.util.UUID;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.www.BasicAuthenticationFilter;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, UsersClient usersClient, JsonMapper jsonMapper)
			throws Exception {
		SecurityErrorWriter errorWriter = new SecurityErrorWriter(jsonMapper);
		http
				.csrf(AbstractHttpConfigurer::disable)
				.httpBasic(AbstractHttpConfigurer::disable)
				.formLogin(AbstractHttpConfigurer::disable)
				.logout(AbstractHttpConfigurer::disable)
				.requestCache(cache -> cache.disable())
				.sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				.authorizeHttpRequests(auth -> auth
						.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
						.requestMatchers(HttpMethod.POST, "/api/v1/orders").hasRole("CLIENTE")
						.requestMatchers(HttpMethod.PATCH, "/api/v1/orders/*/status").hasRole("OPERADOR")
						.requestMatchers(HttpMethod.PUT, "/api/v1/orders/*").hasRole("CLIENTE")
						.requestMatchers(HttpMethod.DELETE, "/api/v1/orders/*").hasRole("CLIENTE")
						.requestMatchers(HttpMethod.POST, "/api/v1/orders/*/items").hasRole("CLIENTE")
						.requestMatchers(HttpMethod.PATCH, "/api/v1/orders/*/items/*").hasRole("CLIENTE")
						.requestMatchers(HttpMethod.DELETE, "/api/v1/orders/*/items/*").hasRole("CLIENTE")
						.requestMatchers(HttpMethod.GET, "/api/v1/orders", "/api/v1/orders/*")
						.hasAnyRole("CLIENTE", "OPERADOR", "ADMIN")
						.anyRequest().authenticated())
				.exceptionHandling(handling -> handling
						.authenticationEntryPoint((request, response, ex) -> {
							AuditLog.authenticationRequired(request.getMethod(), request.getRequestURI());
							errorWriter.write(request, response, HttpStatus.UNAUTHORIZED, "Autenticación requerida");
						})
						.accessDeniedHandler((request, response, ex) -> {
							AuditLog.accessDenied(currentActor(), request.getMethod(), request.getRequestURI());
							errorWriter.write(request, response, HttpStatus.FORBIDDEN, "Acceso denegado");
						}))
				.addFilterBefore(new UsersServiceAuthenticationFilter(usersClient, errorWriter),
						BasicAuthenticationFilter.class);
		return http.build();
	}

	private static UUID currentActor() {
		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		return authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user
				? user.userId() : null;
	}

}
