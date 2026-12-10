package ec.edu.espe.order.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class ProductsClientTests {

	private static final String TOKEN = "products-token-with-at-least-32-characters";

	private final RestClient.Builder builder = RestClient.builder().baseUrl("http://products.test");
	private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
	private final ProductsClient client = new ProductsClient(builder.build(), TOKEN);

	private final UUID first = UUID.randomUUID();
	private final UUID second = UUID.randomUUID();

	@Test
	void looksProductsUpWithTheServiceTokenAndTheCommaSeparatedIds() {
		server.expect(requestTo(org.hamcrest.Matchers.startsWith(
						"http://products.test/internal/v1/products?ids=")))
				.andExpect(method(HttpMethod.GET))
				.andExpect(header("X-Service-Token", TOKEN))
				.andExpect(request -> assertThat(URLDecoder.decode(request.getURI().getRawQuery(),
						StandardCharsets.UTF_8)).isEqualTo("ids=" + first + "," + second))
				.andRespond(withSuccess("""
						{"items":[
						{"productId":"%s","sku":"SKU-1","name":"Mouse","unitPrice":"12.50","stock":7,"active":true},
						{"productId":"%s","sku":"SKU-2","name":"Keyboard","unitPrice":"30.00","stock":0,"active":false}]}
						""".formatted(first, second), MediaType.APPLICATION_JSON));

		List<ProductInfo> products = client.lookup(List.of(first, second));

		assertThat(products).hasSize(2);
		assertThat(products.get(0).productId()).isEqualTo(first);
		assertThat(products.get(0).sku()).isEqualTo("SKU-1");
		assertThat(products.get(0).name()).isEqualTo("Mouse");
		assertThat(products.get(0).unitPrice()).isEqualByComparingTo(new BigDecimal("12.50"));
		assertThat(products.get(0).active()).isTrue();
		assertThat(products.get(1).active()).isFalse();
		server.verify();
	}

	@Test
	void anAnswerWithAProductThatWasNotRequestedIsRejected() {
		server.expect(requestTo(org.hamcrest.Matchers.startsWith("http://products.test/internal/v1/products")))
				.andRespond(withSuccess("""
						{"items":[
						{"productId":"%s","sku":"SKU-9","name":"Other","unitPrice":"1.00","stock":1,"active":true}]}
						""".formatted(UUID.randomUUID()), MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.lookup(List.of(first))).isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void anAnswerThatRepeatsAProductIsRejected() {
		server.expect(requestTo(org.hamcrest.Matchers.startsWith("http://products.test/internal/v1/products")))
				.andRespond(withSuccess("""
						{"items":[
						{"productId":"%1$s","sku":"SKU-1","name":"Mouse","unitPrice":"1.00","stock":1,"active":true},
						{"productId":"%1$s","sku":"SKU-1","name":"Mouse","unitPrice":"9.00","stock":1,"active":true}]}
						""".formatted(first), MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.lookup(List.of(first))).isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void anUnauthorizedAnswerIsReportedAsUnavailable() {
		server.expect(requestTo(org.hamcrest.Matchers.startsWith("http://products.test/internal/v1/products")))
				.andRespond(withStatus(HttpStatus.UNAUTHORIZED));

		assertThatThrownBy(() -> client.lookup(List.of(first))).isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void serverErrorsAreReportedAsUnavailable() {
		server.expect(requestTo(org.hamcrest.Matchers.startsWith("http://products.test/internal/v1/products")))
				.andRespond(withStatus(HttpStatus.BAD_GATEWAY));

		assertThatThrownBy(() -> client.lookup(List.of(first))).isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void ioFailuresAreReportedAsUnavailable() {
		server.expect(requestTo(org.hamcrest.Matchers.startsWith("http://products.test/internal/v1/products")))
				.andRespond(request -> {
					throw new IOException("connection reset");
				});

		assertThatThrownBy(() -> client.lookup(List.of(first))).isInstanceOf(UpstreamUnavailableException.class);
	}

	@Test
	void pricesWithMoreThanTwoDecimalsAreRejectedAsAnInvalidAnswer() {
		server.expect(requestTo(org.hamcrest.Matchers.startsWith("http://products.test/internal/v1/products")))
				.andRespond(withSuccess("""
						{"items":[{"productId":"%s","sku":"S","name":"N","unitPrice":"1.005","stock":1,"active":true}]}
						""".formatted(first), MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.lookup(List.of(first))).isInstanceOf(UpstreamUnavailableException.class);
	}

	@org.junit.jupiter.params.ParameterizedTest
	@org.junit.jupiter.params.provider.ValueSource(strings = { "-0.01", "-10.00" })
	void negativePricesAreRejectedAsAnInvalidAnswer(String unitPrice) {
		server.expect(requestTo(org.hamcrest.Matchers.startsWith("http://products.test/internal/v1/products")))
				.andRespond(withSuccess("""
						{"items":[{"productId":"%s","sku":"S","name":"N","unitPrice":"%s","stock":1,"active":true}]}
						""".formatted(first, unitPrice), MediaType.APPLICATION_JSON));

		assertThatThrownBy(() -> client.lookup(List.of(first))).isInstanceOf(UpstreamUnavailableException.class);
	}

}
