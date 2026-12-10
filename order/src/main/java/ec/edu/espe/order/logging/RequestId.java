package ec.edu.espe.order.logging;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * The correlation id of a request. The acceptance rule mirrors the users service middleware
 * ({@code ms-users-nestjs/src/common/middleware/request-id/request-id.middleware.ts}) so the whole system treats
 * incoming ids the same way. Anything else, including values with CR or LF (CWE-117), is replaced.
 */
public final class RequestId {

	public static final String HEADER = "X-Request-Id";

	public static final String MDC_KEY = "requestId";

	private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

	private RequestId() {
	}

	/** Returns the incoming value when it is acceptable, a fresh UUID otherwise. */
	public static String resolve(String incoming) {
		return incoming != null && VALID.matcher(incoming).matches() ? incoming : UUID.randomUUID().toString();
	}

}
