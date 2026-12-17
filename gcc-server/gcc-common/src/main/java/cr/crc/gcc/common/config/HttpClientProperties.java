package cr.crc.gcc.common.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Apache HttpClient 5 连接池配置参数。
 */
@Data
@ConfigurationProperties(prefix = "gcc.http")
public class HttpClientProperties {

    private int maxTotal = 200;
    private int defaultMaxPerRoute = 50;
    private int connectTimeoutMs = 3000;
    private int connectionRequestTimeoutMs = 2000;
    private int responseTimeoutMs = 10000;
    private int validateAfterInactivitySeconds = 30;
    private int evictIdleSeconds = 60;
}
