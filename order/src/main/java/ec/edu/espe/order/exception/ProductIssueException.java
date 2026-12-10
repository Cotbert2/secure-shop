package ec.edu.espe.order.exception;

import java.util.List;
import java.util.UUID;
import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * A business failure tied to specific products, reported to the client with a machine-readable code.
 */
@Getter
public abstract class ProductIssueException extends BussinessException {

	private final String code;

	private final List<UUID> productIds;

	protected ProductIssueException(HttpStatus status, String code, String message, List<UUID> productIds) {
		super(status, message);
		this.code = code;
		this.productIds = List.copyOf(productIds);
	}

}
