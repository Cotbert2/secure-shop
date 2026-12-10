package ec.edu.espe.order.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderSortIntegrationTests extends AbstractOrderApiTests {

	@Test
	void sortingByAnUnknownPropertyIsA400WithoutDetails() throws Exception {
		seedOrder(UUID.randomUUID(), "PENDING");
		authenticate("op", UUID.randomUUID(), "OPERADOR");

		mockMvc.perform(get("/api/v1/orders?sort=notAProperty,desc").header("Authorization", "Bearer op"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.message").value(not(containsString("notAProperty"))))
				.andExpect(jsonPath("$.message").value(not(containsString("Order"))));
	}

	@Test
	void sortingByAKnownPropertyStillWorks() throws Exception {
		seedOrder(UUID.randomUUID(), "PENDING");
		authenticate("op", UUID.randomUUID(), "OPERADOR");

		mockMvc.perform(get("/api/v1/orders?sort=total,asc").header("Authorization", "Bearer op"))
				.andExpect(status().isOk());
	}

}
