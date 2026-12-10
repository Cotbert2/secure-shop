package ec.edu.espe.order.api;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderPaginationIntegrationTests extends AbstractOrderApiTests {

	@Test
	void aHugePageSizeIsCappedAtFifty() throws Exception {
		UUID client = UUID.randomUUID();
		for (int i = 0; i < 55; i++) {
			seedOrder(client, "PENDING");
		}
		authenticate("op", UUID.randomUUID(), "OPERADOR");

		mockMvc.perform(get("/api/v1/orders?size=100000").header("Authorization", "Bearer op"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content", hasSize(50)));
	}

	@Test
	void anExplicitSmallerPageSizeIsHonoured() throws Exception {
		UUID client = UUID.randomUUID();
		for (int i = 0; i < 12; i++) {
			seedOrder(client, "PENDING");
		}
		authenticate("op", UUID.randomUUID(), "OPERADOR");

		mockMvc.perform(get("/api/v1/orders?size=7").header("Authorization", "Bearer op"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content", hasSize(7)));
	}

}
