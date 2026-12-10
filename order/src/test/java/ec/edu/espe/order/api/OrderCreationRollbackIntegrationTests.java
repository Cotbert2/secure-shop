package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/**
 * The creation transaction writes the references, the order row and then the item rows. A failure after the order
 * row was written must leave nothing behind and must release the stock reservation.
 */
class OrderCreationRollbackIntegrationTests extends AbstractOrderApiTests {

	private final UUID clientId = UUID.randomUUID();

	@AfterEach
	void dropProbeAndTrigger() {
		jdbc.execute("DROP TRIGGER IF EXISTS trg_test_probe_order_insert");
		jdbc.execute("DROP TRIGGER IF EXISTS trg_test_fail_item_insert");
		jdbc.execute("DROP TABLE IF EXISTS test_order_insert_probe");
	}

	@Test
	void aFailureAfterTheOrderRowIsWrittenLeavesNoPartialOrder() throws Exception {
		// A MyISAM table is not transactional: the probe row written when the order row is inserted survives the
		// rollback, which proves the failure really happened after the order row was written.
		jdbc.execute("CREATE TABLE test_order_insert_probe (order_id CHAR(36) NOT NULL) ENGINE = MyISAM");
		jdbc.execute("CREATE TRIGGER trg_test_probe_order_insert AFTER INSERT ON orders FOR EACH ROW "
				+ "INSERT INTO test_order_insert_probe (order_id) VALUES (NEW.id)");
		jdbc.execute("CREATE TRIGGER trg_test_fail_item_insert BEFORE INSERT ON order_items FOR EACH ROW "
				+ "SIGNAL SQLSTATE 'HY000' SET MESSAGE_TEXT = 'secret internal detail'");
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		ProductStub keyboard = ProductStub.of("SKU-2", "30.00");
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, true, "CLIENTE");
		expectProductLookup(mouse, keyboard);
		expectReservationOk();
		expectReservationOk();

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer client-token")
				.contentType(MediaType.APPLICATION_JSON).content(orderBody(mouse.id(), 2, keyboard.id(), 1)))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
						org.hamcrest.Matchers.containsString("secret"))));

		String attemptedOrderId = jdbc.queryForObject("SELECT order_id FROM test_order_insert_probe", String.class);
		assertThat(count("SELECT COUNT(*) FROM orders WHERE id = ?", attemptedOrderId)).isZero();
		assertThat(count("SELECT COUNT(*) FROM order_items")).isZero();
		assertThat(count("SELECT COUNT(*) FROM order_status_history")).isZero();
		assertThat(count("SELECT COUNT(*) FROM orders")).isZero();
		assertThat(count("SELECT COUNT(*) FROM ref_users")).isZero();
		assertThat(count("SELECT COUNT(*) FROM ref_products")).isZero();
		// The stock held for the attempted order was reserved and then released through the products service.
		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(0).orderId()).hasToString(attemptedOrderId);
		assertThat(reservations.get(0).quantities()).containsEntry(mouse.id(), 2).containsEntry(keyboard.id(), 1);
		assertThat(reservations.get(1).orderId()).hasToString(attemptedOrderId);
		assertThat(reservations.get(1).quantities()).isEmpty();
	}

}
