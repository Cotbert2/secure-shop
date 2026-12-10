package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrderItemProductTriggersTests extends AbstractDatabaseTests {

	private String orderId;

	@BeforeEach
	void createOrder() {
		String userId = uuid();
		insertUserRef(userId, true, true);
		orderId = insertOrder(userId);
	}

	@Test
	void itemForInactiveProductIsRejectedOnInsert() {
		String productId = uuid();
		insertProductRef(productId, "SKU-1", false);
		SQLException error = sqlError(() -> insertItem(orderId, productId));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
		assertThat(error.getMessage()).contains("product");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class)).isZero();
	}

	@Test
	void itemForActiveProductIsAcceptedOnInsert() {
		String productId = uuid();
		insertProductRef(productId, "SKU-1", true);
		insertItem(orderId, productId);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class)).isEqualTo(1);
	}

	@Test
	void itemCannotBePointedAtAnInactiveProductOnUpdate() {
		String active = uuid();
		String inactive = uuid();
		insertProductRef(active, "SKU-1", true);
		insertProductRef(inactive, "SKU-2", false);
		String itemId = insertItem(orderId, active);
		SQLException error = sqlError(
				() -> jdbc.update("UPDATE order_items SET product_id = ? WHERE id = ?", inactive, itemId));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
		assertThat(jdbc.queryForObject("SELECT product_id FROM order_items WHERE id = ?", String.class, itemId))
				.isEqualTo(active);
	}

	@Test
	void itemCanBeUpdatedWhileItsProductIsActive() {
		String productId = uuid();
		insertProductRef(productId, "SKU-1", true);
		String itemId = insertItem(orderId, productId);
		jdbc.update("UPDATE order_items SET quantity = 3, subtotal = 30.00 WHERE id = ?", itemId);
		assertThat(jdbc.queryForObject("SELECT quantity FROM order_items WHERE id = ?", Integer.class, itemId))
				.isEqualTo(3);
	}

	@Test
	void itemOfAProductDeactivatedLaterIsRejectedOnUpdate() {
		String productId = uuid();
		insertProductRef(productId, "SKU-1", true);
		String itemId = insertItem(orderId, productId);
		jdbc.update("CALL sp_register_product_ref(?, ?, ?)", productId, "SKU-1", false);
		SQLException error = sqlError(
				() -> jdbc.update("UPDATE order_items SET quantity = 5, subtotal = 50.00 WHERE id = ?", itemId));
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
	}

}
