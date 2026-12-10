package ec.edu.espe.order.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.edu.espe.order.controller.OrderController;
import ec.edu.espe.order.dto.CreateOrderRequest;
import ec.edu.espe.order.dto.OrderResponse;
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

@WebMvcTest(controllers = OrderController.class)
@Import({SecurityConfig.class, UsersServiceStub.class})
class OrderCreationAuthorizationTests {

	private static final String BODY = """
			{"userId":"%s","observations":"x","items":[
			{"productId":"%s","productSku":"SKU-1","productName":"Mouse","unitPrice":12.50,"quantity":2}]}
			""".formatted(UUID.randomUUID(), UUID.randomUUID());

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private MockRestServiceServer usersServer;

	@MockitoBean
	private OrderService orderService;

	@BeforeEach
	void resetStub() {
		usersServer.reset();
	}

	@Test
	void clienteCanCreateOrders() throws Exception {
		UsersServiceStub.expectUser(usersServer, "cliente", UUID.randomUUID(), "CLIENTE");
		when(orderService.create(any(CreateOrderRequest.class))).thenReturn(OrderResponse.builder().build());

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
				.contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isCreated());
	}

	@Test
	void adminGets403Json() throws Exception {
		UsersServiceStub.expectUser(usersServer, "admin", UUID.randomUUID(), "ADMIN");

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer admin")
				.contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.status").value(403))
				.andExpect(jsonPath("$.path").value("/api/v1/orders"));
		verify(orderService, never()).create(any());
	}

	@Test
	void operadorGets403Json() throws Exception {
		UsersServiceStub.expectUser(usersServer, "operador", UUID.randomUUID(), "OPERADOR");

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer operador")
				.contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.status").value(403));
		verify(orderService, never()).create(any());
	}

}
