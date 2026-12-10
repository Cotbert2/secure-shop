package ec.edu.espe.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.edu.espe.order.client.ProductInfo;
import ec.edu.espe.order.client.ProductsClient;
import ec.edu.espe.order.client.UserDirectoryEntry;
import ec.edu.espe.order.client.UsersDirectoryClient;
import ec.edu.espe.order.config.OrderLimitsProperties;
import ec.edu.espe.order.dto.CreateOrderItemRequest;
import ec.edu.espe.order.dto.CreateOrderRequest;
import ec.edu.espe.order.entity.Order;
import ec.edu.espe.order.entity.OrderStatus;
import ec.edu.espe.order.exception.PendingOrderLimitException;
import ec.edu.espe.order.repository.OrderRepository;
import ec.edu.espe.order.repository.ReferenceRegistry;
import ec.edu.espe.order.service.impl.OrderServiceImpl;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

class OrderServiceImplLimitTests {

	private final OrderRepository repository = mock(OrderRepository.class);
	private final ProductsClient productsClient = mock(ProductsClient.class);
	private final UsersDirectoryClient usersClient = mock(UsersDirectoryClient.class);
	private final UUID owner = UUID.randomUUID();
	private final UUID mouse = UUID.randomUUID();

	private OrderServiceImpl serviceWithLimit(int limit) {
		return new OrderServiceImpl(repository, productsClient, usersClient, mock(ReferenceRegistry.class),
				mock(PlatformTransactionManager.class), new OrderLimitsProperties(limit));
	}

	@BeforeEach
	void ownerIsAnActiveClientAndTheCatalogHasTheMouse() {
		when(usersClient.find(owner)).thenReturn(Optional.of(new UserDirectoryEntry(owner, true, List.of("CLIENTE"))));
		when(productsClient.lookup(any())).thenReturn(List.of(
				new ProductInfo(mouse, "SKU-1", "Mouse", new BigDecimal("12.50"), 7, true)));
		when(repository.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));
	}

	private static CreateOrderRequest request(UUID productId) {
		CreateOrderItemRequest item = new CreateOrderItemRequest();
		item.setProductId(productId);
		item.setQuantity(1);
		CreateOrderRequest request = new CreateOrderRequest();
		request.setItems(List.of(item));
		return request;
	}

	@Test
	void theLimitComesFromTheConfiguration() {
		when(repository.countByUserIdAndStatusAndDeletedAtIsNull(owner, OrderStatus.PENDING)).thenReturn(2L);

		assertThatThrownBy(() -> serviceWithLimit(2).create(owner, request(mouse)))
				.isInstanceOf(PendingOrderLimitException.class);
		assertThat(serviceWithLimit(3).create(owner, request(mouse))).isNotNull();
	}

	@Test
	void anOverTheLimitClientIsRejectedBeforePricingOrReserving() {
		when(repository.countByUserIdAndStatusAndDeletedAtIsNull(owner, OrderStatus.PENDING)).thenReturn(5L);

		assertThatThrownBy(() -> serviceWithLimit(5).create(owner, request(mouse)))
				.isInstanceOf(PendingOrderLimitException.class);
		verify(productsClient, never()).lookup(any());
		verify(productsClient, never()).reserve(any(), any());
	}

	@Test
	void aRaceThatFillsTheLimitBeforeTheTransactionReleasesTheReservation() {
		// Free at the early check, full by the time the persisting transaction counts again.
		when(repository.countByUserIdAndStatusAndDeletedAtIsNull(owner, OrderStatus.PENDING)).thenReturn(4L, 5L);

		assertThatThrownBy(() -> serviceWithLimit(5).create(owner, request(mouse)))
				.isInstanceOf(PendingOrderLimitException.class);
		verify(productsClient).reserve(any(), any());
		verify(productsClient).release(any(UUID.class));
		verify(repository, never()).save(any());
		verify(productsClient, never()).reserve(any(), eq(List.of()));
	}

}
