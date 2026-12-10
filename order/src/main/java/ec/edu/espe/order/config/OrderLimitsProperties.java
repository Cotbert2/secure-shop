package ec.edu.espe.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Business limits of the orders API.
 *
 * @param maxPendingPerClient how many PENDING orders (not soft-deleted) one client may hold at the same time; it
 *                            bounds how much stock a single client can keep reserved
 */
@ConfigurationProperties(prefix = "orders.limits")
public record OrderLimitsProperties(@DefaultValue("5") int maxPendingPerClient) {
}
