package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AmountInvariantsTests extends AbstractDatabaseTests {

	private static final int ERR_CHECK_VIOLATED = 3819;

	private String userId;
	private String orderId;
	private String productId;

	@BeforeEach
	void createReferences() {
		userId = uuid();
		productId = uuid();
		insertUserRef(userId, true, true);
		insertProductRef(productId, "SKU-1", true);
		orderId = insertOrder(userId);
	}

	private void insertItem(String unitPrice, int quantity, String subtotal) {
		jdbc.update("INSERT INTO order_items (id, order_id, product_id, product_name, product_sku, unit_price, "
				+ "quantity, subtotal) VALUES (?, ?, ?, 'Widget', 'SKU-1', ?, ?, ?)", uuid(), orderId, productId,
				unitPrice, quantity, subtotal);
	}

	private void assertCheckViolation(Runnable statement) {
		SQLException error = sqlError(statement);
		assertThat(error.getErrorCode()).isEqualTo(ERR_CHECK_VIOLATED);
		assertThat(error.getMessage()).contains("Check constraint");
	}

	@Test
	void validItemIsAccepted() {
		insertItem("10.50", 3, "31.50");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class)).isEqualTo(1);
	}

	@Test
	void quantityBoundariesAreAccepted() {
		insertItem("1.00", 1, "1.00");
		jdbc.update("DELETE FROM order_items");
		insertItem("1.00", 100, "100.00");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class)).isEqualTo(1);
	}

	@Test
	void quantityBelowOneIsRejected() {
		assertCheckViolation(() -> insertItem("10.00", 0, "0.00"));
	}

	@Test
	void quantityAboveOneHundredIsRejected() {
		assertCheckViolation(() -> insertItem("1.00", 101, "101.00"));
	}

	@Test
	void negativeUnitPriceIsRejected() {
		assertCheckViolation(() -> insertItem("-1.00", 2, "-2.00"));
	}

	@Test
	void subtotalThatIsNotPriceTimesQuantityIsRejected() {
		assertCheckViolation(() -> insertItem("10.00", 2, "19.99"));
	}

	@Test
	void updateBreakingTheSubtotalIsRejected() {
		insertItem("10.00", 2, "20.00");
		assertCheckViolation(() -> jdbc.update("UPDATE order_items SET quantity = 5"));
	}

	@Test
	void negativeOrderTotalIsRejected() {
		assertCheckViolation(() -> jdbc.update("UPDATE orders SET total = -0.01 WHERE id = ?", orderId));
	}

	@Test
	void zeroAndPositiveOrderTotalsAreAccepted() {
		jdbc.update("UPDATE orders SET total = 0.00 WHERE id = ?", orderId);
		jdbc.update("UPDATE orders SET total = 123.45 WHERE id = ?", orderId);
		assertThat(jdbc.queryForObject("SELECT total FROM orders WHERE id = ?", java.math.BigDecimal.class, orderId))
				.isEqualByComparingTo("123.45");
	}

}
