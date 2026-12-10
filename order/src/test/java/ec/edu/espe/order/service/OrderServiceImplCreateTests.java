package ec.edu.espe.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.edu.espe.order.client.ProductInfo;
import ec.edu.espe.order.client.ProductsClient;
import ec.edu.espe.order.client.UpstreamUnavailableException;
import ec.edu.espe.order.client.UserDirectoryEntry;
import ec.edu.espe.order.client.UsersDirectoryClient;
import ec.edu.espe.order.dto.CreateOrderItemRequest;
import ec.edu.espe.order.dto.CreateOrderRequest;
import ec.edu.espe.order.dto.OrderResponse;
import ec.edu.espe.order.entity.Order;
import ec.edu.espe.order.exception.ProductUnavailableException;
import ec.edu.espe.order.repository.OrderRepository;
import ec.edu.espe.order.repository.ReferenceRegistry;
import ec.edu.espe.order.service.impl.OrderServiceImpl;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;

class OrderServiceImplCreateTests {

	private final OrderRepository repository = mock(OrderRepository.class);
	private final ProductsClient productsClient = mock(ProductsClient.class);
	private final UsersDirectoryClient usersClient = mock(UsersDirectoryClient.class);
	private final ReferenceRegistry references = mock(ReferenceRegistry.class);
	private final OrderServiceImpl service = new OrderServiceImpl(repository, productsClient, usersClient,
			references, mock(PlatformTransactionManager.class),
			new ec.edu.espe.order.config.OrderLimitsProperties(5));

	private final UUID owner = UUID.randomUUID();
	private final UUID mouse = UUID.randomUUID();
	private final UUID keyboard = UUID.randomUUID();

	@BeforeEach
	void ownerIsAnActiveClient() {
		when(usersClient.find(owner)).thenReturn(Optional.of(new UserDirectoryEntry(owner, true, List.of("CLIENTE"))));
	}

	@Test
	void buildsItemsFromTheProductServiceAndRecomputesTotals() {
		when(productsClient.lookup(any())).thenReturn(List.of(
				new ProductInfo(mouse, "SKU-1", "Mouse", new BigDecimal("12.50"), 7, true),
				new ProductInfo(keyboard, "SKU-2", "Keyboard", new BigDecimal("30"), 3, true)));
		when(repository.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));

		OrderResponse response = service.create(owner, request(item(mouse, 2), item(keyboard, 1)));

		ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
		verify(repository).save(saved.capture());
		Order order = saved.getValue();
		assertThat(order.getUserId()).isEqualTo(owner);
		assertThat(order.getItems()).hasSize(2);
		assertThat(order.getItems().get(0).getProductSku()).isEqualTo("SKU-1");
		assertThat(order.getItems().get(0).getProductName()).isEqualTo("Mouse");
		assertThat(order.getItems().get(0).getUnitPrice()).isEqualByComparingTo("12.50");
		assertThat(order.getItems().get(0).getSubtotal()).isEqualByComparingTo("25.00");
		assertThat(order.getItems().get(1).getUnitPrice()).isEqualByComparingTo("30.00");
		assertThat(order.getTotal()).isEqualByComparingTo("55.00");
		assertThat(response.getTotal()).isEqualByComparingTo("55.00");
		assertThat(response.getItems()).hasSize(2);
	}

	@Test
	void anUnknownProductIsRejectedAsUnavailableWithoutSaving() {
		when(productsClient.lookup(any())).thenReturn(List.of(
				new ProductInfo(mouse, "SKU-1", "Mouse", new BigDecimal("12.50"), 7, true)));

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 1), item(keyboard, 1))))
				.isInstanceOfSatisfying(ProductUnavailableException.class,
						ex -> assertThat(ex.getProductIds()).containsExactly(keyboard));
		verify(repository, never()).save(any());
	}

	@Test
	void anInactiveProductIsRejectedAsUnavailableWithoutSaving() {
		when(productsClient.lookup(any())).thenReturn(List.of(
				new ProductInfo(mouse, "SKU-1", "Mouse", new BigDecimal("12.50"), 7, false)));

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 1))))
				.isInstanceOfSatisfying(ProductUnavailableException.class,
						ex -> assertThat(ex.getProductIds()).containsExactly(mouse));
		verify(repository, never()).save(any());
	}

	@Test
	void anUnreachableProductServicePropagatesWithoutSaving() {
		when(productsClient.lookup(any())).thenThrow(new UpstreamUnavailableException("down"));

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 1))))
				.isInstanceOf(UpstreamUnavailableException.class);
		verify(repository, never()).save(any());
	}

	private static CreateOrderItemRequest item(UUID productId, int quantity) {
		CreateOrderItemRequest item = new CreateOrderItemRequest();
		item.setProductId(productId);
		item.setQuantity(quantity);
		return item;
	}

	private static CreateOrderRequest request(CreateOrderItemRequest... items) {
		CreateOrderRequest request = new CreateOrderRequest();
		request.setItems(List.of(items));
		return request;
	}

}
