package ec.edu.espe.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.edu.espe.order.client.ProductsClient;
import ec.edu.espe.order.client.UsersDirectoryClient;
import ec.edu.espe.order.dto.UpdateOrderStatusRequest;
import ec.edu.espe.order.entity.Order;
import ec.edu.espe.order.entity.OrderStatus;
import ec.edu.espe.order.exception.BussinessException;
import ec.edu.espe.order.repository.OrderRepository;
import ec.edu.espe.order.repository.ReferenceRegistry;
import ec.edu.espe.order.security.AuthenticatedUser;
import ec.edu.espe.order.service.impl.OrderServiceImpl;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.transaction.PlatformTransactionManager;

class OrderServiceImplStatusTests {

	private final OrderRepository repository = mock(OrderRepository.class);
	private final ProductsClient productsClient = mock(ProductsClient.class);
	private final OrderServiceImpl service = new OrderServiceImpl(repository, productsClient,
			mock(UsersDirectoryClient.class), mock(ReferenceRegistry.class), mock(PlatformTransactionManager.class),
			new ec.edu.espe.order.config.OrderLimitsProperties(5));

	private final UUID orderId = UUID.randomUUID();
	private final AuthenticatedUser operator = new AuthenticatedUser(UUID.randomUUID(), "op", Set.of("OPERADOR"));

	private Order pendingOrder() {
		Order order = new Order();
		order.setId(orderId);
		order.setUserId(UUID.randomUUID());
		order.setStatus(OrderStatus.PENDING);
		order.addItem(new ec.edu.espe.order.entity.OrderItem());
		when(repository.findByIdAndDeletedAtIsNull(orderId)).thenReturn(Optional.of(order));
		when(repository.saveAndFlush(any(Order.class))).thenAnswer(call -> call.getArgument(0));
		return order;
	}

	private static UpdateOrderStatusRequest to(OrderStatus status) {
		UpdateOrderStatusRequest request = new UpdateOrderStatusRequest();
		request.setStatus(status);
		return request;
	}

	@Test
	void recordsTheOperatorAsTheActorOfTheChange() {
		Order order = pendingOrder();

		service.changeStatus(operator, orderId, to(OrderStatus.CONFIRMED));

		assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
		assertThat(order.getUpdatedBy()).isEqualTo(operator.userId());
	}

	@Test
	void anOptimisticLockFailureIsPropagatedForTheHandlerToMapTo409() {
		pendingOrder();
		when(repository.saveAndFlush(any(Order.class)))
				.thenThrow(new org.springframework.orm.ObjectOptimisticLockingFailureException(Order.class, orderId));

		assertThatThrownBy(() -> service.changeStatus(operator, orderId, to(OrderStatus.CONFIRMED)))
				.isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
	}

	@Test
	void aTransitionRuleSignalledByTheDatabaseIsA409() {
		pendingOrder();
		SQLException signal = new SQLException("Invalid status transition from PENDING to CONFIRMED", "45000", 1644);
		when(repository.saveAndFlush(any(Order.class)))
				.thenThrow(new UncategorizedSQLException("flush", "update orders", signal));

		assertThatThrownBy(() -> service.changeStatus(operator, orderId, to(OrderStatus.CONFIRMED)))
				.isInstanceOfSatisfying(BussinessException.class,
						ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.CONFLICT));
	}

	@Test
	void anyOtherDatabaseFailureIsNotSwallowed() {
		pendingOrder();
		when(repository.saveAndFlush(any(Order.class))).thenThrow(new ConcurrencyFailureException("deadlock"));

		assertThatThrownBy(() -> service.changeStatus(operator, orderId, to(OrderStatus.CONFIRMED)))
				.isInstanceOf(ConcurrencyFailureException.class);
	}

	@Test
	void aVersionChangeBetweenTheReleaseAndTheWriteRestoresTheReservationAndConflicts() {
		UUID productId = UUID.randomUUID();
		Order before = pendingOrder();
		before.setVersion(0);
		before.getItems().get(0).setProductId(productId);
		before.getItems().get(0).setQuantity(3);
		Order after = new Order();
		after.setId(orderId);
		after.setUserId(before.getUserId());
		after.setVersion(1);
		after.addItem(new ec.edu.espe.order.entity.OrderItem());
		when(repository.findByIdAndDeletedAtIsNull(orderId)).thenReturn(Optional.of(before), Optional.of(after));

		assertThatThrownBy(() -> service.changeStatus(operator, orderId, to(OrderStatus.CANCELLED)))
				.isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);

		var order = org.mockito.Mockito.inOrder(productsClient);
		order.verify(productsClient).release(orderId);
		order.verify(productsClient).reserve(orderId, java.util.List.of(
				new ec.edu.espe.order.client.ReservationLine(productId, 3)));
		org.mockito.Mockito.verify(repository, org.mockito.Mockito.never()).saveAndFlush(any());
	}

}
