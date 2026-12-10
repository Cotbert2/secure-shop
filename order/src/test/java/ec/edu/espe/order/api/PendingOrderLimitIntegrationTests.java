package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class PendingOrderLimitIntegrationTests extends AbstractOrderApiTests {

	private final UUID client = UUID.randomUUID();

	private ResultActions createOrder(UUID productId) throws Exception {
		return mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer client")
				.contentType(MediaType.APPLICATION_JSON).content(orderBody(productId, 1)));
	}

	@Test
	void aClientWithFourPendingOrdersCanCreateTheFifth() throws Exception {
		for (int i = 0; i < 4; i++) {
			seedOrder(client, "PENDING");
		}
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		authenticate("client", client, "CLIENTE");
		expectUserLookup(client, true, "CLIENTE");
		expectProductLookup(mouse);
		expectReservationOk();

		createOrder(mouse.id()).andExpect(status().isCreated());

		assertThat(count("SELECT COUNT(*) FROM orders WHERE user_id = ? AND order_status = 'PENDING'",
				client.toString())).isEqualTo(5);
	}

	@Test
	void aClientWithFivePendingOrdersCannotCreateAnotherAndNothingIsReserved() throws Exception {
		for (int i = 0; i < 5; i++) {
			seedOrder(client, "PENDING");
		}
		authenticate("client", client, "CLIENTE");
		expectUserLookup(client, true, "CLIENTE");

		createOrder(UUID.randomUUID()).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("PENDING_ORDER_LIMIT"));

		assertThat(reservations).isEmpty();
		assertThat(count("SELECT COUNT(*) FROM orders WHERE user_id = ?", client.toString())).isEqualTo(5);
	}

	@Test
	void onlyPendingOrdersOfTheSameClientThatAreNotDeletedCount() throws Exception {
		for (int i = 0; i < 3; i++) {
			seedOrder(client, "PENDING");
		}
		seedOrder(client, "PENDING", true);
		seedOrder(client, "CONFIRMED");
		seedOrder(client, "CANCELLED");
		seedOrder(client, "COMPLETED");
		for (int i = 0; i < 6; i++) {
			seedOrder(UUID.randomUUID(), "PENDING");
		}
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		authenticate("client", client, "CLIENTE");
		expectUserLookup(client, true, "CLIENTE");
		expectProductLookup(mouse);
		expectReservationOk();

		createOrder(mouse.id()).andExpect(status().isCreated());
	}

}
