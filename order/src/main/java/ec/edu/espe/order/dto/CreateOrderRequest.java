package ec.edu.espe.order.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;


import java.util.List;

@Setter
@Getter
@NoArgsConstructor
public class CreateOrderRequest {

    @Size(max = 500)
    private String observations;

    @NotEmpty
    @Size(max = 100)
    private List<@Valid CreateOrderItemRequest> items;
}
