package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

class OrderEditIntegrationTests extends AbstractOrderApiTests {

	private final UUID client = UUID.randomUUID();

	private final ProductStub mouse = ProductStub.of("SKU-A", "10.00");
	private final ProductStub keyboard = ProductStub.of("SKU-B", "30.00");
	private final ProductStub monitor = ProductStub.of("SKU-C", "7.50");

	private ResultActions call(String token, HttpMethod method, String url, String body) throws Exception {
		var builder = request(method, url).header("Authorization", "Bearer " + token);
		if (body != null) {
			builder.contentType(MediaType.APPLICATION_JSON).content(body);
		}
		return mockMvc.perform(builder);
	}

	private ResultActions asClient(HttpMethod method, String url, String body) throws Exception {
		return call("client", method, url, body);
	}

	private UUID orderWithMouse(String status, int quantity) {
		UUID orderId = seedOrderHeader(client, status);
		seedLine(orderId, mouse, quantity);
		return orderId;
	}

	/** The order still has its single mouse line, its seeded total and its initial version. */
	private void assertOrderUntouched(UUID orderId, int mouseQuantity) {
		assertThat(quantitiesOf(orderId)).hasSize(1).containsEntry(mouse.id(), mouseQuantity);
		assertThat(totalOf(orderId)).isEqualByComparingTo(
				money(mouse.price()).multiply(java.math.BigDecimal.valueOf(mouseQuantity)));
		assertThat(jdbc.queryForObject("SELECT version FROM orders WHERE id = ?", Integer.class,
				orderId.toString())).isZero();
	}

	private String itemId(UUID orderId, ProductStub product) {
		return jdbc.queryForObject("SELECT id FROM order_items WHERE order_id = ? AND product_id = ?", String.class,
				orderId.toString(), product.id().toString());
	}

	// ---- quantity changes ----

	@Test
	void increasingAQuantitySendsTheFullDesiredQuantitiesAndRecomputesTheTotals() throws Exception {
		UUID orderId = seedOrderHeader(client, "PENDING");
		seedLine(orderId, mouse, 2);
		seedLine(orderId, keyboard, 1);
		authenticate("client", client, "CLIENTE");
		expectReservationOk();

		asClient(HttpMethod.PATCH, "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse),
				"{\"quantity\":5}")
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.total").value(80.00))
				.andExpect(jsonPath("$.version").value(1));

		assertThat(lastReservation().orderId()).isEqualTo(orderId);
		assertThat(lastReservation().quantities()).containsEntry(mouse.id(), 5).containsEntry(keyboard.id(), 1)
				.hasSize(2);
		assertThat(quantitiesOf(orderId)).containsEntry(mouse.id(), 5);
		assertThat(totalOf(orderId)).isEqualByComparingTo("80.00");
		assertThat(jdbc.queryForObject("SELECT subtotal FROM order_items WHERE product_id = ?", java.math.BigDecimal.class,
				mouse.id().toString())).isEqualByComparingTo("50.00");
	}

	@Test
	void aQuantityBeyondTheStockIs409AndNothingChanges() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		authenticate("client", client, "CLIENTE");
		expectReservation(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
				.body("{\"code\":\"INSUFFICIENT_STOCK\",\"productIds\":[\"" + mouse.id() + "\"]}"));

		asClient(HttpMethod.PATCH, "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse),
				"{\"quantity\":100}")
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"))
				.andExpect(jsonPath("$.productIds[0]").value(mouse.id().toString()));

		assertThat(quantitiesOf(orderId)).containsEntry(mouse.id(), 2);
		assertThat(totalOf(orderId)).isEqualByComparingTo("20.00");
		// The products service applied nothing, so there is nothing to restore.
		assertThat(reservations).hasSize(1);
	}

	@Test
	void anUnknownItemIs404WithoutRemoteCalls() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		authenticate("client", client, "CLIENTE");
		authenticate("client", client, "CLIENTE");

		asClient(HttpMethod.PATCH, "/api/v1/orders/" + orderId + "/items/" + UUID.randomUUID(), "{\"quantity\":3}")
				.andExpect(status().isNotFound());
		asClient(HttpMethod.DELETE, "/api/v1/orders/" + orderId + "/items/" + UUID.randomUUID(), null)
				.andExpect(status().isNotFound());

		assertThat(reservations).isEmpty();
	}

	@Test
	void aNonPositiveOrHugeQuantityIsABadRequest() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		String url = "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse);
		authenticate("client", client, "CLIENTE");
		authenticate("client", client, "CLIENTE");
		authenticate("client", client, "CLIENTE");

		asClient(HttpMethod.PATCH, url, "{\"quantity\":0}").andExpect(status().isBadRequest());
		asClient(HttpMethod.PATCH, url, "{\"quantity\":101}").andExpect(status().isBadRequest());
		asClient(HttpMethod.PATCH, url, "{\"quantity\":2,\"unitPrice\":\"0.01\"}").andExpect(status().isBadRequest());

		assertThat(reservations).isEmpty();
		assertOrderUntouched(orderId, 2);
	}

	// ---- add and remove items ----

	@Test
	void addingAProductPricesItFromTheLookupRegistersItsReferenceAndKeepsExistingPrices() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		authenticate("client", client, "CLIENTE");
		expectProductLookup(monitor);
		expectReservationOk();

		asClient(HttpMethod.POST, "/api/v1/orders/" + orderId + "/items", orderBodyItem(monitor.id(), 4))
				.andExpect(status().isCreated())
				.andExpect(jsonPath("$.items", hasSize(2)))
				.andExpect(jsonPath("$.total").value(50.00));

		assertThat(lastReservation().quantities()).containsEntry(mouse.id(), 2).containsEntry(monitor.id(), 4);
		assertThat(jdbc.queryForObject("SELECT sku FROM ref_products WHERE product_id = ?", String.class,
				monitor.id().toString())).isEqualTo("SKU-C");
		assertThat(jdbc.queryForObject("SELECT unit_price FROM order_items WHERE product_id = ?",
				java.math.BigDecimal.class, mouse.id().toString())).isEqualByComparingTo("10.00");
		assertThat(totalOf(orderId)).isEqualByComparingTo("50.00");
	}

	@Test
	void addingAProductAlreadyInTheOrderIs409WithoutRemoteCalls() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		authenticate("client", client, "CLIENTE");

		asClient(HttpMethod.POST, "/api/v1/orders/" + orderId + "/items", orderBodyItem(mouse.id(), 1))
				.andExpect(status().isConflict());

		assertThat(reservations).isEmpty();
	}

	@Test
	void addingAnUnavailableProductIs422WithoutReserving() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		authenticate("client", client, "CLIENTE");
		expectProductLookup(monitor.inactive());

		asClient(HttpMethod.POST, "/api/v1/orders/" + orderId + "/items", orderBodyItem(monitor.id(), 1))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.code").value("PRODUCT_UNAVAILABLE"));

		assertThat(reservations).isEmpty();
	}

	@Test
	void removingAnItemShrinksTheReservationAndTheTotal() throws Exception {
		UUID orderId = seedOrderHeader(client, "PENDING");
		seedLine(orderId, mouse, 2);
		seedLine(orderId, keyboard, 1);
		authenticate("client", client, "CLIENTE");
		expectReservationOk();

		asClient(HttpMethod.DELETE, "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse), null)
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.items", hasSize(1)))
				.andExpect(jsonPath("$.total").value(30.00));

		assertThat(lastReservation().quantities()).containsOnlyKeys(keyboard.id());
		assertThat(quantitiesOf(orderId)).containsOnlyKeys(keyboard.id());
		assertThat(totalOf(orderId)).isEqualByComparingTo("30.00");
	}

	@Test
	void removingTheLastItemIs409AndNothingChanges() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		authenticate("client", client, "CLIENTE");

		asClient(HttpMethod.DELETE, "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse), null)
				.andExpect(status().isConflict());

		assertThat(quantitiesOf(orderId)).containsEntry(mouse.id(), 2);
		assertThat(reservations).isEmpty();
	}

	// ---- replace ----

	@Test
	void replacingTheItemsKeepsExistingPricesPricesNewProductsAndDropsTheOthers() throws Exception {
		UUID orderId = seedOrderHeader(client, "PENDING");
		seedLine(orderId, mouse, 2);
		seedLine(orderId, keyboard, 1);
		authenticate("client", client, "CLIENTE");
		expectProductLookup(monitor);
		expectReservationOk();

		asClient(HttpMethod.PUT, "/api/v1/orders/" + orderId,
				"{\"observations\":\"updated\",\"items\":[{\"productId\":\"%s\",\"quantity\":4},{\"productId\":\"%s\",\"quantity\":2}]}"
						.formatted(mouse.id(), monitor.id()))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.observations").value("updated"))
				.andExpect(jsonPath("$.items", hasSize(2)))
				.andExpect(jsonPath("$.total").value(55.00));

		assertThat(lastReservation().quantities()).containsEntry(mouse.id(), 4).containsEntry(monitor.id(), 2)
				.hasSize(2);
		assertThat(quantitiesOf(orderId)).containsEntry(mouse.id(), 4).containsEntry(monitor.id(), 2).hasSize(2);
		assertThat(totalOf(orderId)).isEqualByComparingTo("55.00");
		assertThat(jdbc.queryForObject("SELECT observations FROM orders WHERE id = ?", String.class,
				orderId.toString())).isEqualTo("updated");
	}

	@Test
	void replacingWithDuplicatedOrEmptyItemsIsRejected() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		authenticate("client", client, "CLIENTE");
		authenticate("client", client, "CLIENTE");

		asClient(HttpMethod.PUT, "/api/v1/orders/" + orderId, orderBody(mouse.id(), 1, mouse.id(), 2))
				.andExpect(status().isConflict());
		asClient(HttpMethod.PUT, "/api/v1/orders/" + orderId, "{\"items\":[]}").andExpect(status().isBadRequest());

		assertThat(reservations).isEmpty();
		assertOrderUntouched(orderId, 2);
	}

	// ---- state and ownership ----

	@Test
	void everyEditOnAConfirmedOrderIs409WithoutRemoteCalls() throws Exception {
		UUID orderId = orderWithMouse("CONFIRMED", 2);
		String itemUrl = "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse);
		for (int i = 0; i < 4; i++) {
			authenticate("client", client, "CLIENTE");
		}

		asClient(HttpMethod.PUT, "/api/v1/orders/" + orderId, orderBody(mouse.id(), 3)).andExpect(status().isConflict());
		asClient(HttpMethod.POST, "/api/v1/orders/" + orderId + "/items", orderBodyItem(monitor.id(), 1))
				.andExpect(status().isConflict());
		asClient(HttpMethod.PATCH, itemUrl, "{\"quantity\":3}").andExpect(status().isConflict());
		asClient(HttpMethod.DELETE, itemUrl, null).andExpect(status().isConflict());

		assertThat(reservations).isEmpty();
		assertOrderUntouched(orderId, 2);
	}

	@Test
	void anotherClientGets404ForEveryEdit() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		UUID stranger = UUID.randomUUID();
		String itemUrl = "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse);
		for (int i = 0; i < 4; i++) {
			authenticate("stranger", stranger, "CLIENTE");
		}

		call("stranger", HttpMethod.PUT, "/api/v1/orders/" + orderId, orderBody(mouse.id(), 3))
				.andExpect(status().isNotFound());
		call("stranger", HttpMethod.POST, "/api/v1/orders/" + orderId + "/items", orderBodyItem(monitor.id(), 1))
				.andExpect(status().isNotFound());
		call("stranger", HttpMethod.PATCH, itemUrl, "{\"quantity\":3}").andExpect(status().isNotFound());
		call("stranger", HttpMethod.DELETE, itemUrl, null).andExpect(status().isNotFound());

		assertThat(reservations).isEmpty();
		assertOrderUntouched(orderId, 2);
	}

	@Test
	void operatorsAndAdminsCannotEditItems() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		String itemUrl = "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse);
		for (int i = 0; i < 4; i++) {
			authenticate("op", UUID.randomUUID(), "OPERADOR");
			authenticate("admin", UUID.randomUUID(), "ADMIN");
		}

		for (String token : new String[] { "op", "admin" }) {
			call(token, HttpMethod.PUT, "/api/v1/orders/" + orderId, orderBody(mouse.id(), 3))
					.andExpect(status().isForbidden());
			call(token, HttpMethod.POST, "/api/v1/orders/" + orderId + "/items", orderBodyItem(monitor.id(), 1))
					.andExpect(status().isForbidden());
			call(token, HttpMethod.PATCH, itemUrl, "{\"quantity\":3}").andExpect(status().isForbidden());
			call(token, HttpMethod.DELETE, itemUrl, null).andExpect(status().isForbidden());
		}

		assertThat(reservations).isEmpty();
		assertOrderUntouched(orderId, 2);
	}

	@Test
	void aSoftDeletedOrderCannotBeEdited() throws Exception {
		UUID orderId = seedOrder(client, "PENDING", true);
		authenticate("client", client, "CLIENTE");

		asClient(HttpMethod.PUT, "/api/v1/orders/" + orderId, orderBody(mouse.id(), 3))
				.andExpect(status().isNotFound());
	}

	// ---- compensation ----

	@Test
	void aDatabaseRejectionAfterTheReservationRestoresThePreviousQuantities() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		// A blank SKU passes the products answer validation; sp_register_product_ref rejects it (SIGNAL 45000)
		// after the stock was reserved.
		ProductStub broken = ProductStub.of(" ", "1.00");
		authenticate("client", client, "CLIENTE");
		expectProductLookup(broken);
		expectReservationOk();
		expectReservationOk();

		asClient(HttpMethod.POST, "/api/v1/orders/" + orderId + "/items", orderBodyItem(broken.id(), 1))
				.andExpect(status().isUnprocessableEntity())
				.andExpect(jsonPath("$.message").value(not(containsString("constraint"))));

		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(0).quantities()).containsEntry(mouse.id(), 2).containsEntry(broken.id(), 1);
		assertThat(reservations.get(1).quantities()).isEqualTo(Map.of(mouse.id(), 2));
		assertThat(quantitiesOf(orderId)).isEqualTo(Map.of(mouse.id(), 2));
		assertThat(totalOf(orderId)).isEqualByComparingTo("20.00");
		assertThat(count("SELECT COUNT(*) FROM ref_products WHERE product_id = ?", broken.id().toString())).isZero();
	}

	@Test
	void anAmbiguousReservationFailureIs503AndRestoresThePreviousQuantities() throws Exception {
		UUID orderId = orderWithMouse("PENDING", 2);
		authenticate("client", client, "CLIENTE");
		expectReservation(withStatus(HttpStatus.BAD_GATEWAY));
		expectReservation(withSuccess("{\"items\":[]}", MediaType.APPLICATION_JSON));

		asClient(HttpMethod.PATCH, "/api/v1/orders/" + orderId + "/items/" + itemId(orderId, mouse),
				"{\"quantity\":9}")
				.andExpect(status().isServiceUnavailable());

		assertThat(reservations).hasSize(2);
		assertThat(reservations.get(1).quantities()).isEqualTo(Map.of(mouse.id(), 2));
		assertThat(quantitiesOf(orderId)).isEqualTo(Map.of(mouse.id(), 2));
	}

	private static String orderBodyItem(UUID productId, int quantity) {
		return "{\"productId\":\"%s\",\"quantity\":%d}".formatted(productId, quantity);
	}

}
