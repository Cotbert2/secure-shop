package ec.edu.espe.order.service.impl;

import ec.edu.espe.order.client.ProductInfo;
import ec.edu.espe.order.client.ProductsClient;
import ec.edu.espe.order.client.ReservationLine;
import ec.edu.espe.order.client.UpstreamUnavailableException;
import ec.edu.espe.order.dto.*;
import ec.edu.espe.order.entity.Order;
import ec.edu.espe.order.entity.OrderItem;
import ec.edu.espe.order.entity.OrderStatus;
import ec.edu.espe.order.exception.BussinessException;
import ec.edu.espe.order.exception.ProductUnavailableException;
import ec.edu.espe.order.repository.OrderRepository;
import ec.edu.espe.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderServiceImpl implements OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderServiceImpl.class);

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999999.99");
    private final OrderRepository repository;
    private final ProductsClient productsClient;

    @Override
    public OrderResponse create(UUID ownerId, CreateOrderRequest request) {

        validateDistinctProducts(request.getItems());

        Order order = new Order();
        // The id is assigned here so the stock reservation can be keyed by it before the order is persisted.
        // The null @Version keeps Spring Data treating the entity as new.
        order.setId(UUID.randomUUID());

        order.setUserId(ownerId);
        order.setObservations(request.getObservations());

        Map<UUID, ProductInfo> catalog = priceableProducts(request.getItems());

        for (CreateOrderItemRequest item : request.getItems()) {
            OrderItem orderItem = newItem(item, catalog.get(item.getProductId()));
            order.addItem(orderItem);
        }

        recalculate(order);

        reserveStock(order);

        Order savedOrder;
        try {
            // No outer transaction: save() opens its own short one and commit failures surface here.
            savedOrder = repository.save(order);
        } catch (RuntimeException ex) {
            log.error("Persisting order {} failed, releasing its stock reservation", order.getId(), ex);
            releaseQuietly(order.getId());
            throw new BussinessException(HttpStatus.INTERNAL_SERVER_ERROR, "Error interno al crear la orden");
        }

        return toResponse(savedOrder);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<OrderResponse> findAll(Pageable pageable) {
        return repository.findByDeletedAtIsNull(pageable).map(this::toResponse);
    }

    @Override
    public Page<OrderResponse> findByUser(UUID userId, Pageable pageable) {
        return null;
    }

    @Override
    public OrderResponse findById(UUID id) {
        return null;
    }

    @Override
    public OrderResponse replace(UUID id, ReplaceOrderRequest request) {
        return null;
    }

    @Override
    public OrderResponse changeStatus(UUID id, UpdateOrderStatusRequest request) {
        return null;
    }

    @Override
    public OrderResponse addItem(UUID orderId, CreateOrderItemRequest request) {
        return null;
    }

    @Override
    public OrderResponse changeItemQuantity(UUID orderId, UUID itemId, UpdateItemQuantityRequest request) {
        return null;
    }

    @Override
    public OrderResponse removeItem(UUID orderId, UUID itemId) {
        return null;
    }

    @Override
    public void softDelete(UUID id) {

    }


    //FUNCIONES AUXILIARES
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

    private Order requireOrder(UUID id) {
        return repository.findByIdAndDeletedAtIsNull(id)
                .orElseThrow(() -> new BussinessException(HttpStatus.NOT_FOUND, "Orden no encontrada"));
    }

    private OrderItem requireItem(Order order, UUID itemId) {
        return order.getItems().stream().filter(i -> itemId.equals(i.getId())).findFirst()
                .orElseThrow(() -> new BussinessException(HttpStatus.NOT_FOUND,
                        "El ítem no pertenece a la orden"));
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

    private Map<UUID, ProductInfo> priceableProducts(List<CreateOrderItemRequest> inputs) {
        List<UUID> requested = inputs.stream().map(CreateOrderItemRequest::getProductId).toList();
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
