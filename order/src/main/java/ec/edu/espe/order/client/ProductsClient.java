package ec.edu.espe.order.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Calls the internal API of the products service, authenticating with the {@code X-Service-Token} header.
 */
public class ProductsClient {

	private static final Logger log = LoggerFactory.getLogger(ProductsClient.class);

	static final String SERVICE_TOKEN_HEADER = "X-Service-Token";

	private final RestClient restClient;

	private final String serviceToken;

	public ProductsClient(RestClient restClient, String serviceToken) {
		this.restClient = restClient;
		this.serviceToken = serviceToken;
	}

	/**
	 * Looks the given products up. Unknown ids are absent from the result and soft-deleted products are reported
	 * with {@code active=false}.
	 */
	public List<ProductInfo> lookup(Collection<UUID> productIds) {
		String ids = productIds.stream().map(UUID::toString).collect(Collectors.joining(","));
		LookupResponse body;
		try {
			body = restClient.get()
					.uri(uri -> uri.path("/internal/v1/products").queryParam("ids", ids).build())
					.header(SERVICE_TOKEN_HEADER, serviceToken)
					.exchange((request, response) -> {
						HttpStatusCode status = response.getStatusCode();
						if (!status.is2xxSuccessful()) {
							log.warn("Products lookup answered {}", status.value());
							throw new UpstreamUnavailableException("Products service answered " + status.value());
						}
						return response.bodyTo(LookupResponse.class);
					});
		}
		catch (UpstreamUnavailableException ex) {
			throw ex;
		}
		catch (RestClientException ex) {
			throw new UpstreamUnavailableException("Products service is unreachable", ex);
		}
		if (body == null || body.items() == null) {
			throw new UpstreamUnavailableException("Products service returned an unreadable answer");
		}
		for (ProductInfo item : body.items()) {
			if (item.productId() == null || item.sku() == null || item.name() == null || item.unitPrice() == null
					|| item.unitPrice().stripTrailingZeros().scale() > 2) {
				throw new UpstreamUnavailableException("Products service returned an invalid product");
			}
		}
		return body.items();
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record LookupResponse(List<ProductInfo> items) {
	}

}
