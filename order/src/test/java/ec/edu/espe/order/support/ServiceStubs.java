package ec.edu.espe.order.support;

import ec.edu.espe.order.client.ProductsClient;
import ec.edu.espe.order.client.RequestIdInterceptor;
import ec.edu.espe.order.client.UsersDirectoryClient;
import ec.edu.espe.order.security.UsersClient;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Replaces every outbound HTTP client of a full application context with one bound to a
 * {@link MockRestServiceServer}. The primary beans win over the production ones without bean overriding.
 * Expectations are unordered so a test can script the calls it cares about.
 */
@TestConfiguration(proxyBeanMethods = false)
public class ServiceStubs {

	public static final String USERS_URL = "http://users.test";

	public static final String PRODUCTS_URL = "http://products.test";

	public static final String USERS_SERVICE_TOKEN = "users-service-token-with-at-least-32-chars";

	public static final String PRODUCTS_SERVICE_TOKEN = "products-service-token-with-at-least-32-chars";

	private final RestClient.Builder usersBuilder = RestClient.builder().baseUrl(USERS_URL)
			.requestInterceptor(new RequestIdInterceptor());

	private final RestClient.Builder productsBuilder = RestClient.builder().baseUrl(PRODUCTS_URL)
			.requestInterceptor(new RequestIdInterceptor());

	private final MockRestServiceServer usersServer = MockRestServiceServer.bindTo(usersBuilder)
			.ignoreExpectOrder(true).build();

	private final MockRestServiceServer productsServer = MockRestServiceServer.bindTo(productsBuilder)
			.ignoreExpectOrder(true).build();

	@Bean
	MockRestServiceServer usersMock() {
		return usersServer;
	}

	@Bean
	MockRestServiceServer productsMock() {
		return productsServer;
	}

	@Bean
	@Primary
	UsersClient stubbedUsersClient() {
		return new UsersClient(usersBuilder.build());
	}

	@Bean
	@Primary
	UsersDirectoryClient stubbedUsersDirectoryClient() {
		return new UsersDirectoryClient(usersBuilder.build(), USERS_SERVICE_TOKEN);
	}

	@Bean
	@Primary
	ProductsClient stubbedProductsClient() {
		return new ProductsClient(productsBuilder.build(), PRODUCTS_SERVICE_TOKEN);
	}

}
