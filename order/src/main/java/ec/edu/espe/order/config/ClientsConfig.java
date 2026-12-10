package ec.edu.espe.order.config;

import ec.edu.espe.order.client.HttpClients;
import ec.edu.espe.order.security.UsersClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ClientsProperties.class)
public class ClientsConfig {

	@Bean
	UsersClient usersClient(ClientsProperties properties) {
		ClientsProperties.Upstream users = properties.users();
		return new UsersClient(HttpClients.restClient(users.baseUrl(), users.connectTimeout(), users.readTimeout()));
	}

}
