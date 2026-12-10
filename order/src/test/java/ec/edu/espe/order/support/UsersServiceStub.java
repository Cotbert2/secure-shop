package ec.edu.espe.order.support;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ec.edu.espe.order.security.UsersClient;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Binds a {@link UsersClient} to a {@link MockRestServiceServer} so web-layer tests can script
 * {@code GET /api/v1/auth/me} answers.
 */
@TestConfiguration(proxyBeanMethods = false)
public class UsersServiceStub {

	public static final String AUTH_ME = "http://users.test/api/v1/auth/me";

	private final RestClient.Builder builder = RestClient.builder().baseUrl("http://users.test");

	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

	@Bean
	MockRestServiceServer usersServer() {
		return server;
	}

	@Bean
	UsersClient usersClient() {
		return new UsersClient(builder.build());
	}

	public static void expectUser(MockRestServiceServer server, String token, UUID userId, String... roles) {
		String rolesJson = "[" + String.join(",", java.util.Arrays.stream(roles).map(r -> "\"" + r + "\"").toList())
				+ "]";
		server.expect(requestTo(AUTH_ME))
				.andExpect(header("Authorization", "Bearer " + token))
				.andRespond(withSuccess("""
						{"userId":"%s","username":"jdoe","email":"jdoe@example.com","roles":%s}
						""".formatted(userId, rolesJson), MediaType.APPLICATION_JSON));
	}

}
