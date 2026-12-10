package ec.edu.espe.order.repository;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Registers the local copies of users and products through the stored procedures of the order database. The
 * calls join the surrounding transaction, so they commit or roll back together with the order they support.
 */
@Repository
public class ReferenceRegistry {

	private final JdbcTemplate jdbc;

	public ReferenceRegistry(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	public void registerUser(UUID userId, boolean active, boolean client) {
		jdbc.update("CALL sp_register_user_ref(?, ?, ?)", userId.toString(), active, client);
	}

	public void registerProduct(UUID productId, String sku, boolean active) {
		jdbc.update("CALL sp_register_product_ref(?, ?, ?)", productId.toString(), sku, active);
	}

}
