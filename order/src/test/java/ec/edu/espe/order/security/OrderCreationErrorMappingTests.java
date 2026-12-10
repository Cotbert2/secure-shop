package ec.edu.espe.order.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.edu.espe.order.client.UpstreamUnavailableException;
import ec.edu.espe.order.controller.OrderController;
import ec.edu.espe.order.exception.InsufficientStockException;
import ec.edu.espe.order.exception.ProductUnavailableException;
import ec.edu.espe.order.service.OrderService;
import ec.edu.espe.order.support.UsersServiceStub;
import java.util.List;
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
class OrderCreationErrorMappingTests {

	private static final String BODY = "{\"items\":[{\"productId\":\"" + UUID.randomUUID() + "\",\"quantity\":1}]}";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private MockRestServiceServer usersServer;

	@MockitoBean
	private OrderService orderService;

	@BeforeEach
	void authenticateAsCliente() {
		usersServer.reset();
		UsersServiceStub.expectUser(usersServer, "cliente", UUID.randomUUID(), "CLIENTE");
	}

	@Test
	void unavailableProductsAreMappedTo422WithCodeAndProductIds() throws Exception {
		UUID productId = UUID.randomUUID();
		when(orderService.create(any(), any())).thenThrow(new ProductUnavailableException(List.of(productId)));

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
				.contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.status").value(422))
				.andExpect(jsonPath("$.code").value("PRODUCT_UNAVAILABLE"))
				.andExpect(jsonPath("$.productIds[0]").value(productId.toString()));
	}

	@Test
	void anUnreachableProductsServiceIsMappedTo503WithoutDetails() throws Exception {
		when(orderService.create(any(), any())).thenThrow(new UpstreamUnavailableException("secret-host:8000 refused"));

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
				.contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.status").value(503))
				.andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
						org.hamcrest.Matchers.containsString("secret-host"))));
	}

	@Test
	void insufficientStockIsMappedTo409WithCodeAndProductIds() throws Exception {
		UUID productId = UUID.randomUUID();
		when(orderService.create(any(), any())).thenThrow(new InsufficientStockException(List.of(productId)));

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
				.contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"))
				.andExpect(jsonPath("$.productIds[0]").value(productId.toString()));
	}

	@Test
	void unexpectedFailuresAreMappedToAGeneric500() throws Exception {
		when(orderService.create(any(), any())).thenThrow(new IllegalStateException("jdbc:mysql://secret-host"));

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer cliente")
				.contentType(MediaType.APPLICATION_JSON).content(BODY))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.status").value(500))
				.andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.not(
						org.hamcrest.Matchers.containsString("secret-host"))));
	}

	@Test
	void standardMvcErrorsKeepTheirOwnStatus() throws Exception {
		mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete("/api/v1/orders")
				.header("Authorization", "Bearer cliente"))
				.andExpect(status().isMethodNotAllowed());
	}

}
