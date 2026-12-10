package ec.edu.espe.order.exception;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * The stock cannot cover the requested quantities.
 */
public class InsufficientStockException extends ProductIssueException {

	public InsufficientStockException(List<UUID> productIds) {
		super(HttpStatus.CONFLICT, "INSUFFICIENT_STOCK", "Stock insuficiente para uno o más productos", productIds);
	}

}
