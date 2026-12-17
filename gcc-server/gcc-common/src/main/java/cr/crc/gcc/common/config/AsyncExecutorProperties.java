package cr.crc.gcc.common.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 隔离异步线程池参数配置（支持按压测环境动态覆盖）。
 */
@Data
@ConfigurationProperties(prefix = "gcc.async")
public class AsyncExecutorProperties {

    private PoolProperties adapter = new PoolProperties(8, 32, 200, 60, "gcc-adapter-");
    private PoolProperties eccReport = new PoolProperties(4, 16, 500, 60, "gcc-ecc-report-");
    private PoolProperties ssePush = new PoolProperties(4, 16, 1000, 60, "gcc-sse-push-");

    @Data
    public static class PoolProperties {
        private int corePoolSize;
        private int maxPoolSize;
        private int queueCapacity;
        private int keepAliveSeconds;
        private String threadNamePrefix;

        public PoolProperties() {
        }

        public PoolProperties(int corePoolSize, int maxPoolSize, int queueCapacity, int keepAliveSeconds, String threadNamePrefix) {
            this.corePoolSize = corePoolSize;
            this.maxPoolSize = maxPoolSize;
            this.queueCapacity = queueCapacity;
            this.keepAliveSeconds = keepAliveSeconds;
            this.threadNamePrefix = threadNamePrefix;
        }
    }
}
