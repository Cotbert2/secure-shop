package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class OrderCancellationIntegrationTests extends AbstractOrderApiTests {

	private final UUID client = UUID.randomUUID();
	private final UUID operator = UUID.randomUUID();

	@AfterEach
	void dropFailureTrigger() {
		jdbc.execute("DROP TRIGGER IF EXISTS trg_test_block_cancel");
	}

	private ResultActions cancel(UUID orderId) throws Exception {
		return mockMvc.perform(patch("/api/v1/orders/" + orderId + "/status")
				.header("Authorization", "Bearer op").contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"CANCELLED\"}"));
	}

	private Map<UUID, Integer> heldQuantities(UUID orderId) {
		Map<UUID, Integer> held = new java.util.LinkedHashMap<>();
		jdbc.queryForList("SELECT product_id, quantity FROM order_items WHERE order_id = ?", orderId.toString())
				.forEach(row -> held.put(UUID.fromString(row.get("product_id").toString()),
						((Number) row.get("quantity")).intValue()));
		return held;
	}

	private String statusOf(UUID orderId) {
		return jdbc.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class, orderId.toString());
	}

	private void blockCancellationInTheDatabase(String sqlState) {
		jdbc.execute("CREATE TRIGGER trg_test_block_cancel BEFORE UPDATE ON orders FOR EACH ROW BEGIN "
				+ "IF NEW.order_status = 'CANCELLED' THEN SIGNAL SQLSTATE '" + sqlState
				+ "' SET MESSAGE_TEXT = 'secret internal detail'; END IF; END");
	}

	@Test
	void cancellingAPendingOrderReleasesItsReservationAndRecordsTheStatus() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		authenticate("op", operator, "OPERADOR");
		expectReservationOk();

		cancel(orderId).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));

		assertThat(reservations).hasSize(1);
		assertThat(lastReservation().orderId()).isEqualTo(orderId);
		assertThat(lastReservation().quantities()).isEmpty();
		assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
		assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id = ? AND to_status = 'CANCELLED' "
				+ "AND changed_by = ?", orderId.toString(), operator.toString())).isEqualTo(1);
	}

	@Test
	void cancellingAConfirmedOrderReleasesItsReservation() throws Exception {
		UUID orderId = seedOrder(client, "CONFIRMED");
		authenticate("op", operator, "OPERADOR");
		expectReservationOk();

		cancel(orderId).andExpect(status().isOk());

		assertThat(lastReservation().quantities()).isEmpty();
		assertThat(statusOf(orderId)).isEqualTo("CANCELLED");
	}

	@Test
	void aFailingReleaseIs503TheStatusStaysAndTheReservationIsRestored() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		Map<UUID, Integer> held = heldQuantities(orderId);
		authenticate("op", operator, "OPERADOR");
		expectReservation(withStatus(HttpStatus.BAD_GATEWAY));
		expectReservationOk();

		cancel(orderId).andExpect(status().isServiceUnavailable());

		assertThat(statusOf(orderId)).isEqualTo("PENDING");
		assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", orderId.toString()))
				.isZero();
		// The failed answer may have hidden a release that did happen, so the quantities are put back.
		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(0).quantities()).isEmpty();
		assertThat(reservations.get(1).quantities()).isEqualTo(held);
	}

	@Test
	void aDatabaseRuleFailingAfterTheReleaseRestoresThePreviousQuantities() throws Exception {
		UUID orderId = seedOrder(client, "CONFIRMED");
		Map<UUID, Integer> held = heldQuantities(orderId);
		blockCancellationInTheDatabase("45000");
		authenticate("op", operator, "OPERADOR");
		expectReservationOk();
		expectReservationOk();

		cancel(orderId).andExpect(status().isConflict())
				.andExpect(jsonPath("$.message").value(not(containsString("secret"))));

		assertThat(statusOf(orderId)).isEqualTo("CONFIRMED");
		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(0).quantities()).isEmpty();
		assertThat(reservations.get(1).orderId()).isEqualTo(orderId);
		assertThat(reservations.get(1).quantities()).isEqualTo(held);
	}

	@Test
	void anUnexpectedDatabaseFailureAfterTheReleaseIsAGeneric500AndRestoresTheQuantities() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		Map<UUID, Integer> held = heldQuantities(orderId);
		blockCancellationInTheDatabase("HY000");
		authenticate("op", operator, "OPERADOR");
		expectReservationOk();
		expectReservationOk();

		cancel(orderId).andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.message").value(not(containsString("secret"))));

		assertThat(statusOf(orderId)).isEqualTo("PENDING");
		assertThat(reservations.get(1).quantities()).isEqualTo(held);
	}

	@Test
	void anInvalidTransitionNeverTouchesTheReservation() throws Exception {
		UUID orderId = seedOrder(client, "COMPLETED");
		authenticate("op", operator, "OPERADOR");

		cancel(orderId).andExpect(status().isConflict());

		assertThat(reservations).isEmpty();
	}

	@Test
	void anOperatorCancellingTheirOwnOrderIsRefusedBeforeAnyRelease() throws Exception {
		UUID orderId = seedOrder(operator, "PENDING");
		authenticate("op", operator, "OPERADOR");

		cancel(orderId).andExpect(status().isForbidden());

		assertThat(reservations).isEmpty();
		assertThat(statusOf(orderId)).isEqualTo("PENDING");
	}

	@Test
	void completingAnOrderDoesNotTouchTheReservation() throws Exception {
		UUID orderId = seedOrder(client, "CONFIRMED");
		authenticate("op", operator, "OPERADOR");

		mockMvc.perform(patch("/api/v1/orders/" + orderId + "/status").header("Authorization", "Bearer op")
				.contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"COMPLETED\"}"))
				.andExpect(status().isOk());

		assertThat(reservations).isEmpty();
	}

}
