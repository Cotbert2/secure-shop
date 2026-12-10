package ec.edu.espe.order.client;

/**
 * Raised when a dependency (users or products service) cannot be reached in time or answers with a server error.
 */
public class UpstreamUnavailableException extends RuntimeException {

	public UpstreamUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}

	public UpstreamUnavailableException(String message) {
		super(message);
	}

}
