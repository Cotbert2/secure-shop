package ec.edu.espe.order.client;

import ec.edu.espe.order.logging.RequestId;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;

/** Forwards the correlation id of the current request on every outbound call. */
public class RequestIdInterceptor implements ClientHttpRequestInterceptor {

	@Override
	public ClientHttpResponse intercept(HttpRequest request, byte[] body, ClientHttpRequestExecution execution)
			throws IOException {
		String requestId = MDC.get(RequestId.MDC_KEY);
		if (requestId != null) {
			request.getHeaders().set(RequestId.HEADER, requestId);
		}
		return execution.execute(request, body);
	}

}
