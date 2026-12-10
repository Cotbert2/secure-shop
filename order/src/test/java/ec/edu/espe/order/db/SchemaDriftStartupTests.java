package ec.edu.espe.order.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.flywaydb.core.Flyway;
import org.hibernate.tool.schema.spi.SchemaManagementException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import ec.edu.espe.order.OrderApplication;

/**
 * Proves that Hibernate {@code ddl-auto: validate} stops the application from starting when the database no longer
 * matches the entity mapping (T-21). The application context is built by hand against a private container so the
 * deliberately broken schema never reaches the context cache shared by the other tests.
 */
@Testcontainers
class SchemaDriftStartupTests {

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withCommand("--log-bin-trust-function-creators=1");

	@Test
	void theApplicationRefusesToStartWhenTheSchemaDriftsFromTheMapping() throws Exception {
		Flyway.configure()
				.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
				.load()
				.migrate();

		try (ConfigurableApplicationContext healthy = startApplication()) {
			assertThat(healthy.isActive()).as("application starts against the migrated schema").isTrue();
		}

		try (var connection = java.sql.DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(),
				MYSQL.getPassword()); var statement = connection.createStatement()) {
			statement.execute("ALTER TABLE orders DROP COLUMN observations");
		}

		assertThatThrownBy(this::startApplication)
				.hasRootCauseInstanceOf(SchemaManagementException.class)
				.rootCause()
				.hasMessageContaining("observations");
	}

	private ConfigurableApplicationContext startApplication() {
		return new SpringApplicationBuilder(OrderApplication.class)
				.web(WebApplicationType.SERVLET)
				.properties("spring.datasource.url=" + MYSQL.getJdbcUrl(),
						"spring.datasource.username=" + MYSQL.getUsername(),
						"spring.datasource.password=" + MYSQL.getPassword(),
						"server.port=0", "spring.main.banner-mode=off")
				.run();
	}

}
