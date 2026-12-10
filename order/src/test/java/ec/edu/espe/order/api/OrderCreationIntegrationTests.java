package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class OrderCreationIntegrationTests extends AbstractOrderApiTests {

	private final UUID clientId = UUID.randomUUID();

	private ResultActions createOrder(String body) throws Exception {
		return mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer client-token")
				.contentType(MediaType.APPLICATION_JSON).content(body));
	}

	@Test
	void aFullCreationPersistsTheOrderItsItemsAndTheReferenceRows() throws Exception {
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		ProductStub keyboard = ProductStub.of("SKU-2", "30.00");
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, true, "CLIENTE");
		expectProductLookup(mouse, keyboard);
		expectReservationOk();

		String response = createOrder(orderBody(mouse.id(), 2, keyboard.id(), 1))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.userId").value(clientId.toString()))
				.andExpect(jsonPath("$.status").value("PENDING"))
				.andExpect(jsonPath("$.total").value(55.00))
				.andReturn().getResponse().getContentAsString();

		UUID orderId = UUID.fromString(tools.jackson.databind.json.JsonMapper.builder().build()
				.readTree(response).get("id").asString());
		Map<String, Object> order = jdbc.queryForMap("SELECT user_id, order_status, total FROM orders WHERE id = ?",
				orderId.toString());
		assertThat(order).containsEntry("user_id", clientId.toString()).containsEntry("order_status", "PENDING");
		assertThat(money(order.get("total").toString())).isEqualByComparingTo("55.00");
		assertThat(count("SELECT COUNT(*) FROM order_items WHERE order_id = ?", orderId.toString())).isEqualTo(2);
		assertThat(jdbc.queryForMap("SELECT active, is_client FROM ref_users WHERE user_id = ?", clientId.toString()))
				.containsEntry("active", true).containsEntry("is_client", true);
		assertThat(jdbc.queryForList("SELECT sku FROM ref_products ORDER BY sku", String.class))
				.containsExactly("SKU-1", "SKU-2");
		assertThat(lastReservation().orderId()).isEqualTo(orderId);
		assertThat(lastReservation().quantities()).containsEntry(mouse.id(), 2).containsEntry(keyboard.id(), 1);
	}

	@Test
	void aUserThatTheUsersServiceReportsInactiveIsRejectedBeforeAnyReservation() throws Exception {
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, false, "CLIENTE");

		createOrder(orderBody(UUID.randomUUID(), 1)).andExpect(status().isForbidden());

		assertThat(reservations).isEmpty();
		assertThat(count("SELECT COUNT(*) FROM orders")).isZero();
		assertThat(count("SELECT COUNT(*) FROM ref_users")).isZero();
	}

	@Test
	void aUsersAnswerForADifferentUserIs503AndWritesNothing() throws Exception {
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookupAnsweringFor(clientId, UUID.randomUUID());

		createOrder(orderBody(UUID.randomUUID(), 1)).andExpect(status().isServiceUnavailable());

		assertThat(reservations).isEmpty();
		assertThat(count("SELECT COUNT(*) FROM orders")).isZero();
		assertThat(count("SELECT COUNT(*) FROM order_items")).isZero();
		assertThat(count("SELECT COUNT(*) FROM ref_users")).isZero();
	}

	@Test
	void aUserUnknownToTheUsersServiceIsRejectedBeforeAnyReservation() throws Exception {
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookupStatus(clientId, HttpStatus.NOT_FOUND);

		createOrder(orderBody(UUID.randomUUID(), 1)).andExpect(status().isForbidden());

		assertThat(reservations).isEmpty();
	}

	@Test
	void aUserWithoutTheClientRoleInTheUsersDatabaseIsRejected() throws Exception {
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, true, "OPERADOR");

		createOrder(orderBody(UUID.randomUUID(), 1)).andExpect(status().isForbidden());

		assertThat(reservations).isEmpty();
	}

	@Test
	void aFailingUsersLookupIsReportedAs503() throws Exception {
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookupStatus(clientId, HttpStatus.UNAUTHORIZED);

		createOrder(orderBody(UUID.randomUUID(), 1)).andExpect(status().isServiceUnavailable());

		assertThat(reservations).isEmpty();
	}

	@Test
	void aCheckConstraintViolationIsAClean422AndTheReservationIsCompensated() throws Exception {
		ProductStub broken = ProductStub.of("SKU-9", "-5.00");
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, true, "CLIENTE");
		expectProductLookup(broken);
		expectReservationOk();
		expectReservationOk();

		createOrder(orderBody(broken.id(), 1))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.status").value(422))
				.andExpect(jsonPath("$.message").value(not(containsString("SQL"))))
				.andExpect(jsonPath("$.message").value(not(containsString("constraint"))));

		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(1).orderId()).isEqualTo(reservations.get(0).orderId());
		assertThat(reservations.get(1).quantities()).isEmpty();
		assertThat(count("SELECT COUNT(*) FROM orders")).isZero();
		assertThat(count("SELECT COUNT(*) FROM ref_users")).isZero();
	}

	@Test
	void aRuleSignalledByTheDatabaseIsAClean422AndTheReservationIsCompensated() throws Exception {
		ProductStub blankSku = ProductStub.of(" ", "10.00");
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, true, "CLIENTE");
		expectProductLookup(blankSku);
		expectReservationOk();
		expectReservationOk();

		createOrder(orderBody(blankSku.id(), 1))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.message").value(not(containsString("p_sku"))));

		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(1).quantities()).isEmpty();
		assertThat(count("SELECT COUNT(*) FROM orders")).isZero();
	}

	@Test
	void anAmbiguousReservationFailureIsStillReleased() throws Exception {
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		authenticate("client-token", clientId, "CLIENTE");
		expectUserLookup(clientId, true, "CLIENTE");
		expectProductLookup(mouse);
		expectReservation(withStatus(HttpStatus.BAD_GATEWAY));
		expectReservationOk();

		createOrder(orderBody(mouse.id(), 1)).andExpect(status().isServiceUnavailable());

		assertThat(lastReservation().quantities()).isEmpty();
		assertThat(List.copyOf(reservations)).hasSize(2);
	}

}
