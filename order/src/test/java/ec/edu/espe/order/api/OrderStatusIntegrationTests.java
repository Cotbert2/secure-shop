package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class OrderStatusIntegrationTests extends AbstractOrderApiTests {

	private final UUID client = UUID.randomUUID();
	private final UUID operator = UUID.randomUUID();

	private ResultActions changeStatus(String token, UUID orderId, String body) throws Exception {
		return mockMvc.perform(patch("/api/v1/orders/" + orderId + "/status")
				.header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private static String statusBody(String status) {
		return "{\"status\":\"" + status + "\"}";
	}

	@Test
	void anOperatorConfirmsAPendingOrderAndTheDatabaseRecordsTheActor() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		authenticate("op", operator, "OPERADOR");

		changeStatus("op", orderId, statusBody("CONFIRMED"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("CONFIRMED"))
				.andExpect(jsonPath("$.version").value(1));

		Map<String, Object> order = jdbc.queryForMap(
				"SELECT order_status, updated_by, version FROM orders WHERE id = ?", orderId.toString());
		assertThat(order).containsEntry("order_status", "CONFIRMED").containsEntry("updated_by", operator.toString());
		List<Map<String, Object>> history = jdbc.queryForList(
				"SELECT from_status, to_status, changed_by FROM order_status_history WHERE order_id = ?",
				orderId.toString());
		assertThat(history).hasSize(1);
		assertThat(history.get(0)).containsEntry("from_status", "PENDING").containsEntry("to_status", "CONFIRMED")
				.containsEntry("changed_by", operator.toString());
	}

	@Test
	void aConfirmedOrderCanBeCompleted() throws Exception {
		UUID orderId = seedOrder(client, "CONFIRMED");
		authenticate("op", operator, "OPERADOR");

		changeStatus("op", orderId, statusBody("COMPLETED")).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("COMPLETED"));

		assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id = ? AND to_status = 'COMPLETED' "
				+ "AND changed_by = ?", orderId.toString(), operator.toString())).isEqualTo(1);
	}

	@ParameterizedTest
	@CsvSource({ "PENDING,PENDING", "PENDING,COMPLETED", "CONFIRMED,PENDING", "CONFIRMED,CONFIRMED",
			"COMPLETED,CONFIRMED", "COMPLETED,CANCELLED", "COMPLETED,PENDING", "CANCELLED,CONFIRMED",
			"CANCELLED,PENDING", "CANCELLED,COMPLETED" })
	void anInvalidTransitionIs409AndChangesNothing(String from, String to) throws Exception {
		UUID orderId = seedOrder(client, from);
		authenticate("op", operator, "OPERADOR");

		changeStatus("op", orderId, statusBody(to)).andExpect(status().isConflict());

		assertThat(jdbc.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class,
				orderId.toString())).isEqualTo(from);
		assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", orderId.toString()))
				.isZero();
	}

	@Test
	void clientsAndAdminsCannotChangeTheStatus() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		authenticate("client", client, "CLIENTE");
		authenticate("admin", UUID.randomUUID(), "ADMIN");

		changeStatus("client", orderId, statusBody("CONFIRMED")).andExpect(status().isForbidden());
		changeStatus("admin", orderId, statusBody("CONFIRMED")).andExpect(status().isForbidden());

		assertThat(jdbc.queryForMap("SELECT order_status, updated_by, version FROM orders WHERE id = ?",
				orderId.toString())).containsEntry("order_status", "PENDING").containsEntry("updated_by", null)
				.containsEntry("version", 0);
		assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", orderId.toString()))
				.isZero();
	}

	@Test
	void aMissingOrUnknownStatusIsABadRequest() throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		authenticate("op", operator, "OPERADOR");
		authenticate("op", operator, "OPERADOR");
		authenticate("op", operator, "OPERADOR");

		changeStatus("op", orderId, "{}").andExpect(status().isBadRequest());
		changeStatus("op", orderId, statusBody("SHIPPED")).andExpect(status().isBadRequest());
		changeStatus("op", orderId, "{\"status\":\"CONFIRMED\",\"userId\":\"" + operator + "\"}")
				.andExpect(status().isBadRequest());

		assertThat(jdbc.queryForMap("SELECT order_status, updated_by, version FROM orders WHERE id = ?",
				orderId.toString())).containsEntry("order_status", "PENDING").containsEntry("updated_by", null)
				.containsEntry("version", 0);
		assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", orderId.toString()))
				.isZero();
	}

	@Test
	void anUnknownOrDeletedOrderIsNotFound() throws Exception {
		UUID deleted = seedOrder(client, "PENDING", true);
		authenticate("op", operator, "OPERADOR");
		authenticate("op", operator, "OPERADOR");

		changeStatus("op", UUID.randomUUID(), statusBody("CONFIRMED")).andExpect(status().isNotFound());
		changeStatus("op", deleted, statusBody("CONFIRMED")).andExpect(status().isNotFound());
	}

	@Test
	void anOperatorCannotChangeTheStatusOfAnOrderTheyOwn() throws Exception {
		UUID ownOrder = seedOrder(operator, "PENDING");
		authenticate("op", operator, "OPERADOR");
		authenticate("op", operator, "OPERADOR");

		changeStatus("op", ownOrder, statusBody("CONFIRMED")).andExpect(status().isForbidden());
		// The ownership rule is checked before the transition rule.
		changeStatus("op", ownOrder, statusBody("COMPLETED")).andExpect(status().isForbidden());

		assertThat(jdbc.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class,
				ownOrder.toString())).isEqualTo("PENDING");
		assertThat(count("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", ownOrder.toString()))
				.isZero();
	}

	@Test
	void anOperatorStillChangesOrdersOfOtherUsers() throws Exception {
		UUID otherOrder = seedOrder(client, "PENDING");
		authenticate("op", operator, "OPERADOR");

		changeStatus("op", otherOrder, statusBody("CONFIRMED")).andExpect(status().isOk());
	}

}
