package ec.edu.espe.order.config;

import ec.edu.espe.order.client.HttpClients;
import ec.edu.espe.order.client.ProductsClient;
import ec.edu.espe.order.client.UsersDirectoryClient;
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

	@Bean
	ProductsClient productsClient(ClientsProperties properties) {
		ClientsProperties.Upstream products = properties.products();
		return new ProductsClient(
				HttpClients.restClient(products.baseUrl(), products.connectTimeout(), products.readTimeout()),
				products.serviceToken());
	}

	@Bean
	UsersDirectoryClient usersDirectoryClient(ClientsProperties properties) {
		ClientsProperties.Upstream users = properties.users();
		return new UsersDirectoryClient(
				HttpClients.restClient(users.baseUrl(), users.connectTimeout(), users.readTimeout()),
				users.serviceToken());
	}

}
