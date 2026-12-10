package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import ec.edu.espe.order.TestcontainersConfiguration;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * A users or products service that answers slower than the configured read timeout produces a 503 within a bounded
 * time and leaves nothing behind. The real HTTP clients talk to local servers; only the timeouts are lowered.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DependencyTimeoutIntegrationTests {

	private static final long READ_TIMEOUT_MS = 300;

	/** Long enough that a missing timeout would be visible as a failed time bound. */
	private static final long STALL_MS = 4000;

	/** Generous for the two bounded calls of the worst case (a stalled reservation and its release). */
	private static final long BOUND_MS = 2500;

	private static final UUID CLIENT = UUID.randomUUID();
	private static final UUID PRODUCT = UUID.randomUUID();

	private static final HttpServer USERS = start();
	private static final HttpServer PRODUCTS = start();

	/** Requests whose path starts with this prefix stall; everything else answers at once. */
	private static volatile String stalledPrefix = "";

	private static final List<String> PRODUCTS_CALLS = new CopyOnWriteArrayList<>();

	static {
		USERS.createContext("/", exchange -> answer(exchange, usersBody(exchange.getRequestURI().getPath())));
		PRODUCTS.createContext("/", exchange -> {
			PRODUCTS_CALLS.add(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath());
			answer(exchange, productsBody(exchange.getRequestURI().getPath()));
		});
	}

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private JdbcTemplate jdbc;

	@DynamicPropertySource
	static void upstreams(DynamicPropertyRegistry registry) {
		registry.add("orders.clients.users.base-url", () -> "http://127.0.0.1:" + USERS.getAddress().getPort());
		registry.add("orders.clients.users.service-token", () -> "users-service-token-with-at-least-32-chars");
		registry.add("orders.clients.users.read-timeout", () -> Duration.ofMillis(READ_TIMEOUT_MS));
		registry.add("orders.clients.products.base-url", () -> "http://127.0.0.1:" + PRODUCTS.getAddress().getPort());
		registry.add("orders.clients.products.service-token", () -> "products-service-token-with-at-least-32-chars");
		registry.add("orders.clients.products.read-timeout", () -> Duration.ofMillis(READ_TIMEOUT_MS));
	}

	@BeforeEach
	void resetStalls() {
		stalledPrefix = "";
		PRODUCTS_CALLS.clear();
	}

	@AfterEach
	void cleanDatabase() {
		jdbc.update("DELETE FROM order_status_history");
		jdbc.update("DELETE FROM order_items");
		jdbc.update("DELETE FROM orders");
		jdbc.update("DELETE FROM ref_products");
		jdbc.update("DELETE FROM ref_users");
	}

	@AfterAll
	static void stopServers() {
		USERS.stop(0);
		PRODUCTS.stop(0);
	}

	@ParameterizedTest(name = "{0}")
	@CsvSource({
			"users authentication,/api/v1/auth/me",
			"users directory lookup,/internal/v1/users/",
			"products catalog lookup,/internal/v1/products",
			"products stock reservation,/internal/v1/stock/reservations/" })
	void aStalledDependencyIs503WithinTheBoundAndLeavesNoRows(String dependency, String stalledPath)
			throws Exception {
		stalledPrefix = stalledPath;
		long started = System.nanoTime();

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer slow-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"items\":[{\"productId\":\"" + PRODUCT + "\",\"quantity\":1}]}"))
				.andExpect(status().isServiceUnavailable());

		long elapsedMs = Duration.ofNanos(System.nanoTime() - started).toMillis();
		assertThat(elapsedMs).as("%s answered a stalled call after %d ms", dependency, elapsedMs)
				.isLessThan(BOUND_MS);
		assertThat(count("orders")).isZero();
		assertThat(count("order_items")).isZero();
		assertThat(count("order_status_history")).isZero();
		assertThat(count("ref_users")).isZero();
		assertThat(count("ref_products")).isZero();
	}

	@org.junit.jupiter.api.Test
	void aStalledReservationIsFollowedByAReleaseSoNoStockStaysHeld() throws Exception {
		stalledPrefix = "/internal/v1/stock/reservations/";

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer slow-token")
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"items\":[{\"productId\":\"" + PRODUCT + "\",\"quantity\":1}]}"))
				.andExpect(status().isServiceUnavailable());

		long reservationCalls = PRODUCTS_CALLS.stream()
				.filter(call -> call.startsWith("PUT /internal/v1/stock/reservations/")).count();
		assertThat(reservationCalls).as("the reservation and the compensating release").isEqualTo(2);
	}

	private long count(String table) {
		Long value = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
		return value == null ? 0 : value;
	}

	private static HttpServer start() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			server.setExecutor(Executors.newCachedThreadPool());
			server.start();
			return server;
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

	private static void answer(HttpExchange exchange, String body) throws IOException {
		if (exchange.getRequestURI().getPath().startsWith(stalledPrefix) && !stalledPrefix.isEmpty()) {
			try {
				Thread.sleep(STALL_MS);
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		}
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		try {
			exchange.sendResponseHeaders(200, bytes.length);
			exchange.getResponseBody().write(bytes);
		}
		catch (IOException clientGaveUp) {
			// The caller timed out and closed the connection; nothing to deliver.
		}
		finally {
			exchange.close();
		}
	}

	private static String usersBody(String path) {
		return path.startsWith("/internal/v1/users/")
				? "{\"userId\":\"%s\",\"active\":true,\"roles\":[\"CLIENTE\"]}".formatted(CLIENT)
				: "{\"userId\":\"%s\",\"username\":\"jdoe\",\"roles\":[\"CLIENTE\"]}".formatted(CLIENT);
	}

	private static String productsBody(String path) {
		return path.startsWith("/internal/v1/products")
				? ("{\"items\":[{\"productId\":\"%s\",\"sku\":\"SKU-1\",\"name\":\"Mouse\",\"unitPrice\":\"12.50\","
						+ "\"stock\":100,\"active\":true}]}").formatted(PRODUCT)
				: "{\"items\":[]}";
	}

}
