package ec.edu.espe.order.exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.edu.espe.order.controller.OrderController;
import ec.edu.espe.order.security.AuthenticatedUser;
import ec.edu.espe.order.security.SecurityConfig;
import ec.edu.espe.order.service.OrderService;
import ec.edu.espe.order.support.UsersServiceStub;
import jakarta.validation.ConstraintViolationException;
import java.sql.SQLException;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.TransactionSystemException;

@WebMvcTest(controllers = OrderController.class)
@Import({SecurityConfig.class, UsersServiceStub.class})
class GenericErrorMessagesTests {

	private static final String[] FORBIDDEN_FRAGMENTS = { "SQL", "sql", "jdbc", "Exception", "exception", "constraint",
			"secret", "mysql", "\tat ", "ec.edu", "org.springframework", "hibernate" };

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private MockRestServiceServer usersServer;

	@MockitoBean
	private OrderService orderService;

	private final UUID orderId = UUID.randomUUID();

	@BeforeEach
	void authenticateAsOperator() {
		usersServer.reset();
		UsersServiceStub.expectUser(usersServer, "op", UUID.randomUUID(), "OPERADOR");
	}

	private String body(int expectedStatus) throws Exception {
		String body = mockMvc.perform(get("/api/v1/orders/" + orderId).header("Authorization", "Bearer op"))
				.andExpect(status().is(expectedStatus))
				.andExpect(jsonPath("$.status").value(expectedStatus))
				.andExpect(jsonPath("$.path").value("/api/v1/orders/" + orderId))
				.andReturn().getResponse().getContentAsString();
		for (String fragment : FORBIDDEN_FRAGMENTS) {
			assertThat(body).as("response body leaks '%s'", fragment).doesNotContain(fragment);
		}
		return body;
	}

	private void failWith(Throwable failure) {
		when(orderService.findById(any(AuthenticatedUser.class), any(UUID.class))).thenThrow((RuntimeException) failure);
	}

	private static final String LEAKY = "could not execute statement [Duplicate entry 'x' for key 'orders.secret'] "
			+ "[insert into orders (secret) values (?)] jdbc:mysql://secret-host:3306/order_db";

	@Test
	void anUnexpectedExceptionIsAGeneric500() throws Exception {
		failWith(new IllegalStateException(LEAKY));

		body(500);
	}

	@Test
	void aDatabaseOutageIsAGeneric500() throws Exception {
		failWith(new DataAccessResourceFailureException(LEAKY, new SQLException(LEAKY, "08S01", 0)));

		body(500);
	}

	@Test
	void anUnmappedIntegrityViolationIsAGeneric409() throws Exception {
		failWith(new DataIntegrityViolationException(LEAKY, new SQLException(LEAKY, "23000", 1062)));

		body(409);
	}

	@Test
	void aMissingReferenceIsA422() throws Exception {
		failWith(new DataIntegrityViolationException(LEAKY, new SQLException(LEAKY, "23000", 1452)));

		body(422);
	}

	@Test
	void aCheckViolationSurfacingAtCommitIsA422() throws Exception {
		failWith(new TransactionSystemException(LEAKY, new SQLException(LEAKY, "HY000", 3819)));

		body(422);
	}

	@Test
	void aTriggerSignalIsA422() throws Exception {
		failWith(new JpaSystemException(new RuntimeException(LEAKY, new SQLException(LEAKY, "45000", 1644))));

		body(422);
	}

	@Test
	void aTransactionFailureWithoutKnownCauseIsAGeneric500() throws Exception {
		failWith(new TransactionSystemException(LEAKY));

		body(500);
	}

	@Test
	void aBeanValidationFailureOutsideTheRequestBodyIsAGeneric400() throws Exception {
		failWith(new ConstraintViolationException(LEAKY, Set.of()));

		body(400);
	}

}
