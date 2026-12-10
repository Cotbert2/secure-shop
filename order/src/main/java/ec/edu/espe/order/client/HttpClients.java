package ec.edu.espe.order.client;

import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Builds the outbound {@link RestClient} instances. Every client has explicit connect and read timeouts and forwards
 * the correlation id of the current request.
 */
public final class HttpClients {

	private HttpClients() {
	}

	public static RestClient restClient(String baseUrl, Duration connectTimeout, Duration readTimeout) {
		HttpClient httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
		JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
		requestFactory.setReadTimeout(readTimeout);
		return RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory)
				.requestInterceptor(new RequestIdInterceptor()).build();
	}

}
