package ec.edu.espe.order.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * A product as reported by the products service lookup (contract 4.1).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProductInfo(UUID productId, String sku, String name, BigDecimal unitPrice, Integer stock,
		boolean active) {
}
