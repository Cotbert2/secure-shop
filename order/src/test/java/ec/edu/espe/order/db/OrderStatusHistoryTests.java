package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrderStatusHistoryTests extends AbstractDatabaseTests {

	private String orderId;

	@BeforeEach
	void createOrder() {
		String userId = uuid();
		insertUserRef(userId, true, true);
		orderId = insertOrder(userId);
	}

	private List<Map<String, Object>> history() {
		return jdbc.queryForList("SELECT from_status, to_status, changed_by, changed_at FROM order_status_history "
				+ "WHERE order_id = ? ORDER BY id", orderId);
	}

	@Test
	void statusChangeWritesExactlyOneHistoryRow() {
		String actor = uuid();
		jdbc.update("UPDATE orders SET order_status = 'CONFIRMED', updated_by = ? WHERE id = ?", actor, orderId);

		List<Map<String, Object>> rows = history();
		assertThat(rows).hasSize(1);
		assertThat(rows.get(0)).containsEntry("from_status", "PENDING")
				.containsEntry("to_status", "CONFIRMED")
				.containsEntry("changed_by", actor);
		assertThat(rows.get(0).get("changed_at")).isNotNull();
	}

	@Test
	void updateThatDoesNotChangeTheStatusWritesNoHistory() {
		jdbc.update("UPDATE orders SET observations = 'fragile', updated_by = ? WHERE id = ?", uuid(), orderId);
		jdbc.update("UPDATE orders SET order_status = 'PENDING', updated_by = ? WHERE id = ?", uuid(), orderId);

		assertThat(history()).isEmpty();
	}

	@Test
	void everyStatusChangeIsLoggedInOrder() {
		String actor = uuid();
		jdbc.update("UPDATE orders SET order_status = 'CONFIRMED', updated_by = ? WHERE id = ?", actor, orderId);
		jdbc.update("UPDATE orders SET order_status = 'COMPLETED', updated_by = ? WHERE id = ?", actor, orderId);

		List<Map<String, Object>> rows = history();
		assertThat(rows).hasSize(2);
		assertThat(rows.get(1)).containsEntry("from_status", "CONFIRMED").containsEntry("to_status", "COMPLETED");
	}

}
