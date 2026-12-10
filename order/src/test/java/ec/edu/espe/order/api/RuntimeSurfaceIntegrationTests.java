package ec.edu.espe.order.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Development-only tooling must not be part of the runtime: the H2 console exposes a SQL shell and devtools
 * enables remote restart and relaxed defaults.
 */
class RuntimeSurfaceIntegrationTests extends AbstractOrderApiTests {

	@ParameterizedTest
	@ValueSource(strings = { "org.h2.Driver", "org.h2.tools.Server",
			"org.springframework.boot.h2console.autoconfigure.H2ConsoleAutoConfiguration",
			"org.springframework.boot.devtools.restart.Restarter",
			"org.springframework.boot.devtools.autoconfigure.LocalDevToolsAutoConfiguration" })
	void developmentToolingIsNotOnTheClasspath(String className) {
		assertThat(isPresent(className)).as("%s on the classpath", className).isFalse();
	}

	@Test
	void theH2ConsoleIsNotServed() throws Exception {
		authenticate("op", UUID.randomUUID(), "OPERADOR");

		mockMvc.perform(get("/h2-console/").header("Authorization", "Bearer op"))
				.andExpect(status().isNotFound());
	}

	private static boolean isPresent(String className) {
		try {
			Class.forName(className, false, RuntimeSurfaceIntegrationTests.class.getClassLoader());
			return true;
		}
		catch (ClassNotFoundException | LinkageError ex) {
			return false;
		}
	}

}
