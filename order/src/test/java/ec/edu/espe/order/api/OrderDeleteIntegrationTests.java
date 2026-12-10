package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.ResultActions;

class OrderDeleteIntegrationTests extends AbstractOrderApiTests {

	private final UUID client = UUID.randomUUID();

	@AfterEach
	void dropFailureTrigger() {
		jdbc.execute("DROP TRIGGER IF EXISTS trg_test_block_delete");
	}

	private ResultActions deleteAs(String token, UUID orderId) throws Exception {
		return mockMvc.perform(delete("/api/v1/orders/" + orderId).header("Authorization", "Bearer " + token));
	}

	private boolean isDeleted(UUID orderId) {
		return count("SELECT COUNT(*) FROM orders WHERE id = ? AND deleted_at IS NOT NULL", orderId.toString()) == 1;
	}

	@Test
	void deletingAPendingOrderReleasesItsStockAndHidesItFromReads() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		for (int i = 0; i < 3; i++) {
			authenticate("client", client, "CLIENTE");
		}
		expectReservationOk();

		deleteAs("client", orderId).andExpect(status().isNoContent());

		assertThat(lastReservation().orderId()).isEqualTo(orderId);
		assertThat(lastReservation().quantities()).isEmpty();
		assertThat(isDeleted(orderId)).isTrue();

		mockMvc.perform(get("/api/v1/orders/" + orderId).header("Authorization", "Bearer client"))
				.andExpect(status().isNotFound());
		mockMvc.perform(get("/api/v1/orders").header("Authorization", "Bearer client"))
				.andExpect(jsonPath("$.content", hasSize(0)));
	}

	@Test
	void onlyPendingOrdersCanBeDeleted() throws Exception {
		UUID confirmed = seedOrder(client, "CONFIRMED");
		UUID cancelled = seedOrder(client, "CANCELLED");
		authenticate("client", client, "CLIENTE");
		authenticate("client", client, "CLIENTE");

		deleteAs("client", confirmed).andExpect(status().isConflict());
		deleteAs("client", cancelled).andExpect(status().isConflict());

		assertThat(reservations).isEmpty();
		assertThat(isDeleted(confirmed)).isFalse();
	}

	@Test
	void anotherClientGets404AndTheOrderSurvives() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		authenticate("stranger", UUID.randomUUID(), "CLIENTE");

		deleteAs("stranger", orderId).andExpect(status().isNotFound());

		assertThat(reservations).isEmpty();
		assertThat(isDeleted(orderId)).isFalse();
	}

	@Test
	void operatorsAndAdminsCannotDelete() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		authenticate("op", UUID.randomUUID(), "OPERADOR");
		authenticate("admin", UUID.randomUUID(), "ADMIN");

		deleteAs("op", orderId).andExpect(status().isForbidden());
		deleteAs("admin", orderId).andExpect(status().isForbidden());

		assertThat(isDeleted(orderId)).isFalse();
	}

	@Test
	void anAlreadyDeletedOrderIsNotFound() throws Exception {
		UUID orderId = seedOrder(client, "PENDING", true);
		authenticate("client", client, "CLIENTE");

		deleteAs("client", orderId).andExpect(status().isNotFound());

		assertThat(reservations).isEmpty();
	}

	@Test
	void aFailingReleaseIs503TheOrderIsKeptAndTheReservationRestored() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		Map<UUID, Integer> held = quantitiesOf(orderId);
		authenticate("client", client, "CLIENTE");
		expectReservation(withStatus(HttpStatus.BAD_GATEWAY));
		expectReservationOk();

		deleteAs("client", orderId).andExpect(status().isServiceUnavailable());

		assertThat(isDeleted(orderId)).isFalse();
		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(1).quantities()).isEqualTo(held);
	}

	@Test
	void aDatabaseFailureAfterTheReleaseRestoresThePreviousQuantities() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		Map<UUID, Integer> held = quantitiesOf(orderId);
		jdbc.execute("CREATE TRIGGER trg_test_block_delete BEFORE UPDATE ON orders FOR EACH ROW BEGIN "
				+ "IF NEW.deleted_at IS NOT NULL THEN SIGNAL SQLSTATE 'HY000' "
				+ "SET MESSAGE_TEXT = 'secret internal detail'; END IF; END");
		authenticate("client", client, "CLIENTE");
		expectReservationOk();
		expectReservationOk();

		deleteAs("client", orderId).andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.message").value(not(containsString("secret"))));

		assertThat(isDeleted(orderId)).isFalse();
		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(0).quantities()).isEmpty();
		assertThat(reservations.get(1).quantities()).isEqualTo(held);
	}

}
