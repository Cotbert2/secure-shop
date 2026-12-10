package ec.edu.espe.order.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.UncategorizedSQLException;

class DatabaseRulesTests {

	private static DataIntegrityViolationException wrap(SQLException sql) {
		return new DataIntegrityViolationException("could not execute statement [insert into secret_table]",
				new RuntimeException("hibernate", sql));
	}

	@Test
	void aMissingReferencedRowIsUnprocessable() {
		BussinessException ex = DatabaseRules.translate(
				wrap(new SQLException("Cannot add or update a child row", "23000", 1452)), HttpStatus.CONFLICT)
				.orElseThrow();

		assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
		assertThat(ex.getMessage()).doesNotContain("child row").doesNotContain("secret_table");
	}

	@Test
	void aCheckViolationIsUnprocessable() {
		BussinessException ex = DatabaseRules.translate(
				wrap(new SQLException("Check constraint 'chk_x' is violated", "HY000", 3819)), HttpStatus.CONFLICT)
				.orElseThrow();

		assertThat(ex.getStatus()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
		assertThat(ex.getMessage()).doesNotContain("chk_x");
	}

	@Test
	void aTriggerSignalUsesTheStatusOfTheOperation() {
		SQLException signal = new SQLException("Invalid status transition from PENDING to COMPLETED", "45000", 1644);

		assertThat(DatabaseRules.translate(new UncategorizedSQLException("task", "sql", signal), HttpStatus.CONFLICT)
				.orElseThrow()).satisfies(ex -> {
					assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT);
					assertThat(ex.getMessage()).doesNotContain("PENDING");
				});
		assertThat(DatabaseRules.translate(new UncategorizedSQLException("task", "sql", signal),
				HttpStatus.UNPROCESSABLE_ENTITY).orElseThrow().getStatus())
				.isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
	}

	@Test
	void anyOtherFailureIsNotARuleViolation() {
		assertThat(DatabaseRules.translate(wrap(new SQLException("Data too long", "22001", 1406)),
				HttpStatus.CONFLICT)).isEmpty();
		assertThat(DatabaseRules.translate(new IllegalStateException("boom"), HttpStatus.CONFLICT)).isEmpty();
	}

}
