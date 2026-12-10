package ec.edu.espe.order.service;

import ec.edu.espe.order.dto.*;
import ec.edu.espe.order.security.AuthenticatedUser;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.util.UUID;

public interface OrderService {
    OrderResponse create(UUID ownerId, CreateOrderRequest request);
    Page<OrderResponse> findAll(AuthenticatedUser caller, Pageable pageable);
    OrderResponse findById(AuthenticatedUser caller, UUID id);
    OrderResponse replace(AuthenticatedUser caller, UUID id, ReplaceOrderRequest request);
    OrderResponse changeStatus(AuthenticatedUser caller, UUID id, UpdateOrderStatusRequest request);
    OrderResponse addItem(AuthenticatedUser caller, UUID orderId, CreateOrderItemRequest request);
    OrderResponse changeItemQuantity(AuthenticatedUser caller, UUID orderId, UUID itemId,
                                     UpdateItemQuantityRequest request);
    OrderResponse removeItem(AuthenticatedUser caller, UUID orderId, UUID itemId);
    void softDelete(AuthenticatedUser caller, UUID id);
    //completar estudiantes :) x bonificación
}
