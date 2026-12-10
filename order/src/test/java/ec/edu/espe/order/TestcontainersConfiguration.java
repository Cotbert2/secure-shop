package ec.edu.espe.order;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.testcontainers.mysql.MySQLContainer;

@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	@Bean
	@ServiceConnection
	MySQLContainer mysqlContainer() {
		// Binary logging is on by default in MySQL 8; creating triggers as a non-SUPER user then fails with
		// error 1419 unless this flag is set. The compose order-db service needs the same flag.
		return new MySQLContainer("mysql:8.4").withCommand("--log-bin-trust-function-creators=1");
	}

}
