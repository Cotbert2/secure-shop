package ec.edu.espe.order.controller;

import ec.edu.espe.order.dto.CreateOrderRequest;
import ec.edu.espe.order.dto.OrderResponse;
import ec.edu.espe.order.dto.UpdateOrderStatusRequest;
import ec.edu.espe.order.security.AuthenticatedUser;
import ec.edu.espe.order.service.OrderService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
public class OrderController {
    private final OrderService service;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse create(@AuthenticationPrincipal AuthenticatedUser caller,
                                @Valid @RequestBody CreateOrderRequest request) {
        return service.create(caller.userId(), request);
    }

    @GetMapping
    public Page<OrderResponse> findAll(@AuthenticationPrincipal AuthenticatedUser caller,
                                       @PageableDefault(size = 20, sort = "createdAt",
            direction = Sort.Direction.DESC) Pageable pageable) {
        return service.findAll(caller, pageable);
    }

    @PatchMapping("/{id}/status")
    public OrderResponse changeStatus(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable UUID id,
                                      @Valid @RequestBody UpdateOrderStatusRequest request) {
        return service.changeStatus(caller, id, request);
    }

    @GetMapping("/{id}")
    public OrderResponse findById(@AuthenticationPrincipal AuthenticatedUser caller, @PathVariable UUID id) {
        return service.findById(caller, id);
    }
}
