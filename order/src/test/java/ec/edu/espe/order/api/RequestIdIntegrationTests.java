package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.edu.espe.order.support.ServiceStubs;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The correlation id: accepted only when it matches the rule of the users service, generated otherwise, echoed on
 * every response (even a 401) and forwarded on every outbound call.
 */
class RequestIdIntegrationTests extends AbstractOrderApiTests {

	private static final String HEADER = "X-Request-Id";

	private final UUID clientId = UUID.randomUUID();

	@Test
	void aValidIncomingRequestIdIsEchoedEvenOnAnUnauthorizedResponse() throws Exception {
		mockMvc.perform(get("/api/v1/orders").header(HEADER, "trace-ABC_123.x"))
				.andExpect(status().isUnauthorized())
				.andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
						.string(HEADER, "trace-ABC_123.x"));
	}

	@Test
	void aMissingRequestIdIsGenerated() throws Exception {
		MvcResult result = mockMvc.perform(get("/api/v1/orders")).andExpect(status().isUnauthorized()).andReturn();

		String generated = result.getResponse().getHeader(HEADER);
		assertThat(generated).isNotNull();
		assertThat(UUID.fromString(generated)).isNotNull();
	}

	static Stream<String> invalidRequestIds() {
		return Stream.of("", "has space", "semi;colon", "caf\u00e9", "bad\r\nX-Injected: 1", "bad\nline",
				"trailing-newline\n", "a".repeat(65));
	}

	@ParameterizedTest
	@MethodSource("invalidRequestIds")
	void anInvalidRequestIdIsReplacedByAGeneratedOne(String incoming) throws Exception {
		MvcResult result = mockMvc.perform(get("/api/v1/orders").header(HEADER, incoming))
				.andExpect(status().isUnauthorized()).andReturn();

		String echoed = result.getResponse().getHeader(HEADER);
		assertThat(echoed).isNotEqualTo(incoming);
		assertThat(UUID.fromString(echoed)).isNotNull();
		assertThat(result.getResponse().getHeaders(HEADER)).hasSize(1);
	}

	@Test
	void aRequestIdOfExactlySixtyFourCharactersIsAccepted() throws Exception {
		String boundary = "a".repeat(64);

		MvcResult result = mockMvc.perform(get("/api/v1/orders").header(HEADER, boundary)).andReturn();

		assertThat(result.getResponse().getHeader(HEADER)).isEqualTo(boundary);
	}

	@Test
	void theRequestIdDoesNotLeakIntoTheNextRequestOnTheSameThread() throws Exception {
		mockMvc.perform(get("/api/v1/orders").header(HEADER, "first-request"));

		assertThat(MDC.get("requestId")).isNull();
	}

	@Test
	void everyOutboundCallCarriesTheIncomingRequestId() throws Exception {
		List<String> seen = new ArrayList<>();
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		usersMock.expect(requestTo(ServiceStubs.USERS_URL + "/api/v1/auth/me"))
				.andExpect(request -> seen.add(request.getHeaders().getFirst(HEADER)))
				.andRespond(meResponse());
		usersMock.expect(requestTo(ServiceStubs.USERS_URL + "/internal/v1/users/" + clientId))
				.andExpect(request -> seen.add(request.getHeaders().getFirst(HEADER)))
				.andRespond(withSuccess("{\"userId\":\"%s\",\"active\":true,\"roles\":[\"CLIENTE\"]}"
						.formatted(clientId), MediaType.APPLICATION_JSON));
		productsMock.expect(requestTo(startsWith(ServiceStubs.PRODUCTS_URL + "/internal/v1/products?ids=")))
				.andExpect(request -> seen.add(request.getHeaders().getFirst(HEADER)))
				.andRespond(withSuccess(("{\"items\":[{\"productId\":\"%s\",\"sku\":\"SKU-1\",\"name\":\"Mouse\","
						+ "\"unitPrice\":\"12.50\",\"stock\":100,\"active\":true}]}").formatted(mouse.id()),
						MediaType.APPLICATION_JSON));
		productsMock.expect(requestTo(startsWith(ServiceStubs.PRODUCTS_URL + "/internal/v1/stock/reservations/")))
				.andExpect(request -> seen.add(request.getHeaders().getFirst(HEADER)))
				.andRespond(withSuccess("{\"items\":[]}", MediaType.APPLICATION_JSON));

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer client-token")
				.header(HEADER, "inbound-42").contentType(MediaType.APPLICATION_JSON)
				.content(orderBody(mouse.id(), 1))).andExpect(status().isCreated());

		assertThat(seen).containsExactly("inbound-42", "inbound-42", "inbound-42", "inbound-42");
	}

	@Test
	void aGeneratedRequestIdIsForwardedAndMatchesTheResponseHeader() throws Exception {
		List<String> seen = new ArrayList<>();
		usersMock.expect(requestTo(ServiceStubs.USERS_URL + "/api/v1/auth/me"))
				.andExpect(request -> seen.add(request.getHeaders().getFirst(HEADER)))
				.andRespond(meResponse());

		MvcResult result = mockMvc.perform(get("/api/v1/orders").header("Authorization", "Bearer client-token"))
				.andReturn();

		assertThat(seen).hasSize(1);
		assertThat(seen.get(0)).isNotNull().isEqualTo(result.getResponse().getHeader(HEADER));
	}

	private ResponseCreator meResponse() {
		return withSuccess("{\"userId\":\"%s\",\"username\":\"jdoe\",\"roles\":[\"CLIENTE\"]}".formatted(clientId),
				MediaType.APPLICATION_JSON);
	}

}
