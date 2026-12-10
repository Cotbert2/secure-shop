package ec.edu.espe.order.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.edu.espe.order.client.ProductInfo;
import ec.edu.espe.order.client.ProductsClient;
import ec.edu.espe.order.client.ReservationLine;
import ec.edu.espe.order.client.UpstreamUnavailableException;
import ec.edu.espe.order.client.UserDirectoryEntry;
import ec.edu.espe.order.client.UsersDirectoryClient;
import ec.edu.espe.order.dto.CreateOrderItemRequest;
import ec.edu.espe.order.dto.CreateOrderRequest;
import ec.edu.espe.order.entity.Order;
import ec.edu.espe.order.exception.BussinessException;
import ec.edu.espe.order.exception.InsufficientStockException;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionSystemException;

class OrderServiceImplReservationTests {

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

	private void catalogIsAvailable() {
		when(productsClient.lookup(any())).thenReturn(List.of(
				new ProductInfo(mouse, "SKU-1", "Mouse", new BigDecimal("12.50"), 7, true),
				new ProductInfo(keyboard, "SKU-2", "Keyboard", new BigDecimal("30.00"), 3, true)));
	}

	@Test
	void reservesExactlyTheRequestedQuantitiesBeforePersistingUnderTheSameOrderId() {
		catalogIsAvailable();
		when(repository.save(any(Order.class))).thenAnswer(call -> call.getArgument(0));

		service.create(owner, request(item(mouse, 2), item(keyboard, 5)));

		ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
		ArgumentCaptor<UUID> reservedFor = ArgumentCaptor.forClass(UUID.class);
		var order = inOrder(productsClient, repository);
		order.verify(productsClient).reserve(reservedFor.capture(), eq(List.of(
				new ReservationLine(mouse, 2), new ReservationLine(keyboard, 5))));
		order.verify(repository).save(saved.capture());
		assertThat(saved.getValue().getId()).isNotNull().isEqualTo(reservedFor.getValue());
		assertThat(saved.getValue().getVersion()).isNull();
		verify(productsClient, never()).release(any());
	}

	@Test
	void insufficientStockStopsTheCreationWithoutSaving() {
		catalogIsAvailable();
		doThrow(new InsufficientStockException(List.of(mouse))).when(productsClient).reserve(any(), any());

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 2))))
				.isInstanceOf(InsufficientStockException.class);
		verify(repository, never()).save(any());
		verify(productsClient, never()).release(any());
	}

	@Test
	void unavailableProductsReportedByTheReservationStopTheCreationWithoutSaving() {
		catalogIsAvailable();
		doThrow(new ProductUnavailableException(List.of(mouse))).when(productsClient).reserve(any(), any());

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 2))))
				.isInstanceOf(ProductUnavailableException.class);
		verify(repository, never()).save(any());
	}

	@Test
	void noReservationIsRequestedWhenPricingFails() {
		when(productsClient.lookup(any())).thenReturn(List.of());

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 2))))
				.isInstanceOf(ProductUnavailableException.class);
		verify(productsClient, never()).reserve(any(), any());
		verify(productsClient, never()).release(any());
	}

	@Test
	void aFailingSaveReleasesTheReservationAndReportsAGeneric500() {
		catalogIsAvailable();
		when(repository.save(any(Order.class))).thenThrow(new DataIntegrityViolationException("fk violation"));

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 2))))
				.isInstanceOfSatisfying(BussinessException.class, ex -> {
					assertThat(ex.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
					assertThat(ex.getMessage()).doesNotContain("fk violation");
				});

		ArgumentCaptor<UUID> reservedFor = ArgumentCaptor.forClass(UUID.class);
		ArgumentCaptor<UUID> releasedFor = ArgumentCaptor.forClass(UUID.class);
		verify(productsClient).reserve(reservedFor.capture(), any());
		verify(productsClient).release(releasedFor.capture());
		assertThat(releasedFor.getValue()).isEqualTo(reservedFor.getValue());
	}

	@Test
	void aCommitFailureIsCompensatedToo() {
		catalogIsAvailable();
		when(repository.save(any(Order.class))).thenThrow(new TransactionSystemException("commit failed"));

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 2))))
				.isInstanceOf(BussinessException.class);
		verify(productsClient).release(any());
	}

	@Test
	void aFailingCompensationStillReportsTheGeneric500() {
		catalogIsAvailable();
		when(repository.save(any(Order.class))).thenThrow(new DataIntegrityViolationException("fk violation"));
		doThrow(new UpstreamUnavailableException("down")).when(productsClient).release(any());

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 2))))
				.isInstanceOfSatisfying(BussinessException.class,
						ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR));
	}

	@Test
	void anAmbiguousReservationFailureIsReleasedBestEffortAndPropagated() {
		catalogIsAvailable();
		doThrow(new UpstreamUnavailableException("read timed out")).when(productsClient).reserve(any(), any());

		assertThatThrownBy(() -> service.create(owner, request(item(mouse, 2))))
				.isInstanceOf(UpstreamUnavailableException.class);
		verify(productsClient).release(any());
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
