package ec.edu.espe.order.client;

import java.util.UUID;

/**
 * One line of a stock reservation request (contract 4.2).
 */
public record ReservationLine(UUID productId, int quantity) {
}
