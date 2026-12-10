package ec.edu.espe.order.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class UsersDirectoryClientTests {

	private final RestClient.Builder builder = RestClient.builder().baseUrl("http://users.test");
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
	private final UsersDirectoryClient client = new UsersDirectoryClient(builder.build(), "token");

	private final UUID requested = UUID.randomUUID();

	@Test
	void anAnswerForTheRequestedUserIsReturned() {
		server.expect(requestTo("http://users.test/internal/v1/users/" + requested)).andRespond(withSuccess(
				"{\"userId\":\"%s\",\"active\":true,\"roles\":[\"CLIENTE\"]}".formatted(requested),
				MediaType.APPLICATION_JSON));

		assertThat(client.find(requested)).hasValueSatisfying(user -> assertThat(user.userId()).isEqualTo(requested));
	}

	@Test
	void anAnswerForADifferentUserIsAnInvalidUpstreamAnswer() {
		server.expect(requestTo("http://users.test/internal/v1/users/" + requested)).andRespond(withSuccess(
				"{\"userId\":\"%s\",\"active\":true,\"roles\":[\"CLIENTE\"]}".formatted(UUID.randomUUID()),
				MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.find(requested)).isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void anUnknownUserIsEmpty() {
		server.expect(requestTo("http://users.test/internal/v1/users/" + requested))
				.andRespond(withStatus(HttpStatus.NOT_FOUND));

		assertThat(client.find(requested)).isEmpty();
	}

}
