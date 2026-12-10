package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import ec.edu.espe.order.TestcontainersConfiguration;
import ec.edu.espe.order.support.ServiceStubs;
import ec.edu.espe.order.support.UsersServiceStub;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base class of the API integration tests: the full application against the MySQL container, with users and
 * products replaced by mock servers. Every subclass shares one application context (and one container).
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, ServiceStubs.class})
public abstract class AbstractOrderApiTests {

	protected record ProductStub(UUID id, String sku, String name, String price, boolean active) {

		static ProductStub of(String sku, String price) {
			return new ProductStub(UUID.randomUUID(), sku, "Product " + sku, price, true);
		}

		ProductStub inactive() {
			return new ProductStub(id, sku, name, price, false);
		}

	}

	/** A stock reservation request received by the products mock. */
	protected record Reservation(UUID orderId, Map<UUID, Integer> quantities) {
	}

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	protected MockMvc mockMvc;

	@Autowired
	protected JdbcTemplate jdbc;

	@Autowired
	@Qualifier("usersMock")
	protected MockRestServiceServer usersMock;

	@Autowired
	@Qualifier("productsMock")
	protected MockRestServiceServer productsMock;

	protected final List<Reservation> reservations = new ArrayList<>();

	@BeforeEach
	void resetMocks() {
		usersMock.reset();
		productsMock.reset();
		reservations.clear();
	}

	@AfterEach
	void verifyMocksAndCleanDatabase() {
		try {
			usersMock.verify();
			productsMock.verify();
		}
		finally {
			jdbc.update("DELETE FROM order_status_history");
			jdbc.update("DELETE FROM order_items");
			jdbc.update("DELETE FROM orders");
			jdbc.update("DELETE FROM ref_products");
			jdbc.update("DELETE FROM ref_users");
		}
	}

	// ---- users mock ----

	/** The next request carrying this bearer token is authenticated as the given user. */
	protected void authenticate(String token, UUID userId, String... roles) {
		UsersServiceStub.expectUser(usersMock, token, userId, roles);
	}

	/** The next internal lookup of this user answers with the given state. */
	protected void expectUserLookup(UUID userId, boolean active, String... roles) {
		String rolesJson = Arrays.stream(roles).map(r -> "\"" + r + "\"").collect(Collectors.joining(",", "[", "]"));
		usersMock.expect(requestTo(ServiceStubs.USERS_URL + "/internal/v1/users/" + userId))
				.andExpect(header("X-Service-Token", ServiceStubs.USERS_SERVICE_TOKEN))
				.andRespond(withSuccess("{\"userId\":\"%s\",\"active\":%s,\"roles\":%s}"
						.formatted(userId, active, rolesJson), MediaType.APPLICATION_JSON));
	}

	/** The lookup of {@code requested} is answered with the record of another user. */
	protected void expectUserLookupAnsweringFor(UUID requested, UUID answered) {
		usersMock.expect(requestTo(ServiceStubs.USERS_URL + "/internal/v1/users/" + requested))
				.andRespond(withSuccess("{\"userId\":\"%s\",\"active\":true,\"roles\":[\"CLIENTE\"]}"
						.formatted(answered), MediaType.APPLICATION_JSON));
	}

	protected void expectUserLookupStatus(UUID userId, HttpStatus status) {
		usersMock.expect(requestTo(ServiceStubs.USERS_URL + "/internal/v1/users/" + userId))
				.andRespond(withStatus(status));
	}

	// ---- products mock ----

	protected void expectProductLookup(ProductStub... products) {
		String items = Arrays.stream(products).map(p -> ("{\"productId\":\"%s\",\"sku\":\"%s\",\"name\":\"%s\","
				+ "\"unitPrice\":\"%s\",\"stock\":100,\"active\":%s}")
				.formatted(p.id(), p.sku(), p.name(), p.price(), p.active())).collect(Collectors.joining(","));
		productsMock.expect(requestTo(startsWith(ServiceStubs.PRODUCTS_URL + "/internal/v1/products?ids=")))
				.andExpect(header("X-Service-Token", ServiceStubs.PRODUCTS_SERVICE_TOKEN))
				.andRespond(withSuccess("{\"items\":[" + items + "]}", MediaType.APPLICATION_JSON));
	}

	/** The next stock reservation request is recorded and answered with 200. */
	protected void expectReservationOk() {
		expectReservation(withSuccess("{\"items\":[]}", MediaType.APPLICATION_JSON));
	}

	protected void expectReservation(ResponseCreator response) {
		productsMock.expect(requestTo(startsWith(ServiceStubs.PRODUCTS_URL + "/internal/v1/stock/reservations/")))
				.andExpect(method(HttpMethod.PUT))
				.andExpect(header("X-Service-Token", ServiceStubs.PRODUCTS_SERVICE_TOKEN))
				.andExpect(request -> reservations.add(parseReservation((MockClientHttpRequest) request)))
				.andRespond(response);
	}

	private static Reservation parseReservation(MockClientHttpRequest request) {
		String path = request.getURI().getPath();
		UUID orderId = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
		JsonNode body = JSON.readTree(request.getBodyAsString());
		Map<UUID, Integer> quantities = new LinkedHashMap<>();
		body.get("items").forEach(item -> quantities.put(UUID.fromString(item.get("productId").asString()),
				item.get("quantity").asInt()));
		return new Reservation(orderId, quantities);
	}

	protected Reservation lastReservation() {
		assertThat(reservations).isNotEmpty();
		return reservations.get(reservations.size() - 1);
	}

	// ---- request bodies ----

	protected static String orderBody(Object... productIdsAndQuantities) {
		StringBuilder items = new StringBuilder();
		for (int i = 0; i < productIdsAndQuantities.length; i += 2) {
			if (i > 0) {
				items.append(',');
			}
			items.append("{\"productId\":\"%s\",\"quantity\":%s}".formatted(productIdsAndQuantities[i],
					productIdsAndQuantities[i + 1]));
		}
		return "{\"items\":[" + items + "]}";
	}

	protected static BigDecimal money(String value) {
		return new BigDecimal(value);
	}

	// ---- database helpers ----

	protected long count(String sql, Object... args) {
		Long value = jdbc.queryForObject(sql, Long.class, args);
		return value == null ? 0 : value;
	}

	/** Inserts an order with one item for the user (registering the user and product references as needed). */
	protected UUID seedOrder(UUID userId, String status) {
		return seedOrder(userId, status, false);
	}

	protected UUID seedOrder(UUID userId, String status, boolean deleted) {
		UUID orderId = UUID.randomUUID();
		UUID productId = UUID.randomUUID();
		jdbc.update("INSERT INTO ref_users (user_id, active, is_client) VALUES (?, TRUE, TRUE) "
				+ "ON DUPLICATE KEY UPDATE active = TRUE", userId.toString());
		jdbc.update("INSERT INTO ref_products (product_id, sku, active) VALUES (?, 'SKU-SEED', TRUE)",
				productId.toString());
		jdbc.update("INSERT INTO orders (id, user_id, order_status, total, version, created_at, updated_at, "
				+ "deleted_at) VALUES (?, ?, ?, 20.00, 0, NOW(6), NOW(6), " + (deleted ? "NOW(6)" : "NULL") + ")",
				orderId.toString(), userId.toString(), status);
		jdbc.update("INSERT INTO order_items (id, order_id, product_id, product_name, product_sku, unit_price, "
				+ "quantity, subtotal) VALUES (?, ?, ?, 'Seed', 'SKU-SEED', 10.00, 2, 20.00)",
				UUID.randomUUID().toString(), orderId.toString(), productId.toString());
		return orderId;
	}

	/** Inserts an order without items for the user, registering the user reference as needed. */
	protected UUID seedOrderHeader(UUID userId, String status) {
		UUID orderId = UUID.randomUUID();
		jdbc.update("INSERT INTO ref_users (user_id, active, is_client) VALUES (?, TRUE, TRUE) "
				+ "ON DUPLICATE KEY UPDATE active = TRUE", userId.toString());
		jdbc.update("INSERT INTO orders (id, user_id, order_status, total, version, created_at, updated_at) "
				+ "VALUES (?, ?, ?, 0.00, 0, NOW(6), NOW(6))", orderId.toString(), userId.toString(), status);
		return orderId;
	}

	/** Adds a line for the product (registering its reference as needed) and returns the item id. */
	protected UUID seedLine(UUID orderId, ProductStub product, int quantity) {
		UUID itemId = UUID.randomUUID();
		BigDecimal subtotal = money(product.price()).multiply(BigDecimal.valueOf(quantity));
		jdbc.update("INSERT INTO ref_products (product_id, sku, active) VALUES (?, ?, TRUE) "
				+ "ON DUPLICATE KEY UPDATE sku = VALUES(sku)", product.id().toString(), product.sku());
		jdbc.update("INSERT INTO order_items (id, order_id, product_id, product_name, product_sku, unit_price, "
				+ "quantity, subtotal) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", itemId.toString(), orderId.toString(),
				product.id().toString(), product.name(), product.sku(), money(product.price()), quantity, subtotal);
		jdbc.update("UPDATE orders SET total = total + ? WHERE id = ?", subtotal, orderId.toString());
		return itemId;
	}

	protected Map<UUID, Integer> quantitiesOf(UUID orderId) {
		Map<UUID, Integer> held = new LinkedHashMap<>();
		jdbc.queryForList("SELECT product_id, quantity FROM order_items WHERE order_id = ? ORDER BY product_sku",
				orderId.toString()).forEach(row -> held.put(UUID.fromString(row.get("product_id").toString()),
						((Number) row.get("quantity")).intValue()));
		return held;
	}

	protected BigDecimal totalOf(UUID orderId) {
		return jdbc.queryForObject("SELECT total FROM orders WHERE id = ?", BigDecimal.class, orderId.toString());
	}

}
