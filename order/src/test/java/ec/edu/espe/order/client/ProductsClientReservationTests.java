package ec.edu.espe.order.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ec.edu.espe.order.exception.InsufficientStockException;
import ec.edu.espe.order.exception.ProductUnavailableException;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ProductsClientReservationTests {

	private static final String TOKEN = "products-token-with-at-least-32-characters";

	private final RestClient.Builder builder = RestClient.builder().baseUrl("http://products.test");
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
	private final ProductsClient client = new ProductsClient(builder.build(), TOKEN);

	private final UUID orderId = UUID.randomUUID();
	private final UUID productId = UUID.randomUUID();
	private final String url = "http://products.test/internal/v1/stock/reservations/" + orderId;

	@Test
	void putsExactlyTheRequestedQuantitiesWithTheServiceToken() {
		server.expect(requestTo(url))
				.andExpect(method(HttpMethod.PUT))
				.andExpect(header("X-Service-Token", TOKEN))
				.andExpect(content().json("{\"items\":[{\"productId\":\"" + productId + "\",\"quantity\":3}]}", true))
				.andRespond(withSuccess("{\"orderId\":\"" + orderId + "\",\"items\":[]}", MediaType.APPLICATION_JSON));

		client.reserve(orderId, List.of(new ReservationLine(productId, 3)));

		server.verify();
	}

	@Test
	void anEmptyListReleasesTheReservation() {
		server.expect(requestTo(url))
				.andExpect(method(HttpMethod.PUT))
				.andExpect(content().json("{\"items\":[]}", true))
				.andRespond(withSuccess("{\"orderId\":\"" + orderId + "\",\"items\":[]}", MediaType.APPLICATION_JSON));

		client.release(orderId);

		server.verify();
	}

	@Test
	void insufficientStockCarriesTheProductIds() {
		server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.CONFLICT)
				.contentType(MediaType.APPLICATION_JSON)
				.body("{\"code\":\"INSUFFICIENT_STOCK\",\"productIds\":[\"" + productId + "\"]}"));

		assertThatThrownBy(() -> client.reserve(orderId, List.of(new ReservationLine(productId, 3))))
				.isInstanceOfSatisfying(InsufficientStockException.class,
						ex -> assertThat(ex.getProductIds()).containsExactly(productId));
	}

	@Test
	void unavailableProductsCarryTheProductIds() {
		server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
				.contentType(MediaType.APPLICATION_JSON)
				.body("{\"code\":\"PRODUCT_UNAVAILABLE\",\"productIds\":[\"" + productId + "\"]}"));

		assertThatThrownBy(() -> client.reserve(orderId, List.of(new ReservationLine(productId, 3))))
				.isInstanceOfSatisfying(ProductUnavailableException.class,
						ex -> assertThat(ex.getProductIds()).containsExactly(productId));
	}

	@Test
	void unauthorizedAndServerErrorsAreReportedAsUnavailable() {
		server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
		assertThatThrownBy(() -> client.reserve(orderId, List.of(new ReservationLine(productId, 1))))
				.isInstanceOf(UpstreamUnavailableException.class);

		server.reset();
		server.expect(requestTo(url)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
		assertThatThrownBy(() -> client.reserve(orderId, List.of(new ReservationLine(productId, 1))))
				.isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void ioFailuresAreReportedAsUnavailable() {
		server.expect(requestTo(url)).andRespond(request -> {
			throw new IOException("read timed out");
		});

		assertThatThrownBy(() -> client.release(orderId)).isInstanceOf(UpstreamUnavailableException.class);
	}

}
