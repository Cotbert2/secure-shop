package ec.edu.espe.order.api;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

class OrderReadIntegrationTests extends AbstractOrderApiTests {

	private final UUID clientA = UUID.randomUUID();
	private final UUID clientB = UUID.randomUUID();
	private final UUID staff = UUID.randomUUID();

	private ResultActions getAs(String token, String url) throws Exception {
		return mockMvc.perform(get(url).header("Authorization", "Bearer " + token));
	}

	@Test
	void aClientListsOnlyTheirOwnOrdersAndNeverTheDeletedOnes() throws Exception {
		UUID mine = seedOrder(clientA, "PENDING");
		seedOrder(clientA, "PENDING", true);
		seedOrder(clientB, "PENDING");
		authenticate("a", clientA, "CLIENTE");

		getAs("a", "/api/v1/orders")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content", hasSize(1)))
				.andExpect(jsonPath("$.content[0].id").value(mine.toString()))
				.andExpect(jsonPath("$.content[0].userId").value(clientA.toString()))
				.andExpect(jsonPath("$.content[0].items", hasSize(1)));
	}

	@Test
	void anOperatorListsEveryOrderThatIsNotDeleted() throws Exception {
		UUID first = seedOrder(clientA, "PENDING");
		UUID second = seedOrder(clientB, "CONFIRMED");
		seedOrder(clientB, "PENDING", true);
		authenticate("op", staff, "OPERADOR");

		getAs("op", "/api/v1/orders")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content", hasSize(2)))
				.andExpect(jsonPath("$.content[*].id", containsInAnyOrder(first.toString(), second.toString())));
	}

	@Test
	void anAdminListsEveryOrderThatIsNotDeleted() throws Exception {
		seedOrder(clientA, "PENDING");
		seedOrder(clientB, "PENDING");
		authenticate("admin", staff, "ADMIN");

		getAs("admin", "/api/v1/orders")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.content", hasSize(2)));
	}

	@Test
	void aUserWithoutAnyKnownRoleCannotListOrders() throws Exception {
		seedOrder(clientA, "PENDING");
		authenticate("nobody", staff);

		getAs("nobody", "/api/v1/orders").andExpect(status().isForbidden());
	}

	@Test
	void aClientReadsTheirOwnOrderWithItsItems() throws Exception {
		UUID mine = seedOrder(clientA, "PENDING");
		authenticate("a", clientA, "CLIENTE");

		getAs("a", "/api/v1/orders/" + mine)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.id").value(mine.toString()))
				.andExpect(jsonPath("$.items", hasSize(1)))
				.andExpect(jsonPath("$.items[0].productSku").value("SKU-SEED"));
	}

	@Test
	void aClientGets404ForSomeoneElsesOrder() throws Exception {
		UUID theirs = seedOrder(clientB, "PENDING");
		authenticate("a", clientA, "CLIENTE");

		getAs("a", "/api/v1/orders/" + theirs).andExpect(status().isNotFound());
	}

	@Test
	void anOperatorAndAnAdminCanReadAnyOrder() throws Exception {
		UUID theirs = seedOrder(clientB, "PENDING");
		authenticate("op", staff, "OPERADOR");
		authenticate("admin", staff, "ADMIN");

		getAs("op", "/api/v1/orders/" + theirs).andExpect(status().isOk());
		getAs("admin", "/api/v1/orders/" + theirs).andExpect(status().isOk());
	}

	@Test
	void aSoftDeletedOrderIsNotFoundForAnyRole() throws Exception {
		UUID deleted = seedOrder(clientA, "PENDING", true);
		authenticate("a", clientA, "CLIENTE");
		authenticate("op", staff, "OPERADOR");

		getAs("a", "/api/v1/orders/" + deleted).andExpect(status().isNotFound());
		getAs("op", "/api/v1/orders/" + deleted).andExpect(status().isNotFound());
	}

	@Test
	void anUnknownOrderIsNotFound() throws Exception {
		authenticate("op", staff, "OPERADOR");

		getAs("op", "/api/v1/orders/" + UUID.randomUUID()).andExpect(status().isNotFound());
	}

	@Test
	void aMalformedOrderIdIsABadRequest() throws Exception {
		authenticate("op", staff, "OPERADOR");

		getAs("op", "/api/v1/orders/not-a-uuid").andExpect(status().isBadRequest());
	}

}
