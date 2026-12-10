package ec.edu.espe.order.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import ec.edu.espe.order.exception.InsufficientStockException;
import ec.edu.espe.order.exception.ProductIssueException;
import ec.edu.espe.order.exception.ProductUnavailableException;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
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
		Set<UUID> requested = Set.copyOf(productIds);
		Set<UUID> seen = new HashSet<>();
		for (ProductInfo item : body.items()) {
			// Every item must be one that was asked for, and each product may appear only once.
			if (item.productId() == null || !requested.contains(item.productId()) || !seen.add(item.productId())) {
				throw new UpstreamUnavailableException("Products service returned an unexpected product");
			}
			if (item.productId() == null || item.sku() == null || item.name() == null || item.unitPrice() == null
					|| item.unitPrice().signum() < 0 || item.unitPrice().stripTrailingZeros().scale() > 2) {
				throw new UpstreamUnavailableException("Products service returned an invalid product");
			}
		}
		return body.items();
	}

	/**
	 * Sets the stock reservation of the order to exactly these quantities (contract 4.2). The call is idempotent.
	 */
	public void reserve(UUID orderId, List<ReservationLine> lines) {
		try {
			restClient.put()
					.uri("/internal/v1/stock/reservations/{orderId}", orderId)
					.header(SERVICE_TOKEN_HEADER, serviceToken)
					.contentType(MediaType.APPLICATION_JSON)
					.body(new ReservationRequest(lines))
					.exchange((request, response) -> {
						int status = response.getStatusCode().value();
						if (response.getStatusCode().is2xxSuccessful()) {
							return null;
						}
						if (status == 409) {
							throw new InsufficientStockException(productIdsOf(response));
						}
						if (status == 422) {
							throw new ProductUnavailableException(productIdsOf(response));
						}
						log.warn("Stock reservation answered {}", status);
						throw new UpstreamUnavailableException("Products service answered " + status);
					});
		}
		catch (UpstreamUnavailableException | ProductIssueException ex) {
			throw ex;
		}
		catch (RestClientException ex) {
			throw new UpstreamUnavailableException("Products service is unreachable", ex);
		}
	}

	/**
	 * Releases everything the order holds: a reservation with an empty list of items.
	 */
	public void release(UUID orderId) {
		reserve(orderId, List.of());
	}

	private static List<UUID> productIdsOf(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) {
		try {
			IssueResponse body = response.bodyTo(IssueResponse.class);
			return body == null || body.productIds() == null ? List.of() : body.productIds();
		}
		catch (RuntimeException ex) {
			return List.of();
		}
	}

	private record ReservationRequest(List<ReservationLine> items) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record IssueResponse(List<UUID> productIds) {
	}

	@JsonIgnoreProperties(ignoreUnknown = true)
	private record LookupResponse(List<ProductInfo> items) {
	}

}
