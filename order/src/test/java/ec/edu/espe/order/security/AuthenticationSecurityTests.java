package ec.edu.espe.order.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.edu.espe.order.controller.OrderController;
import ec.edu.espe.order.service.OrderService;
import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

@WebMvcTest(controllers = OrderController.class)
@Import({SecurityConfig.class, AuthenticationSecurityTests.UsersStub.class,
		AuthenticationSecurityTests.WhoAmIController.class})
class AuthenticationSecurityTests {

	private static final String AUTH_ME = "http://users.test/api/v1/auth/me";

	@Autowired
	private MockMvc mockMvc;

	@Autowired
	private MockRestServiceServer usersServer;

	@MockitoBean
	private OrderService orderService;

	@BeforeEach
	void resetStub() {
		usersServer.reset();
	}

	@Test
	void requestWithoutAuthorizationHeaderIsRejectedWith401Json() throws Exception {
		mockMvc.perform(get("/api/v1/orders"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.status").value(401))
				.andExpect(jsonPath("$.path").value("/api/v1/orders"));
	}

	@Test
	void malformedAuthorizationHeaderIsRejectedWith401WithoutCallingUsers() throws Exception {
		mockMvc.perform(get("/api/v1/orders").header("Authorization", "Basic dXNlcjpwYXNz"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.status").value(401));

		usersServer.verify();
	}

	@Test
	void usersAnswering401YieldsA401Json() throws Exception {
		usersServer.expect(requestTo(AUTH_ME)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

		mockMvc.perform(get("/api/v1/orders").header("Authorization", "Bearer bad"))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.status").value(401));
	}

	@Test
	void unreachableUsersYieldsA503Json() throws Exception {
		usersServer.expect(requestTo(AUTH_ME)).andRespond(request -> {
			throw new IOException("timed out");
		});

		mockMvc.perform(get("/api/v1/orders").header("Authorization", "Bearer any"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.status").value(503))
				.andExpect(jsonPath("$.path").value("/api/v1/orders"));
	}

	@Test
	void validTokenReachesTheControllerWithThePrincipal() throws Exception {
		UUID userId = UUID.randomUUID();
		usersServer.expect(requestTo(AUTH_ME))
				.andExpect(header("Authorization", "Bearer good"))
				.andRespond(withSuccess("""
						{"userId":"%s","username":"jdoe","email":"jdoe@example.com","roles":["CLIENTE"]}
						""".formatted(userId), MediaType.APPLICATION_JSON));
		when(orderService.findAll(any(Pageable.class))).thenReturn(Page.empty());

		mockMvc.perform(get("/api/v1/orders").header("Authorization", "Bearer good"))
				.andExpect(status().isOk());
		verify(orderService).findAll(any(Pageable.class));
	}

	@Test
	void principalCarriesUserIdUsernameAndRoleAuthorities() throws Exception {
		UUID userId = UUID.randomUUID();
		usersServer.expect(requestTo(AUTH_ME))
				.andRespond(withSuccess("""
						{"userId":"%s","username":"jdoe","email":"jdoe@example.com","roles":["CLIENTE","ADMIN"]}
						""".formatted(userId), MediaType.APPLICATION_JSON));
		mockMvc.perform(get("/test/whoami").header("Authorization", "Bearer good"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.userId").value(userId.toString()))
				.andExpect(jsonPath("$.username").value("jdoe"))
				.andExpect(jsonPath("$.authorities").value(org.hamcrest.Matchers.containsInAnyOrder(
						"ROLE_CLIENTE", "ROLE_ADMIN")));
	}

	@RestController
	static class WhoAmIController {

		@GetMapping("/test/whoami")
		java.util.Map<String, Object> whoAmI(@AuthenticationPrincipal AuthenticatedUser user,
				org.springframework.security.core.Authentication authentication) {
			return java.util.Map.of("userId", user.userId(), "username", user.username(),
					"authorities", authentication.getAuthorities().stream().map(Object::toString).toList());
		}

	}

	@TestConfiguration(proxyBeanMethods = false)
	static class UsersStub {

		private final RestClient.Builder builder = RestClient.builder().baseUrl("http://users.test");

		private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

		@Bean
		MockRestServiceServer usersServer() {
			return server;
		}

		@Bean
		UsersClient usersClient() {
			return new UsersClient(builder.build());
		}

	}

}
