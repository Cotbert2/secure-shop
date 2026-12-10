package ec.edu.espe.order.client;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.web.client.RestClient;

/** The production client factory forwards the correlation id of the current request over a real socket. */
class HttpClientsRequestIdTests {

	private static String callWith(String mdcValue, AtomicReference<String> received) throws Exception {
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			received.set(exchange.getRequestHeaders().getFirst("X-Request-Id"));
			exchange.sendResponseHeaders(204, -1);
			exchange.close();
		});
		server.start();
		try {
			RestClient client = HttpClients.restClient("http://127.0.0.1:" + server.getAddress().getPort(),
					Duration.ofSeconds(1), Duration.ofSeconds(1));
			if (mdcValue != null) {
				MDC.put("requestId", mdcValue);
			}
			client.get().uri("/ping").retrieve().toBodilessEntity();
			return received.get();
		}
		finally {
			MDC.remove("requestId");
			server.stop(0);
		}
	}

	@Test
	void theRequestIdOfTheCurrentRequestIsSentOnTheWire() throws Exception {
		assertThat(callWith("req-from-mdc", new AtomicReference<>())).isEqualTo("req-from-mdc");
	}

	@Test
	void noHeaderIsSentWhenThereIsNoCurrentRequest() throws Exception {
		assertThat(callWith(null, new AtomicReference<>())).isNull();
	}

}
