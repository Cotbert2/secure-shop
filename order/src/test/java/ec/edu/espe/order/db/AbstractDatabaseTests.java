package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import ec.edu.espe.order.TestcontainersConfiguration;

/**
 * Base class for tests that exercise the database rules with raw SQL, bypassing the application,
 * against the real MySQL container after Flyway has migrated it.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
abstract class AbstractDatabaseTests {

	protected static final String SQLSTATE_FK_VIOLATION = "23000";
	protected static final int ERR_NO_REFERENCED_ROW = 1452;
	protected static final String SQLSTATE_CUSTOM = "45000";

	@Autowired
	protected JdbcTemplate jdbc;

	@AfterEach
	void cleanDatabase() {
		jdbc.update("DELETE FROM order_status_history");
		jdbc.update("DELETE FROM order_items");
		jdbc.update("DELETE FROM orders");
		jdbc.update("DELETE FROM ref_products");
		jdbc.update("DELETE FROM ref_users");
	}

	protected static String uuid() {
		return UUID.randomUUID().toString();
	}

	protected void insertUserRef(String userId, boolean active, boolean client) {
		jdbc.update("INSERT INTO ref_users (user_id, active, is_client) VALUES (?, ?, ?)", userId, active, client);
	}

	protected void insertProductRef(String productId, String sku, boolean active) {
		jdbc.update("INSERT INTO ref_products (product_id, sku, active) VALUES (?, ?, ?)", productId, sku, active);
	}

	protected String insertOrder(String userId) {
		String id = uuid();
		insertOrder(id, userId);
		return id;
	}

	protected void insertOrder(String id, String userId) {
		jdbc.update("INSERT INTO orders (id, user_id, order_status, total, version, created_at, updated_at) "
				+ "VALUES (?, ?, 'PENDING', 0.00, 0, NOW(6), NOW(6))", id, userId);
	}

	protected String insertItem(String orderId, String productId) {
		String id = uuid();
		jdbc.update("INSERT INTO order_items (id, order_id, product_id, product_name, product_sku, unit_price, "
				+ "quantity, subtotal) VALUES (?, ?, ?, 'Widget', 'SKU-1', 10.00, 2, 20.00)", id, orderId, productId);
		return id;
	}

	/** Runs the statement and returns the SQLException raised by MySQL; fails if nothing is raised. */
	protected SQLException sqlError(Runnable statement) {
		try {
			statement.run();
		}
		catch (DataAccessException ex) {
			Throwable cause = ex;
			while (cause != null && !(cause instanceof SQLException)) {
				cause = cause.getCause();
			}
			assertThat(cause).as("a SQLException caused by %s", ex).isNotNull();
			return (SQLException) cause;
		}
		throw new AssertionError("Expected the database to reject the statement, but it was accepted");
	}

}
