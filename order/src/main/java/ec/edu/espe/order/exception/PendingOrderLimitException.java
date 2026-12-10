package ec.edu.espe.order.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * The client already holds the maximum number of PENDING orders.
 */
@Getter
public class PendingOrderLimitException extends BussinessException {

	public static final String CODE = "PENDING_ORDER_LIMIT";

	private final String code = CODE;

	public PendingOrderLimitException(int limit) {
		super(HttpStatus.CONFLICT, "Ya tiene el máximo de " + limit
				+ " órdenes pendientes; complete o cancele alguna antes de crear otra");
	}

}
