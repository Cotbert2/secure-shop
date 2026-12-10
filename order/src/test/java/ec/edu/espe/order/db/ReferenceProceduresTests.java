package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReferenceProceduresTests extends AbstractDatabaseTests {

	@Test
	void registerUserCreatesTheRow() {
		String userId = uuid();
		jdbc.update("CALL sp_register_user_ref(?, ?, ?)", userId, true, true);
		Map<String, Object> row = jdbc.queryForMap("SELECT active, is_client FROM ref_users WHERE user_id = ?",
				userId);
		assertThat(row.get("active")).isIn(true, 1);
		assertThat(row.get("is_client")).isIn(true, 1);
	}

	@Test
	void registerUserTwiceUpdatesFlagsWithoutDuplicating() {
		String userId = uuid();
		jdbc.update("CALL sp_register_user_ref(?, ?, ?)", userId, true, true);
		jdbc.update("CALL sp_register_user_ref(?, ?, ?)", userId, false, false);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ref_users WHERE user_id = ?", Integer.class, userId))
				.isEqualTo(1);
		Map<String, Object> row = jdbc.queryForMap("SELECT active, is_client FROM ref_users WHERE user_id = ?",
				userId);
		assertThat(row.get("active")).isIn(false, 0);
		assertThat(row.get("is_client")).isIn(false, 0);
	}

	@Test
	void registerUserRejectsBadArguments() {
		assertRejected(() -> jdbc.update("CALL sp_register_user_ref(?, ?, ?)", null, true, true), "user_id");
		assertRejected(() -> jdbc.update("CALL sp_register_user_ref(?, ?, ?)", "not-a-uuid", true, true), "user_id");
		assertRejected(() -> jdbc.update("CALL sp_register_user_ref(?, ?, ?)", uuid(), null, true), "active");
		assertRejected(() -> jdbc.update("CALL sp_register_user_ref(?, ?, ?)", uuid(), true, null), "is_client");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ref_users", Integer.class)).isZero();
	}

	@Test
	void registerProductCreatesTheRow() {
		String productId = uuid();
		jdbc.update("CALL sp_register_product_ref(?, ?, ?)", productId, "SKU-1", true);
		Map<String, Object> row = jdbc.queryForMap("SELECT sku, active FROM ref_products WHERE product_id = ?",
				productId);
		assertThat(row.get("sku")).isEqualTo("SKU-1");
		assertThat(row.get("active")).isIn(true, 1);
	}

	@Test
	void registerProductTwiceUpdatesSkuAndFlagWithoutDuplicating() {
		String productId = uuid();
		jdbc.update("CALL sp_register_product_ref(?, ?, ?)", productId, "SKU-1", true);
		jdbc.update("CALL sp_register_product_ref(?, ?, ?)", productId, "SKU-2", false);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ref_products WHERE product_id = ?", Integer.class,
				productId)).isEqualTo(1);
		Map<String, Object> row = jdbc.queryForMap("SELECT sku, active FROM ref_products WHERE product_id = ?",
				productId);
		assertThat(row.get("sku")).isEqualTo("SKU-2");
		assertThat(row.get("active")).isIn(false, 0);
	}

	@Test
	void registerProductRejectsBadArguments() {
		assertRejected(() -> jdbc.update("CALL sp_register_product_ref(?, ?, ?)", null, "SKU-1", true), "product_id");
		assertRejected(() -> jdbc.update("CALL sp_register_product_ref(?, ?, ?)", "123", "SKU-1", true), "product_id");
		assertRejected(() -> jdbc.update("CALL sp_register_product_ref(?, ?, ?)", uuid(), null, true), "sku");
		assertRejected(() -> jdbc.update("CALL sp_register_product_ref(?, ?, ?)", uuid(), "  ", true), "sku");
		assertRejected(() -> jdbc.update("CALL sp_register_product_ref(?, ?, ?)", uuid(), "SKU-1", null), "active");
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ref_products", Integer.class)).isZero();
	}

	private void assertRejected(Runnable call, String expectedMessagePart) {
		SQLException error = sqlError(call);
		assertThat(error.getSQLState()).isEqualTo(SQLSTATE_CUSTOM);
		assertThat(error.getMessage()).contains(expectedMessagePart);
	}

}
