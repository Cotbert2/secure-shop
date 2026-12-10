package ec.edu.espe.order.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.edu.espe.order.controller.OrderController;
import ec.edu.espe.order.dto.CreateOrderRequest;
import ec.edu.espe.order.dto.OrderResponse;
import ec.edu.espe.order.dto.ReplaceOrderRequest;
import ec.edu.espe.order.service.OrderService;
import ec.edu.espe.order.support.UsersServiceStub;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

@WebMvcTest(controllers = OrderController.class)
@Import({SecurityConfig.class, UsersServiceStub.class})
class OrderRequestBindingTests {

	private static final String ITEM = """
			{"productId":"%s","quantity":2}
			""".formatted(UUID.randomUUID());

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private MockRestServiceServer usersServer;

	@Autowired
	private JsonMapper jsonMapper;

	@MockitoBean
	private OrderService orderService;

	private final UUID callerId = UUID.randomUUID();

	@BeforeEach
	void authenticateAsCliente() {
		usersServer.reset();
		UsersServiceStub.expectUser(usersServer, "cliente", callerId, "CLIENTE");
	}

	@Test
	void theOwnerComesFromThePrincipal() throws Exception {
		when(orderService.create(any(), any())).thenReturn(OrderResponse.builder().build());

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"observations\":\"x\",\"items\":[" + ITEM + "]}"))
				.andExpect(status().isCreated());

		verify(orderService).create(eq(callerId), any(CreateOrderRequest.class));
	}

	@Test
	void anOwnerSentByTheClientIsRejectedWith400() throws Exception {
		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"userId\":\"" + UUID.randomUUID() + "\",\"items\":[" + ITEM + "]}"))
				.andExpect(status().isBadRequest());

		verify(orderService, never()).create(any(), any());
	}

	@Test
	void unknownPropertiesInsideItemsAreRejectedWith400() throws Exception {
		String item = ITEM.replace("\"quantity\":2", "\"quantity\":2,\"discount\":99");

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"items\":[" + item + "]}"))
				.andExpect(status().isBadRequest());

		verify(orderService, never()).create(any(), any());
	}

	@Test
	void clientSuppliedPricesSkusAndNamesAreRejectedWith400() throws Exception {
		for (String forbidden : new String[] {"\"unitPrice\":0.01", "\"productSku\":\"X\"",
				"\"productName\":\"Free\""}) {
			usersServer.reset();
			UsersServiceStub.expectUser(usersServer, "cliente", callerId, "CLIENTE");
			String item = ITEM.replace("\"quantity\":2", "\"quantity\":2," + forbidden);

			mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"items\":[" + item + "]}"))
					.andExpect(status().isBadRequest());
		}

		verify(orderService, never()).create(any(), any());
	}

	@Test
	void replaceRequestsRejectUnknownProperties() {
		assertThatThrownBy(() -> jsonMapper.readValue(
				"{\"userId\":\"" + UUID.randomUUID() + "\",\"items\":[" + ITEM + "]}", ReplaceOrderRequest.class))
				.isInstanceOf(tools.jackson.core.JacksonException.class);

		assertThat(jsonMapper.readValue("{\"items\":[" + ITEM + "]}", ReplaceOrderRequest.class).getItems())
				.hasSize(1);
	}

}
