package ec.edu.espe.order.logging;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Audit events, one log line each, written by the dedicated {@code audit} logger. A line is
 * {@code event=... outcome=... actor=... order=... key=value ...}; the request id is printed by the log pattern from
 * the MDC. Only identifiers, enum names, counts and fixed reasons are logged: never tokens, headers, passwords or
 * request bodies. Every value is sanitized so a caller cannot forge extra lines (CWE-117).
 */
public final class AuditLog {

	private static final Logger AUDIT = LoggerFactory.getLogger("audit");

	private AuditLog() {
	}

	public static void orderCreated(UUID actor, UUID orderId, int items) {
		write("ORDER_CREATED", "SUCCESS", actor, orderId, "items", items);
	}

	public static void orderEdited(UUID actor, UUID orderId, int added, int changed, int removed,
			boolean observationsChanged) {
		write("ORDER_EDITED", "SUCCESS", actor, orderId, "added", added, "changed", changed, "removed", removed,
				"observations", observationsChanged ? "changed" : "unchanged");
	}

	public static void statusChanged(UUID actor, UUID orderId, Object from, Object to) {
		write("ORDER_STATUS_CHANGED", "SUCCESS", actor, orderId, "from", from, "to", to);
	}

	public static void statusChangeDenied(UUID actor, UUID orderId, String reason) {
		write("ORDER_STATUS_CHANGED", "DENIED", actor, orderId, "reason", reason);
	}

	public static void orderDeleted(UUID actor, UUID orderId) {
		write("ORDER_DELETED", "SUCCESS", actor, orderId);
	}

	/** The caller asked for an order that is not theirs; the response is a 404 so the order is not revealed. */
	public static void orderAccessDenied(UUID actor, UUID orderId) {
		write("ORDER_ACCESS", "DENIED", actor, orderId, "reason", "NOT_OWNER");
	}

	/** The caller is authenticated but their role does not allow the endpoint (403). */
	public static void accessDenied(UUID actor, String method, String path) {
		write("ACCESS_DENIED", "DENIED", actor, null, "method", method, "path", path);
	}

	/** No valid credentials were presented (401). */
	public static void authenticationRequired(String method, String path) {
		write("AUTHENTICATION_REQUIRED", "DENIED", null, null, "method", method, "path", path);
	}

	private static void write(String event, String outcome, UUID actor, UUID orderId, Object... details) {
		StringBuilder line = new StringBuilder("event=").append(event).append(" outcome=").append(outcome)
				.append(" actor=").append(value(actor)).append(" order=").append(value(orderId));
		for (int i = 0; i < details.length; i += 2) {
			line.append(' ').append(details[i]).append('=').append(value(details[i + 1]));
		}
		AUDIT.info(line.toString());
	}

	private static String value(Object raw) {
		if (raw == null) {
			return "-";
		}
		String text = raw.toString();
		StringBuilder safe = new StringBuilder(Math.min(text.length(), 200));
		for (int i = 0; i < text.length() && i < 200; i++) {
			char c = text.charAt(i);
			boolean allowed = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-'
					|| c == '_' || c == '.' || c == '/' || c == ':';
			safe.append(allowed ? c : '_');
		}
		return safe.toString();
	}

}
