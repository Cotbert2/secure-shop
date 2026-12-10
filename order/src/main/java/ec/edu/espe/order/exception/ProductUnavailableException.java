package ec.edu.espe.order.exception;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * One or more products are unknown or inactive.
 */
public class ProductUnavailableException extends ProductIssueException {

	public ProductUnavailableException(List<UUID> productIds) {
		super(HttpStatus.UNPROCESSABLE_ENTITY, "PRODUCT_UNAVAILABLE",
				"Uno o más productos no están disponibles", productIds);
	}

}
