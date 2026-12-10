package ec.edu.espe.order.logging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class AuditLogTests {

	private static List<String> auditLines(CapturedOutput output) {
		return output.getOut().lines().filter(line -> line.contains("event=")).toList();
	}

	@Test
	void aPathCarryingLineBreaksCannotForgeASecondAuditEvent(CapturedOutput output) {
		AuditLog.authenticationRequired("GET",
				"/api/v1/orders\r\nevent=ORDER_DELETED outcome=SUCCESS actor=admin\nevent=ORDER_CREATED");

		List<String> lines = auditLines(output);
		assertThat(lines).hasSize(1);
		assertThat(lines.get(0)).contains("event=AUTHENTICATION_REQUIRED outcome=DENIED")
			.doesNotContain("event=ORDER_DELETED")
			.doesNotContain("event=ORDER_CREATED")
			.doesNotContain("\r");
	}

	@Test
	void separatorsInsideAValueAreNeutralized(CapturedOutput output) {
		AuditLog.authenticationRequired("GET", "/x outcome=SUCCESS actor=someone");

		String line = auditLines(output).get(0);
		assertThat(line).contains("path=/x_outcome_SUCCESS_actor_someone");
		assertThat(line.split(" outcome=", -1)).hasSize(2);
	}

	@Test
	void aValueIsCutAtTwoHundredCharacters(CapturedOutput output) {
		AuditLog.authenticationRequired("GET", "/" + "a".repeat(500));

		String line = auditLines(output).get(0);
		String path = line.substring(line.indexOf("path=") + "path=".length()).strip();
		assertThat(path).hasSize(200);
	}

}
