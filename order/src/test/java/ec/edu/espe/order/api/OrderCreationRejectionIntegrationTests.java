package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Every rejected creation leaves the database exactly as it was: no order, item, history or reference rows.
 */
class OrderCreationRejectionIntegrationTests extends AbstractOrderApiTests {

	private final UUID clientId = UUID.randomUUID();

	private ResultActions create(String token, String body) throws Exception {
		var request = post("/api/v1/orders").contentType(MediaType.APPLICATION_JSON).content(body);
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		return mockMvc.perform(request);
	}

	private void assertNothingWasWritten() {
		for (String table : new String[] { "orders", "order_items", "order_status_history", "ref_users",
				"ref_products" }) {
			assertThat(count("SELECT COUNT(*) FROM " + table)).as(table).isZero();
		}
	}

	@Test
	void aRequestWithoutATokenIs401AndWritesNothing() throws Exception {
		create(null, orderBody(UUID.randomUUID(), 1)).andExpect(status().isUnauthorized());

		assertThat(reservations).isEmpty();
		assertNothingWasWritten();
	}

	@ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(strings = { "ADMIN", "OPERADOR" })
	void aRoleThatMayNotCreateIs403AndWritesNothing(String role) throws Exception {
		authenticate("other-token", UUID.randomUUID(), role);

		create("other-token", orderBody(UUID.randomUUID(), 1)).andExpect(status().isForbidden());

		assertThat(reservations).isEmpty();
		assertNothingWasWritten();
	}

	static Stream<String> invalidBodies() {
		String product = UUID.randomUUID().toString();
		return Stream.of(
				"{}",
				"{\"items\":[]}",
				"{\"items\":[{\"productId\":\"" + product + "\",\"quantity\":0}]}",
				"{\"items\":[{\"productId\":\"" + product + "\",\"quantity\":-1}]}",
				"{\"items\":[{\"productId\":\"" + product + "\",\"quantity\":1,\"unitPrice\":\"0.01\"}]}",
				"{\"items\":[{\"productId\":\"" + product + "\",\"quantity\":1}],\"unknown\":true}",
				"{\"userId\":\"" + UUID.randomUUID() + "\",\"items\":[{\"productId\":\"" + product
						+ "\",\"quantity\":1}]}");
	}

	@ParameterizedTest
	@MethodSource("invalidBodies")
	void invalidDataIs400AndWritesNothing(String body) throws Exception {
		authenticate("client-token", clientId, "CLIENTE");

		create("client-token", body).andExpect(status().isBadRequest());

		assertThat(reservations).isEmpty();
		assertNothingWasWritten();
	}

	@Test
	void anUnknownProductIs422AndWritesNothing() throws Exception {
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, true, "CLIENTE");
		expectProductLookup();

		create("client-token", orderBody(UUID.randomUUID(), 1)).andExpect(status().isUnprocessableEntity());

		assertThat(reservations).isEmpty();
		assertNothingWasWritten();
	}

	@Test
	void insufficientStockIs409AndWritesNothing() throws Exception {
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, true, "CLIENTE");
		expectProductLookup(mouse);
		expectReservation(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
				.body("{\"code\":\"INSUFFICIENT_STOCK\",\"productIds\":[\"" + mouse.id() + "\"]}"));

		create("client-token", orderBody(mouse.id(), 100)).andExpect(status().isConflict());

		assertThat(reservations).hasSize(1);
		assertNothingWasWritten();
	}

}
