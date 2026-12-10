package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;

/**
 * One line per relevant event, written by the {@code audit} logger. The request id is not a field of the line: the
 * log pattern prints it from the MDC, so these tests also prove the line is tied to the request.
 */
@ExtendWith(OutputCaptureExtension.class)
class AuditLogIntegrationTests extends AbstractOrderApiTests {

	private final UUID client = UUID.randomUUID();
	private final UUID operator = UUID.randomUUID();

	private static String auditLine(CapturedOutput output, String event) {
		return Arrays.stream(output.getAll().split("\\R"))
				.filter(line -> line.contains(" audit ") && line.contains("event=" + event + " ")).findFirst()
				.orElseThrow(() -> new AssertionError("No audit line for " + event + " in:\n" + output.getAll()));
	}

	@Test
	void aCreationIsAuditedWithRequestIdActorAndOrderId(CapturedOutput output) throws Exception {
		ProductStub mouse = ProductStub.of("SKU-1", "12.50");
		authenticate("client-token", client, "CLIENTE");
		expectUserLookup(client, true, "CLIENTE");
		expectProductLookup(mouse);
		expectReservationOk();

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer client-token")
				.header("X-Request-Id", "audit-create-1").contentType(MediaType.APPLICATION_JSON)
				.content(orderBody(mouse.id(), 2))).andExpect(status().isCreated());

		String orderId = jdbc.queryForObject("SELECT id FROM orders", String.class);
		assertThat(auditLine(output, "ORDER_CREATED")).contains("[audit-create-1]").contains("outcome=SUCCESS")
				.contains("actor=" + client).contains("order=" + orderId);
	}

	@Test
	void aStatusChangeIsAuditedWithTheTransition(CapturedOutput output) throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		authenticate("op", operator, "OPERADOR");

		mockMvc.perform(patch("/api/v1/orders/" + orderId + "/status").header("Authorization", "Bearer op")
				.header("X-Request-Id", "audit-status-1").contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"CONFIRMED\"}")).andExpect(status().isOk());

		assertThat(auditLine(output, "ORDER_STATUS_CHANGED")).contains("[audit-status-1]")
				.contains("outcome=SUCCESS").contains("actor=" + operator).contains("order=" + orderId)
				.contains("from=PENDING").contains("to=CONFIRMED");
	}

	@Test
	void anEditIsAuditedWithCountsAndNeverWithTheObservationsText(CapturedOutput output) throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		ProductStub keyboard = ProductStub.of("SKU-K", "30.00");
		authenticate("client", client, "CLIENTE");
		expectProductLookup(keyboard);
		expectReservationOk();

		mockMvc.perform(put("/api/v1/orders/" + orderId).header("Authorization", "Bearer client")
				.header("X-Request-Id", "audit-edit-1").contentType(MediaType.APPLICATION_JSON)
				.content("{\"observations\":\"leave it at the neighbour door\",\"items\":[{\"productId\":\""
						+ keyboard.id() + "\",\"quantity\":1}]}"))
				.andExpect(status().isOk());

		assertThat(auditLine(output, "ORDER_EDITED")).contains("[audit-edit-1]").contains("outcome=SUCCESS")
				.contains("actor=" + client).contains("order=" + orderId).contains("added=1").contains("changed=0")
				.contains("removed=1").contains("observations=changed");
		assertThat(output.getAll()).doesNotContain("neighbour");
	}

	@Test
	void aSoftDeleteIsAudited(CapturedOutput output) throws Exception {
		UUID orderId = seedOrder(client, "PENDING");
		authenticate("client", client, "CLIENTE");
		expectReservationOk();

		mockMvc.perform(delete("/api/v1/orders/" + orderId).header("Authorization", "Bearer client")
				.header("X-Request-Id", "audit-delete-1")).andExpect(status().isNoContent());

		assertThat(auditLine(output, "ORDER_DELETED")).contains("[audit-delete-1]").contains("outcome=SUCCESS")
				.contains("actor=" + client).contains("order=" + orderId);
	}

	@Test
	void aRoleDenialIsAuditedWithTheActor(CapturedOutput output) throws Exception {
		UUID admin = UUID.randomUUID();
		authenticate("admin", admin, "ADMIN");

		mockMvc.perform(post("/api/v1/orders").header("Authorization", "Bearer admin")
				.header("X-Request-Id", "audit-role-1").contentType(MediaType.APPLICATION_JSON)
				.content(orderBody(UUID.randomUUID(), 1))).andExpect(status().isForbidden());

		assertThat(auditLine(output, "ACCESS_DENIED")).contains("[audit-role-1]").contains("outcome=DENIED")
				.contains("actor=" + admin).contains("method=POST").contains("path=/api/v1/orders");
	}

	@Test
	void anOwnershipDenialOnAStatusChangeIsAudited(CapturedOutput output) throws Exception {
		UUID ownOrder = seedOrder(operator, "PENDING");
		authenticate("op", operator, "OPERADOR");

		mockMvc.perform(patch("/api/v1/orders/" + ownOrder + "/status").header("Authorization", "Bearer op")
				.header("X-Request-Id", "audit-own-1").contentType(MediaType.APPLICATION_JSON)
				.content("{\"status\":\"CONFIRMED\"}")).andExpect(status().isForbidden());

		assertThat(auditLine(output, "ORDER_STATUS_CHANGED")).contains("[audit-own-1]").contains("outcome=DENIED")
				.contains("actor=" + operator).contains("order=" + ownOrder).contains("reason=OWN_ORDER");
	}

	@Test
	void editingAnotherClientsOrderIsAuditedAsDenied(CapturedOutput output) throws Exception {
		UUID foreignOrder = seedOrder(client, "PENDING");
		UUID intruder = UUID.randomUUID();
		authenticate("intruder", intruder, "CLIENTE");

		mockMvc.perform(delete("/api/v1/orders/" + foreignOrder).header("Authorization", "Bearer intruder")
				.header("X-Request-Id", "audit-foreign-1")).andExpect(status().isNotFound());

		assertThat(auditLine(output, "ORDER_ACCESS")).contains("[audit-foreign-1]").contains("outcome=DENIED")
				.contains("actor=" + intruder).contains("order=" + foreignOrder).contains("reason=NOT_OWNER");
	}

	@Test
	void aMissingTokenIsAuditedAsAnAuthenticationFailure(CapturedOutput output) throws Exception {
		mockMvc.perform(get("/api/v1/orders").header("X-Request-Id", "audit-401-1"))
				.andExpect(status().isUnauthorized());

		assertThat(auditLine(output, "AUTHENTICATION_REQUIRED")).contains("[audit-401-1]")
				.contains("outcome=DENIED").contains("method=GET").contains("path=/api/v1/orders");
	}

}
