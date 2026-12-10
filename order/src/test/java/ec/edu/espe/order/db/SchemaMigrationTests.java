package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import ec.edu.espe.order.TestcontainersConfiguration;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class SchemaMigrationTests {

	@Autowired
	private JdbcTemplate jdbc;

	@Value("${spring.jpa.hibernate.ddl-auto}")
	private String ddlAuto;

	@Test
	void hibernateOnlyValidatesTheSchema() {
		assertThat(ddlAuto).isEqualTo("validate");
	}

	@Test
	void flywayAppliesTheBaselineMigration() {
		List<String> versions = jdbc.queryForList(
				"SELECT version FROM flyway_schema_history WHERE success = 1 ORDER BY installed_rank", String.class);
		assertThat(versions).startsWith("1");
	}

	@Test
	void ordersAndItemsTablesExist() {
		List<String> tables = jdbc.queryForList(
				"SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()", String.class);
		assertThat(tables).contains("orders", "order_items");
	}

	@Test
	void itemsHaveTheUniqueConstraintAndForeignKeyToOrders() {
		List<String> constraints = jdbc.queryForList(
				"SELECT constraint_name FROM information_schema.table_constraints "
						+ "WHERE table_schema = DATABASE() AND table_name = 'order_items'",
				String.class);
		assertThat(constraints).contains("uq_order_item", "fk_items_order");
	}

	@Test
	void indexesAreCreated() {
		List<String> indexes = jdbc.queryForList(
				"SELECT DISTINCT index_name FROM information_schema.statistics WHERE table_schema = DATABASE()",
				String.class);
		assertThat(indexes).contains("idx_order_user_id", "idx_order_status", "idx_order_created_at",
				"idx_order_item_product_id");
	}

}
