package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.edu.espe.order.support.ServiceStubs;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/** Nothing secret reaches the logs: not a bearer token, not the service tokens, not the Authorization header. */
@ExtendWith(OutputCaptureExtension.class)
class LogSecretsIntegrationTests extends AbstractOrderApiTests {

	private static final String CLIENT_TOKEN = "eyJclientBearerTokenValueSHOULDNEVERBELOGGED";
	private static final String OPERATOR_TOKEN = "eyJoperatorBearerTokenValueSHOULDNEVERBELOGGED";

	private final UUID client = UUID.randomUUID();
	private final UUID operator = UUID.randomUUID();

	private void assertNoSecrets(CapturedOutput output) {
		String logs = output.getAll();
		assertThat(logs).contains("event=ORDER_CREATED").contains("event=ORDER_STATUS_CHANGED");
		assertThat(logs).doesNotContain(CLIENT_TOKEN).doesNotContain(OPERATOR_TOKEN)
				.doesNotContain(ServiceStubs.USERS_SERVICE_TOKEN).doesNotContain(ServiceStubs.PRODUCTS_SERVICE_TOKEN)
				.doesNotContain("Bearer ").doesNotContainIgnoringCase("authorization")
				.doesNotContainIgnoringCase("x-service-token");
	}

	@Test
	void aCreationAndAStatusChangeNeverLogTheBearerOrTheServiceTokens(CapturedOutput output) throws Exception {
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		authenticate(CLIENT_TOKEN, client, "CLIENTE");
		expectUserLookup(client, true, "CLIENTE");
		expectProductLookup(mouse);
		expectReservationOk();
		authenticate(OPERATOR_TOKEN, operator, "OPERADOR");
		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer " + CLIENT_TOKEN)
				.contentType(MediaType.APPLICATION_JSON).content(orderBody(mouse.id(), 1)))
				.andExpect(status().isCreated());
		String orderId = jdbc.queryForObject("SELECT id FROM orders", String.class);

		mockMvc.perform(patch("/api/v1/orders/" + orderId + "/status")
				.header("Authorization", "Bearer " + OPERATOR_TOKEN).contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"CONFIRMED\"}")).andExpect(status().isOk());

		assertNoSecrets(output);
	}

	@Test
	void rejectedAndFailedRequestsDoNotLogSecretsEither(CapturedOutput output) throws Exception {
		authenticate(OPERATOR_TOKEN, operator, "OPERADOR");
		usersMock.expect(requestTo(ServiceStubs.USERS_URL + "/api/v1/auth/me"))
				.andRespond(withStatus(HttpStatus.UNAUTHORIZED));
		usersMock.expect(requestTo(ServiceStubs.USERS_URL + "/api/v1/auth/me"))
				.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
		authenticate(CLIENT_TOKEN, client, "CLIENTE");
		expectUserLookup(client, true, "CLIENTE");
		productsMock.expect(requestTo(startsWith(ServiceStubs.PRODUCTS_URL + "/internal/v1/products?ids=")))
				.andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

		// 403: an operator may not create orders.
		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer " + OPERATOR_TOKEN)
				.contentType(MediaType.APPLICATION_JSON).content(orderBody(UUID.randomUUID(), 1)))
				.andExpect(status().isForbidden());
		// 401: the users service rejects the token.
		mockMvc.perform(get("/api/v1/orders").header("Authorization", "Bearer " + CLIENT_TOKEN))
				.andExpect(status().isUnauthorized());
		// 503: the users service fails while authenticating.
		mockMvc.perform(get("/api/v1/orders").header("Authorization", "Bearer " + CLIENT_TOKEN))
				.andExpect(status().isServiceUnavailable());
		// 503: the products service fails during a creation.
		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer " + CLIENT_TOKEN)
				.contentType(MediaType.APPLICATION_JSON).content(orderBody(UUID.randomUUID(), 1)))
				.andExpect(status().isServiceUnavailable());

		String logs = output.getAll();
		assertThat(logs).contains("event=ACCESS_DENIED").contains("event=AUTHENTICATION_REQUIRED");
		assertThat(logs).doesNotContain(CLIENT_TOKEN).doesNotContain(OPERATOR_TOKEN)
				.doesNotContain(ServiceStubs.USERS_SERVICE_TOKEN).doesNotContain(ServiceStubs.PRODUCTS_SERVICE_TOKEN)
				.doesNotContain("Bearer ");
	}

}
