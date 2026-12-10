package ec.edu.espe.order.security;

import ec.edu.espe.order.client.UpstreamUnavailableException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates a request that carries {@code Authorization: Bearer ...} by asking the users service who the caller
 * is. Requests without a bearer header continue unauthenticated and are rejected by the access rules.
 */
class UsersServiceAuthenticationFilter extends OncePerRequestFilter {

	private static final Logger log = LoggerFactory.getLogger(UsersServiceAuthenticationFilter.class);

	private static final String BEARER_PREFIX = "Bearer ";

	private final UsersClient usersClient;

	private final SecurityErrorWriter errorWriter;

	UsersServiceAuthenticationFilter(UsersClient usersClient, SecurityErrorWriter errorWriter) {
		this.usersClient = usersClient;
		this.errorWriter = errorWriter;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		return request.getRequestURI().startsWith("/actuator/health");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		String header = request.getHeader(HttpHeaders.AUTHORIZATION);
		if (header == null || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())
				|| header.length() == BEARER_PREFIX.length()) {
			chain.doFilter(request, response);
			return;
		}
		try {
			AuthenticatedUser user = usersClient.fetchCurrentUser(header);
			List<GrantedAuthority> authorities = user.roles().stream()
					.<GrantedAuthority>map(role -> new SimpleGrantedAuthority("ROLE_" + role))
					.toList();
			SecurityContext context = SecurityContextHolder.createEmptyContext();
			context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, authorities));
			SecurityContextHolder.setContext(context);
		}
		catch (InvalidCredentialsException ex) {
			SecurityContextHolder.clearContext();
		}
		catch (UpstreamUnavailableException ex) {
			SecurityContextHolder.clearContext();
			log.warn("Users service unavailable while authenticating a request: {}", ex.getMessage());
			errorWriter.write(request, response, HttpStatus.SERVICE_UNAVAILABLE,
					"Servicio de usuarios no disponible");
			return;
		}
		chain.doFilter(request, response);
	}

}
