package ec.edu.espe.order.security;

import java.util.Set;
import java.util.UUID;

/**
 * The caller resolved by the users service. Used as the authentication principal.
 */
public record AuthenticatedUser(UUID userId, String username, Set<String> roles) {

	public boolean hasRole(String role) {
		return roles.contains(role);
	}

}
