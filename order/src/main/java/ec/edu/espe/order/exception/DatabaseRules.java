package ec.edu.espe.order.exception;

import java.sql.SQLException;
import java.util.Optional;
import org.springframework.http.HttpStatus;

/**
 * Recognises the failures raised by the database rules (foreign keys, triggers and CHECK constraints) and turns
 * them into client errors with generic messages. The SQL text and the database message never reach the client.
 */
public final class DatabaseRules {

	static final int ERR_NO_REFERENCED_ROW = 1452;

	static final int ERR_CHECK_VIOLATED = 3819;

	static final String SQLSTATE_RULE_SIGNAL = "45000";

	private DatabaseRules() {
	}

	/**
	 * Maps a database rule violation found anywhere in the cause chain. Returns empty when the failure is not a
	 * known rule violation. A rule signalled by a trigger is reported with {@code signalStatus}, because its meaning
	 * depends on the operation (for example a bad transition is a conflict, an inactive product is unprocessable).
	 */
	public static Optional<BussinessException> translate(Throwable failure, HttpStatus signalStatus) {
		SQLException sql = findSqlException(failure);
		if (sql == null) {
			return Optional.empty();
		}
		if (sql.getErrorCode() == ERR_NO_REFERENCED_ROW) {
			return Optional.of(new BussinessException(HttpStatus.UNPROCESSABLE_ENTITY,
					"Una referencia de la orden no es válida"));
		}
		if (sql.getErrorCode() == ERR_CHECK_VIOLATED) {
			return Optional.of(new BussinessException(HttpStatus.UNPROCESSABLE_ENTITY,
					"Los montos de la orden no son válidos"));
		}
		if (SQLSTATE_RULE_SIGNAL.equals(sql.getSQLState())) {
			return Optional.of(new BussinessException(signalStatus,
					"La operación no cumple las reglas de negocio de la orden"));
		}
		return Optional.empty();
	}

	private static SQLException findSqlException(Throwable failure) {
		Throwable cause = failure;
		for (int depth = 0; cause != null && depth < 16; depth++) {
			if (cause instanceof SQLException sql) {
				return sql;
			}
			cause = cause.getCause() == cause ? null : cause.getCause();
		}
		return null;
	}

}
