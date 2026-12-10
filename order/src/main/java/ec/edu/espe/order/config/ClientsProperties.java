package ec.edu.espe.order.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings of the outbound HTTP clients. Values come from environment variables through application.yaml.
 */
@ConfigurationProperties(prefix = "orders.clients")
public record ClientsProperties(Upstream users, Upstream products) {

	public record Upstream(String baseUrl, String serviceToken, Duration connectTimeout, Duration readTimeout) {

		@Override
		public String toString() {
			return "Upstream[baseUrl=" + baseUrl + "]";
		}

	}

}
