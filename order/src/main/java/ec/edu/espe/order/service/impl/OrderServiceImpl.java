package ec.edu.espe.order.service.impl;

import ec.edu.espe.order.client.ProductInfo;
import ec.edu.espe.order.client.ProductsClient;
import ec.edu.espe.order.client.ReservationLine;
import ec.edu.espe.order.client.UpstreamUnavailableException;
import ec.edu.espe.order.client.UserDirectoryEntry;
import ec.edu.espe.order.client.UsersDirectoryClient;
import ec.edu.espe.order.config.OrderLimitsProperties;
import ec.edu.espe.order.dto.*;
import ec.edu.espe.order.entity.Order;
import ec.edu.espe.order.entity.OrderItem;
import ec.edu.espe.order.entity.OrderStatus;
import ec.edu.espe.order.exception.BussinessException;
import ec.edu.espe.order.exception.DatabaseRules;
import ec.edu.espe.order.exception.PendingOrderLimitException;
import ec.edu.espe.order.exception.ProductUnavailableException;
import ec.edu.espe.order.logging.AuditLog;
import ec.edu.espe.order.repository.OrderRepository;
import ec.edu.espe.order.repository.ReferenceRegistry;
import ec.edu.espe.order.security.AuthenticatedUser;
import ec.edu.espe.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

@Service
public class OrderServiceImpl implements OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderServiceImpl.class);

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.99");
    private static final String CLIENT_ROLE = "CLIENTE";

    private final OrderRepository repository;
    private final ProductsClient productsClient;
    private final UsersDirectoryClient usersClient;
    private final ReferenceRegistry references;
    // Remote calls must never run inside a database transaction, so every write opens its own short one.
    private final TransactionTemplate tx;
    private final OrderLimitsProperties limits;
    private final OrderLocks locks = new OrderLocks();

    public OrderServiceImpl(OrderRepository repository, ProductsClient productsClient,
                            UsersDirectoryClient usersClient, ReferenceRegistry references,
                            PlatformTransactionManager transactionManager, OrderLimitsProperties limits) {
        this.repository = repository;
        this.productsClient = productsClient;
        this.usersClient = usersClient;
        this.references = references;
        this.tx = new TransactionTemplate(transactionManager);
        this.limits = limits;
    }

    @Override
    public OrderResponse create(UUID ownerId, CreateOrderRequest request) {

        validateDistinctProducts(request.getItems());

        UserDirectoryEntry owner = requireActiveClient(ownerId);
        // Cheap early check so nothing is priced or reserved for a client that is over the limit. The
        // authoritative check runs again inside the persisting transaction.
        requirePendingCapacity(ownerId);

        Order order = new Order();
        // The id is assigned here so the stock reservation can be keyed by it before the order is persisted.
        // The null @Version keeps Spring Data treating the entity as new.
        order.setId(UUID.randomUUID());

        order.setUserId(ownerId);
        order.setObservations(request.getObservations());

        Map<UUID, ProductInfo> catalog = priceableProducts(
                request.getItems().stream().map(CreateOrderItemRequest::getProductId).toList());

        for (CreateOrderItemRequest item : request.getItems()) {
            OrderItem orderItem = newItem(item, catalog.get(item.getProductId()));
            order.addItem(orderItem);
        }

        recalculate(order);

        reserveStock(order);

        Order savedOrder;
        try {
            // The references and the order commit together; commit failures surface from execute().
            savedOrder = tx.execute(status -> {
                references.registerUser(ownerId, owner.active(), owner.hasRole(CLIENT_ROLE));
                // The upsert above holds the row lock of this user until commit, so concurrent creations of the
                // same client are serialized here and cannot all slip under the limit.
                requirePendingCapacity(ownerId);
                for (OrderItem item : order.getItems()) {
                    ProductInfo product = catalog.get(item.getProductId());
                    references.registerProduct(product.productId(), product.sku(), product.active());
                }
                return repository.save(order);
            });
        } catch (RuntimeException ex) {
            log.error("Persisting order {} failed, releasing its stock reservation", order.getId(), ex);
            releaseQuietly(order.getId());
            if (ex instanceof BussinessException) {
                throw ex;
            }
            throw DatabaseRules.translate(ex, HttpStatus.UNPROCESSABLE_ENTITY).orElseGet(
                    () -> new BussinessException(HttpStatus.INTERNAL_SERVER_ERROR,
                            "Error interno al crear la orden"));
        }

        AuditLog.orderCreated(ownerId, savedOrder.getId(), savedOrder.getItems().size());
        return toResponse(savedOrder);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<OrderResponse> findAll(AuthenticatedUser caller, Pageable pageable) {
        Page<Order> orders = canSeeEveryOrder(caller)
                ? repository.findByDeletedAtIsNull(pageable)
                : repository.findByUserIdAndDeletedAtIsNull(caller.userId(), pageable);
        return orders.map(this::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse findById(AuthenticatedUser caller, UUID id) {
        Order order = requireOrder(id);
        if (!canSeeEveryOrder(caller) && !order.getUserId().equals(caller.userId())) {
            // Someone else's order looks exactly like a missing one.
            AuditLog.orderAccessDenied(caller.userId(), id);
            throw new BussinessException(HttpStatus.NOT_FOUND, "Orden no encontrada");
        }
        return toResponse(order);
    }

    @Override
    public OrderResponse changeStatus(AuthenticatedUser caller, UUID id, UpdateOrderStatusRequest request) {
        return locks.withLock(id, () -> request.getStatus() == OrderStatus.CANCELLED
                ? cancel(caller, id)
                : applyStatus(caller, id, request.getStatus()));
    }

    private OrderResponse applyStatus(AuthenticatedUser caller, UUID id, OrderStatus target) {
        try {
            OrderStatus[] previous = new OrderStatus[1];
            OrderResponse response = tx.execute(status -> {
                Order order = requireOrder(id);
                requireStatusChangeAllowed(caller, order, target);
                previous[0] = order.getStatus();
                return toResponse(writeStatus(caller, order, target));
            });
            AuditLog.statusChanged(caller.userId(), id, previous[0], target);
            return response;
        } catch (BussinessException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw translateDatabaseFailure(ex, HttpStatus.CONFLICT);
        }
    }

    /**
     * Cancelling frees the stock, so the order of the steps matters: validate, release the reservation, then
     * write the status. Whatever fails after the release puts the previous quantities back, so the reservation
     * and the status never diverge.
     */
    private OrderResponse cancel(AuthenticatedUser caller, UUID id) {
        StatusChangeSnapshot snapshot = tx.execute(status -> {
            Order order = requireOrder(id);
            requireStatusChangeAllowed(caller, order, OrderStatus.CANCELLED);
            return new StatusChangeSnapshot(order.getVersion(), order.getStatus(), reservationLines(order));
        });

        try {
            productsClient.release(id);
        } catch (UpstreamUnavailableException ex) {
            // The answer was lost, so the release may have been applied even though the status did not change.
            restoreQuietly(id, snapshot.lines());
            throw ex;
        }

        try {
            OrderResponse response = tx.execute(status -> {
                Order order = requireOrder(id);
                if (!order.getVersion().equals(snapshot.version())) {
                    throw new ObjectOptimisticLockingFailureException(Order.class, id);
                }
                return toResponse(writeStatus(caller, order, OrderStatus.CANCELLED));
            });
            AuditLog.statusChanged(caller.userId(), id, snapshot.from(), OrderStatus.CANCELLED);
            return response;
        } catch (RuntimeException ex) {
            log.error("Cancelling order {} failed after releasing its stock, restoring the reservation", id, ex);
            restoreQuietly(id, snapshot.lines());
            if (ex instanceof BussinessException) {
                throw ex;
            }
            throw translateDatabaseFailure(ex, HttpStatus.CONFLICT);
        }
    }

    private record StatusChangeSnapshot(Integer version, OrderStatus from, List<ReservationLine> lines) {
    }

    private void requireStatusChangeAllowed(AuthenticatedUser caller, Order order, OrderStatus target) {
        // Roles are exclusive upstream; this is defense in depth against self-service status changes.
        if (order.getUserId().equals(caller.userId())) {
            AuditLog.statusChangeDenied(caller.userId(), order.getId(), "OWN_ORDER");
            throw new BussinessException(HttpStatus.FORBIDDEN, "No puede cambiar el estado de sus propias órdenes");
        }
        requireValidTransition(order.getStatus(), target);
    }

    private Order writeStatus(AuthenticatedUser caller, Order order, OrderStatus target) {
        order.setStatus(target);
        order.setUpdatedBy(caller.userId());
        order.touch();
        // Flushing inside the transaction surfaces trigger failures here and refreshes the version.
        return repository.saveAndFlush(order);
    }

    private static List<ReservationLine> reservationLines(Order order) {
        return order.getItems().stream().map(i -> new ReservationLine(i.getProductId(), i.getQuantity())).toList();
    }

    private void restoreQuietly(UUID orderId, List<ReservationLine> lines) {
        try {
            productsClient.reserve(orderId, lines);
        } catch (RuntimeException ex) {
            log.error("Could not restore the stock reservation of order {}", orderId, ex);
        }
    }

    // ---- editing the items of a pending order ----

    @Override
    public OrderResponse replace(AuthenticatedUser caller, UUID id, ReplaceOrderRequest request) {
        validateDistinctProducts(request.getItems());
        return edit(caller, id, snapshot -> {
            Map<UUID, LineState> existing = byProduct(snapshot);
            List<UUID> unknown = request.getItems().stream().map(CreateOrderItemRequest::getProductId)
                    .filter(productId -> !existing.containsKey(productId)).toList();
            Map<UUID, ProductInfo> catalog = unknown.isEmpty() ? Map.of() : priceableProducts(unknown);
            List<DesiredLine> lines = request.getItems().stream().map(item -> {
                LineState current = existing.get(item.getProductId());
                return current == null
                        ? new DesiredLine(null, item.getProductId(), item.getQuantity(),
                                catalog.get(item.getProductId()))
                        : new DesiredLine(current.itemId(), current.productId(), item.getQuantity(), null);
            }).toList();
            return new DesiredOrder(request.getObservations(), lines);
        });
    }

    @Override
    public OrderResponse addItem(AuthenticatedUser caller, UUID orderId, CreateOrderItemRequest request) {
        return edit(caller, orderId, snapshot -> {
            if (byProduct(snapshot).containsKey(request.getProductId())) {
                throw new BussinessException(HttpStatus.CONFLICT,
                        "El producto ya está en la orden; modifique su quantity");
            }
            if (snapshot.lines().size() >= MAX_ITEMS) {
                throw new BussinessException(HttpStatus.CONFLICT, "Una orden admite como máximo " + MAX_ITEMS
                        + " ítems");
            }
            ProductInfo product = priceableProducts(List.of(request.getProductId())).get(request.getProductId());
            List<DesiredLine> lines = new ArrayList<>(keepAll(snapshot));
            lines.add(new DesiredLine(null, request.getProductId(), request.getQuantity(), product));
            return new DesiredOrder(snapshot.observations(), lines);
        });
    }

    @Override
    public OrderResponse changeItemQuantity(AuthenticatedUser caller, UUID orderId, UUID itemId,
                                            UpdateItemQuantityRequest request) {
        return edit(caller, orderId, snapshot -> {
            requireLine(snapshot, itemId);
            List<DesiredLine> lines = snapshot.lines().stream()
                    .map(line -> new DesiredLine(line.itemId(), line.productId(),
                            line.itemId().equals(itemId) ? request.getQuantity() : line.quantity(), null))
                    .toList();
            return new DesiredOrder(snapshot.observations(), lines);
        });
    }

    @Override
    public OrderResponse removeItem(AuthenticatedUser caller, UUID orderId, UUID itemId) {
        return edit(caller, orderId, snapshot -> {
            requireLine(snapshot, itemId);
            if (snapshot.lines().size() == 1) {
                throw new BussinessException(HttpStatus.CONFLICT,
                        "Una orden debe conservar al menos un ítem; elimine la orden en su lugar");
            }
            List<DesiredLine> lines = keepAll(snapshot).stream()
                    .filter(line -> !itemId.equals(line.itemId())).toList();
            return new DesiredOrder(snapshot.observations(), lines);
        });
    }

    private static final int MAX_ITEMS = 100;

    private record LineState(UUID itemId, UUID productId, int quantity) {
    }

    private record EditSnapshot(Integer version, String observations, List<LineState> lines) {
    }

    /** A line of the order after the edit. {@code itemId} is null for a new line, which carries its product. */
    private record DesiredLine(UUID itemId, UUID productId, int quantity, ProductInfo product) {
    }

    private record DesiredOrder(String observations, List<DesiredLine> lines) {
    }

    /**
     * Edits a pending order of the caller. The steps are: short read, compute the desired lines (which may query
     * the product catalog), send the full desired quantities to the reservation endpoint, then a short write. If
     * the write fails the previous quantities are sent back, so the reservation matches the stored order.
     */
    private OrderResponse edit(AuthenticatedUser caller, UUID orderId, Function<EditSnapshot, DesiredOrder> plan) {
        return locks.withLock(orderId, () -> {
            EditSnapshot snapshot = tx.execute(status -> {
                Order order = requireEditableOrder(caller, orderId);
                return new EditSnapshot(order.getVersion(), order.getObservations(), order.getItems().stream()
                        .map(i -> new LineState(i.getId(), i.getProductId(), i.getQuantity())).toList());
            });
            List<ReservationLine> previous = snapshot.lines().stream()
                    .map(l -> new ReservationLine(l.productId(), l.quantity())).toList();

            DesiredOrder desired = plan.apply(snapshot);
            try {
                productsClient.reserve(orderId, desired.lines().stream()
                        .map(l -> new ReservationLine(l.productId(), l.quantity())).toList());
            } catch (UpstreamUnavailableException ex) {
                // The answer was lost, so the new quantities may have been applied.
                restoreQuietly(orderId, previous);
                throw ex;
            }

            try {
                OrderResponse response = tx.execute(status -> {
                    Order order = requireEditableOrder(caller, orderId);
                    if (!order.getVersion().equals(snapshot.version())) {
                        throw new ObjectOptimisticLockingFailureException(Order.class, orderId);
                    }
                    applyEdit(order, desired);
                    return toResponse(repository.saveAndFlush(order));
                });
                auditEdit(caller, orderId, snapshot, desired);
                return response;
            } catch (RuntimeException ex) {
                log.error("Editing order {} failed after reserving stock, restoring the reservation", orderId, ex);
                restoreQuietly(orderId, previous);
                if (ex instanceof BussinessException) {
                    throw ex;
                }
                throw translateDatabaseFailure(ex, HttpStatus.UNPROCESSABLE_ENTITY);
            }
        });
    }

    private static void auditEdit(AuthenticatedUser caller, UUID orderId, EditSnapshot before, DesiredOrder after) {
        Map<UUID, LineState> existing = new HashMap<>();
        before.lines().forEach(line -> existing.put(line.itemId(), line));
        Set<UUID> kept = new HashSet<>();
        int added = 0;
        int changed = 0;
        for (DesiredLine line : after.lines()) {
            if (line.itemId() == null) {
                added++;
                continue;
            }
            kept.add(line.itemId());
            LineState previous = existing.get(line.itemId());
            if (previous != null && previous.quantity() != line.quantity()) {
                changed++;
            }
        }
        int removed = (int) existing.keySet().stream().filter(itemId -> !kept.contains(itemId)).count();
        AuditLog.orderEdited(caller.userId(), orderId, added, changed, removed,
                !java.util.Objects.equals(before.observations(), after.observations()));
    }

    /** Loads the order for an edit: another client's order does not exist for the caller and only PENDING orders change. */
    private Order requireEditableOrder(AuthenticatedUser caller, UUID orderId) {
        Order order = requireOrder(orderId);
        if (!order.getUserId().equals(caller.userId())) {
            AuditLog.orderAccessDenied(caller.userId(), orderId);
            throw new BussinessException(HttpStatus.NOT_FOUND, "Orden no encontrada");
        }
        requirePending(order);
        return order;
    }

    private void applyEdit(Order order, DesiredOrder desired) {
        Map<UUID, OrderItem> current = new HashMap<>();
        order.getItems().forEach(item -> current.put(item.getId(), item));
        Set<UUID> kept = new HashSet<>();
        for (DesiredLine line : desired.lines()) {
            if (line.itemId() != null) {
                OrderItem item = current.get(line.itemId());
                if (item == null) {
                    throw new ObjectOptimisticLockingFailureException(Order.class, order.getId());
                }
                // Existing lines keep the price they were created with.
                item.setQuantity(line.quantity());
                item.setSubtotal(calculateLine(item.getUnitPrice(), line.quantity()));
                kept.add(item.getId());
            } else {
                references.registerProduct(line.product().productId(), line.product().sku(), line.product().active());
                CreateOrderItemRequest input = new CreateOrderItemRequest();
                input.setProductId(line.productId());
                input.setQuantity(line.quantity());
                order.addItem(newItem(input, line.product()));
            }
        }
        order.getItems().removeIf(item -> item.getId() != null && current.containsKey(item.getId())
                && !kept.contains(item.getId()));
        order.setObservations(desired.observations());
        recalculate(order);
    }

    private static Map<UUID, LineState> byProduct(EditSnapshot snapshot) {
        Map<UUID, LineState> byProduct = new HashMap<>();
        snapshot.lines().forEach(line -> byProduct.put(line.productId(), line));
        return byProduct;
    }

    private static List<DesiredLine> keepAll(EditSnapshot snapshot) {
        return snapshot.lines().stream()
                .map(line -> new DesiredLine(line.itemId(), line.productId(), line.quantity(), null)).toList();
    }

    private static void requireLine(EditSnapshot snapshot, UUID itemId) {
        if (snapshot.lines().stream().noneMatch(line -> line.itemId().equals(itemId))) {
            throw new BussinessException(HttpStatus.NOT_FOUND, "El ítem no pertenece a la orden");
        }
    }

    @Override
    public void softDelete(AuthenticatedUser caller, UUID id) {
        locks.withLock(id, () -> {
            EditSnapshot snapshot = tx.execute(status -> {
                Order order = requireEditableOrder(caller, id);
                return new EditSnapshot(order.getVersion(), order.getObservations(), order.getItems().stream()
                        .map(i -> new LineState(i.getId(), i.getProductId(), i.getQuantity())).toList());
            });
            List<ReservationLine> previous = snapshot.lines().stream()
                    .map(l -> new ReservationLine(l.productId(), l.quantity())).toList();

            try {
                productsClient.release(id);
            } catch (UpstreamUnavailableException ex) {
                // The answer was lost, so the release may have been applied even though the order is kept.
                restoreQuietly(id, previous);
                throw ex;
            }

            try {
                tx.executeWithoutResult(status -> {
                    Order order = requireEditableOrder(caller, id);
                    if (!order.getVersion().equals(snapshot.version())) {
                        throw new ObjectOptimisticLockingFailureException(Order.class, id);
                    }
                    order.setDeletedAt(Instant.now());
                    order.setUpdatedBy(caller.userId());
                    order.touch();
                    repository.saveAndFlush(order);
                });
            } catch (RuntimeException ex) {
                log.error("Deleting order {} failed after releasing its stock, restoring the reservation", id, ex);
                restoreQuietly(id, previous);
                if (ex instanceof BussinessException) {
                    throw ex;
                }
                throw translateDatabaseFailure(ex, HttpStatus.CONFLICT);
            }
            AuditLog.orderDeleted(caller.userId(), id);
            return null;
        });
    }


    //FUNCIONES AUXILIARES
    private void requirePendingCapacity(UUID ownerId) {
        if (repository.countByUserIdAndStatusAndDeletedAtIsNull(ownerId, OrderStatus.PENDING)
                >= limits.maxPendingPerClient()) {
            throw new PendingOrderLimitException(limits.maxPendingPerClient());
        }
    }

    private UserDirectoryEntry requireActiveClient(UUID userId) {
        UserDirectoryEntry user = usersClient.find(userId).orElse(null);
        if (user == null || !user.active() || !user.hasRole(CLIENT_ROLE)) {
            throw new BussinessException(HttpStatus.FORBIDDEN, "El usuario no puede crear órdenes");
        }
        return user;
    }

    private void reserveStock(Order order) {
        List<ReservationLine> lines = order.getItems().stream()
                .map(i -> new ReservationLine(i.getProductId(), i.getQuantity()))
                .toList();
        try {
            productsClient.reserve(order.getId(), lines);
        } catch (UpstreamUnavailableException ex) {
            // The answer was lost, so the reservation may or may not have been applied.
            releaseQuietly(order.getId());
            throw ex;
        }
    }

    private void releaseQuietly(UUID orderId) {
        try {
            productsClient.release(orderId);
        } catch (RuntimeException ex) {
            log.error("Could not release the stock reservation of order {}", orderId, ex);
        }
    }

    private static final Map<OrderStatus, Set<OrderStatus>> TRANSITIONS = Map.of(
            OrderStatus.PENDING, Set.of(OrderStatus.CONFIRMED, OrderStatus.CANCELLED),
            OrderStatus.CONFIRMED, Set.of(OrderStatus.COMPLETED, OrderStatus.CANCELLED),
            OrderStatus.COMPLETED, Set.of(),
            OrderStatus.CANCELLED, Set.of());

    private static void requireValidTransition(OrderStatus from, OrderStatus to) {
        if (!TRANSITIONS.getOrDefault(from, Set.of()).contains(to)) {
            throw new BussinessException(HttpStatus.CONFLICT, "Transición de estado no permitida");
        }
    }

    /**
     * A known database rule violation becomes a client error; any other failure is returned unchanged so the
     * exception handler decides (an optimistic lock failure is a 409, the rest a generic 500).
     */
    private static RuntimeException translateDatabaseFailure(RuntimeException failure, HttpStatus signalStatus) {
        return DatabaseRules.translate(failure, signalStatus).<RuntimeException>map(ex -> ex).orElse(failure);
    }

    private static boolean canSeeEveryOrder(AuthenticatedUser caller) {
        return caller.hasRole("OPERADOR") || caller.hasRole("ADMIN");
    }

    private Order requireOrder(UUID id) {
        return repository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new BussinessException(HttpStatus.NOT_FOUND, "Orden no encontrada"));
    }

    private void requirePending(Order order) {
        if (order.getStatus() != OrderStatus.PENDING) {
            throw new BussinessException(HttpStatus.CONFLICT, "Solo se permiten cambios en órdenes PENDING");
        }
    }

    private void validateDistinctProducts(List<CreateOrderItemRequest> inputs) {
        Set<UUID> seen = new HashSet<>();
        for (CreateOrderItemRequest input : inputs) {
            if (!seen.add(input.getProductId())) {
                throw new BussinessException(HttpStatus.CONFLICT,
                        "No se puede repetir productId dentro de una orden; aumente quantity");
            }
        }
    }

    private Map<UUID, ProductInfo> priceableProducts(List<UUID> requested) {
        Map<UUID, ProductInfo> found = new HashMap<>();
        for (ProductInfo product : productsClient.lookup(requested)) {
            found.put(product.productId(), product);
        }
        List<UUID> unavailable = requested.stream()
                .filter(id -> !found.containsKey(id) || !found.get(id).active())
                .toList();
        if (!unavailable.isEmpty()) {
            throw new ProductUnavailableException(unavailable);
        }
        return found;
    }

    private OrderItem newItem(CreateOrderItemRequest input, ProductInfo product) {
        OrderItem item = new OrderItem();
        item.setProductId(product.productId());
        item.setProductName(product.name());
        item.setProductSku(product.sku());
        item.setUnitPrice(product.unitPrice().setScale(2, RoundingMode.UNNECESSARY));
        item.setQuantity(input.getQuantity());
        item.setSubtotal(calculateLine(item.getUnitPrice(), item.getQuantity()));
        return item;
    }

    private BigDecimal calculateLine(BigDecimal price, int quantity) {
        BigDecimal subtotal = price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.UNNECESSARY);
        checkAmount(subtotal);
        return subtotal;
    }

    private void recalculate(Order order) {
        BigDecimal total = order.getItems().stream()
                .map(OrderItem::getSubtotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.UNNECESSARY);
        checkAmount(total);
        order.setTotal(total);
        order.touch();
    }

    private void checkAmount(BigDecimal amount) {
        if (amount.compareTo(MAX_AMOUNT) > 0) {
            throw new BussinessException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "El monto excede el máximo permitido DECIMAL(14,2)");
        }
    }

    //mapper
    private OrderResponse toResponse(Order order) {
        List<OrderItemResponse> items = order.getItems().stream()
                .map(i -> OrderItemResponse.builder()
                        .id(i.getId())
                        .productId(i.getProductId())
                        .productSku(i.getProductSku())
                        .productName(i.getProductName())
                        .unitPrice(i.getUnitPrice())
                        .quantity(i.getQuantity())
                        .subtotal(i.getSubtotal())
                        .build())
                .toList();
        return OrderResponse.builder()
                .id(order.getId())
                .userId(order.getUserId())
                .status(order.getStatus())
                .observations(order.getObservations())
                .total(order.getTotal())
                .version(order.getVersion())
                .createdAt(order.getCreatedAt())
                .updatedAt(order.getUpdatedAt())
                .items(items)
                .build();
    }

}
