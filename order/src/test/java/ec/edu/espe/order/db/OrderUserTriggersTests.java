package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class OrderUserTriggersTests extends AbstractDatabaseTests {

	@Test
	void orderForInactiveUserIsRejected() {
		String userId = uuid();
		insertUserRef(userId, false, true);
		SQLException error = sqlError(() -> insertOrder(userId));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
		assertThat(error.getMessage()).contains("active");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
	}

	@Test
	void orderForNonClientUserIsRejected() {
		String userId = uuid();
		insertUserRef(userId, true, false);
		SQLException error = sqlError(() -> insertOrder(userId));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
		assertThat(error.getMessage()).contains("client");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
	}

	@Test
	void orderForActiveClientIsAccepted() {
		String userId = uuid();
		insertUserRef(userId, true, true);
		insertOrder(userId);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id = ?", Integer.class, userId))
				.isEqualTo(1);
	}

	@Test
	void changingTheOwnerOfAnOrderIsRejected() {
		String owner = uuid();
		String other = uuid();
		insertUserRef(owner, true, true);
		insertUserRef(other, true, true);
		String orderId = insertOrder(owner);
		SQLException error = sqlError(() -> jdbc.update("UPDATE orders SET user_id = ? WHERE id = ?", other, orderId));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
		assertThat(error.getMessage()).contains("owner");
		assertThat(jdbc.queryForObject("SELECT user_id FROM orders WHERE id = ?", String.class, orderId))
				.isEqualTo(owner);
	}

	@Test
	void updatingOtherColumnsKeepsWorking() {
		String owner = uuid();
		insertUserRef(owner, true, true);
		String orderId = insertOrder(owner);
		jdbc.update("UPDATE orders SET observations = 'fragile', version = version + 1 WHERE id = ?", orderId);
		assertThat(jdbc.queryForObject("SELECT observations FROM orders WHERE id = ?", String.class, orderId))
				.isEqualTo("fragile");
	}

}
