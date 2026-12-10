package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class OrderStatusTransitionTests extends AbstractDatabaseTests {

	private String userId;

	@BeforeEach
	void createUser() {
		userId = uuid();
		insertUserRef(userId, true, true);
	}

	private String orderInStatus(String status) {
		String id = uuid();
		jdbc.update("INSERT INTO orders (id, user_id, order_status, total, version, created_at, updated_at) "
				+ "VALUES (?, ?, ?, 0.00, 0, NOW(6), NOW(6))", id, userId, status);
		return id;
	}

	private String statusOf(String orderId) {
		return jdbc.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class, orderId);
	}

	@ParameterizedTest
	@CsvSource({ "PENDING,CONFIRMED", "PENDING,CANCELLED", "CONFIRMED,COMPLETED", "CONFIRMED,CANCELLED" })
	void allowedTransitionsAreAccepted(String from, String to) {
		String orderId = orderInStatus(from);
		jdbc.update("UPDATE orders SET order_status = ? WHERE id = ?", to, orderId);
		assertThat(statusOf(orderId)).isEqualTo(to);
	}

	@ParameterizedTest
	@CsvSource({ "PENDING,COMPLETED", "CANCELLED,PENDING", "COMPLETED,CANCELLED", "CONFIRMED,PENDING",
			"COMPLETED,PENDING", "COMPLETED,CONFIRMED", "CANCELLED,CONFIRMED", "CANCELLED,COMPLETED" })
	void forbiddenTransitionsAreRejected(String from, String to) {
		String orderId = orderInStatus(from);
		SQLException error = sqlError(
				() -> jdbc.update("UPDATE orders SET order_status = ? WHERE id = ?", to, orderId));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
		assertThat(error.getMessage()).contains(from).contains(to);
		assertThat(statusOf(orderId)).isEqualTo(from);
	}

	@ParameterizedTest
	@CsvSource({ "PENDING", "CONFIRMED", "COMPLETED", "CANCELLED" })
	void keepingTheSameStatusIsAccepted(String status) {
		String orderId = orderInStatus(status);
		jdbc.update("UPDATE orders SET order_status = ?, observations = 'note' WHERE id = ?", status, orderId);
		assertThat(statusOf(orderId)).isEqualTo(status);
	}

	@Test
	void ownerCannotChangeEvenWhenTheTransitionIsValid() {
		String orderId = orderInStatus("PENDING");
		String other = uuid();
		insertUserRef(other, true, true);
		SQLException error = sqlError(() -> jdbc
				.update("UPDATE orders SET user_id = ?, order_status = 'CONFIRMED' WHERE id = ?", other, orderId));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
		assertThat(statusOf(orderId)).isEqualTo("PENDING");
	}

}
