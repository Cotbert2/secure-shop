package ec.edu.espe.order.client;

import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Calls the internal API of the users service ({@code GET /internal/v1/users/{userId}}), authenticating with the
 * {@code X-Service-Token} header.
 */
public class UsersDirectoryClient {

	private static final Logger log = LoggerFactory.getLogger(UsersDirectoryClient.class);

	static final String SERVICE_TOKEN_HEADER = "X-Service-Token";

	private final RestClient restClient;

	private final String serviceToken;

	public UsersDirectoryClient(RestClient restClient, String serviceToken) {
		this.restClient = restClient;
		this.serviceToken = serviceToken;
	}

	/**
	 * Finds a user. An empty result means the user does not exist or was soft-deleted.
	 */
	public Optional<UserDirectoryEntry> find(UUID userId) {
		UserDirectoryEntry entry;
		try {
			entry = restClient.get()
					.uri("/internal/v1/users/{userId}", userId)
					.header(SERVICE_TOKEN_HEADER, serviceToken)
					.exchange((request, response) -> {
						HttpStatusCode status = response.getStatusCode();
						if (status.value() == 404) {
							return null;
						}
						if (!status.is2xxSuccessful()) {
							log.warn("Users lookup answered {}", status.value());
							throw new UpstreamUnavailableException("Users service answered " + status.value());
						}
						return response.bodyTo(UserDirectoryEntry.class);
					});
		}
		catch (UpstreamUnavailableException ex) {
			throw ex;
		}
		catch (RestClientException ex) {
			throw new UpstreamUnavailableException("Users service is unreachable", ex);
		}
		if (entry != null && entry.userId() == null) {
			throw new UpstreamUnavailableException("Users service returned an unreadable user");
		}
		if (entry != null && !entry.userId().equals(userId)) {
			// The answer must describe the user that was asked for, whatever the upstream says.
			throw new UpstreamUnavailableException("Users service answered for a different user");
		}
		return Optional.ofNullable(entry);
	}

}
