package ec.edu.espe.order.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.UUID;

/**
 * A user as reported by the users internal API (contract 3).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UserDirectoryEntry(UUID userId, boolean active, List<String> roles) {

	public boolean hasRole(String role) {
		return roles != null && roles.contains(role);
	}

}
