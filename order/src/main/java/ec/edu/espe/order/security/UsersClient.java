package ec.edu.espe.order.security;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import ec.edu.espe.order.client.UpstreamUnavailableException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Resolves the caller by forwarding the bearer token to {@code GET /api/v1/auth/me} on the users service.
 */
public class UsersClient {

	private final RestClient restClient;

	public UsersClient(RestClient restClient) {
		this.restClient = restClient;
	}

	public AuthenticatedUser fetchCurrentUser(String authorizationHeader) {
		MeResponse me;
		try {
			me = restClient.get()
					.uri("/api/v1/auth/me")
					.header(HttpHeaders.AUTHORIZATION, authorizationHeader)
					.exchange((request, response) -> {
						HttpStatusCode status = response.getStatusCode();
						if (status.value() == 401) {
							throw new InvalidCredentialsException();
						}
						if (!status.is2xxSuccessful()) {
							throw new UpstreamUnavailableException("Users service answered " + status.value());
						}
						return response.bodyTo(MeResponse.class);
					});
		}
		catch (InvalidCredentialsException | UpstreamUnavailableException ex) {
			throw ex;
		}
		catch (RestClientException ex) {
			throw new UpstreamUnavailableException("Users service is unreachable", ex);
		}
		if (me == null || me.userId() == null || me.username() == null) {
			throw new UpstreamUnavailableException("Users service returned an unreadable identity");
		}
		return new AuthenticatedUser(me.userId(), me.username(), Set.copyOf(me.roles() == null ? List.of() : me.roles()));
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record MeResponse(UUID userId, String username, List<String> roles) {
	}

}
