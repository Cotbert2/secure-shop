package ec.edu.espe.order.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.sun.net.httpserver.HttpServer;
import ec.edu.espe.order.client.HttpClients;
import ec.edu.espe.order.client.UpstreamUnavailableException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class UsersClientTests {

	private static final String TOKEN_HEADER = "Bearer abc.def.ghi";

	private final RestClient.Builder builder = RestClient.builder().baseUrl("http://users.test");
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
	private final UsersClient client = new UsersClient(builder.build());

	@Test
	void resolvesTheCallerFromTheAuthMeEndpointForwardingTheSameHeader() {
		UUID userId = UUID.randomUUID();
		server.expect(requestTo("http://users.test/api/v1/auth/me"))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header(HttpHeaders.AUTHORIZATION, TOKEN_HEADER))
				.andRespond(withSuccess("""
						{"userId":"%s","username":"jdoe","email":"jdoe@example.com","roles":["CLIENTE"]}
						""".formatted(userId), MediaType.APPLICATION_JSON));

		AuthenticatedUser user = client.fetchCurrentUser(TOKEN_HEADER);

		assertThat(user.userId()).isEqualTo(userId);
		assertThat(user.username()).isEqualTo("jdoe");
		assertThat(user.roles()).isEqualTo(Set.of("CLIENTE"));
		server.verify();
	}

	@Test
	void unauthorizedFromUsersMeansInvalidCredentials() {
		server.expect(requestTo("http://users.test/api/v1/auth/me"))
				.andRespond(withStatus(HttpStatus.UNAUTHORIZED));

		assertThatThrownBy(() -> client.fetchCurrentUser(TOKEN_HEADER))
				.isInstanceOf(InvalidCredentialsException.class);
	}

	@Test
	void serverErrorFromUsersMeansUnavailable() {
		server.expect(requestTo("http://users.test/api/v1/auth/me"))
				.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

		assertThatThrownBy(() -> client.fetchCurrentUser(TOKEN_HEADER))
				.isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void ioFailureMeansUnavailable() {
		server.expect(requestTo("http://users.test/api/v1/auth/me"))
				.andRespond(request -> {
					throw new IOException("connection refused");
				});

		assertThatThrownBy(() -> client.fetchCurrentUser(TOKEN_HEADER))
				.isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void aSlowUsersServiceTimesOutAsUnavailable() throws Exception {
		HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		slow.createContext("/", exchange -> {
			try {
				Thread.sleep(1500);
			}
			catch (InterruptedException ignored) {
				Thread.currentThread().interrupt();
			}
			exchange.sendResponseHeaders(200, -1);
			exchange.close();
		});
		slow.start();
		try {
			RestClient real = HttpClients.restClient("http://127.0.0.1:" + slow.getAddress().getPort(),
					Duration.ofMillis(300), Duration.ofMillis(300));

			assertThatThrownBy(() -> new UsersClient(real).fetchCurrentUser(TOKEN_HEADER))
					.isInstanceOf(UpstreamUnavailableException.class);
		}
		finally {
			slow.stop(0);
		}
	}

}
