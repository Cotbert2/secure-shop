package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class ReferenceTablesTests extends AbstractDatabaseTests {

	@Test
	void orderForUnknownUserIsRejectedByForeignKey() {
		SQLException error = sqlError(() -> insertOrder(uuid()));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_FK_VIOLATION);
		assertThat(error.getErrorCode()).isEqualTo(ERR_NO_REFERENCED_ROW);
	}

	@Test
	void orderForKnownUserIsAccepted() {
		String userId = uuid();
		insertUserRef(userId, true, true);
		insertOrder(userId);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE user_id = ?", Integer.class, userId))
				.isEqualTo(1);
	}

	@Test
	void itemForUnknownProductIsRejectedByForeignKey() {
		String userId = uuid();
		insertUserRef(userId, true, true);
		String orderId = insertOrder(userId);
		SQLException error = sqlError(() -> insertItem(orderId, uuid()));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_FK_VIOLATION);
		assertThat(error.getErrorCode()).isEqualTo(ERR_NO_REFERENCED_ROW);
	}

	@Test
	void itemForKnownProductIsAccepted() {
		String userId = uuid();
		String productId = uuid();
		insertUserRef(userId, true, true);
		insertProductRef(productId, "SKU-1", true);
		String orderId = insertOrder(userId);
		insertItem(orderId, productId);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_items WHERE order_id = ?", Integer.class, orderId))
				.isEqualTo(1);
	}

	@Test
	void referenceRowsDefaultTheRegistrationTimestamp() {
		String userId = uuid();
		String productId = uuid();
		insertUserRef(userId, true, false);
		insertProductRef(productId, "SKU-2", false);
		assertThat(jdbc.queryForObject("SELECT registered_at FROM ref_users WHERE user_id = ?", Object.class, userId))
				.isNotNull();
		assertThat(jdbc.queryForObject("SELECT registered_at FROM ref_products WHERE product_id = ?", Object.class,
				productId)).isNotNull();
	}

}
