package cr.crc.gcc.common.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 隔离的有界异步线程池配置（对齐 docs/01 第四章 4.4 节）：
 * - adapterTaskExecutor: 南向 Vendor Adapter / Python 执行器调用
 * - eccReportTaskExecutor: ECC 北向上报与断网补报
 * - ssePushTaskExecutor: SSE 实时日志与告警推流（背压降级丢弃而非阻塞 Web 主线程）
 */
@EnableAsync
@Configuration
@EnableConfigurationProperties(AsyncExecutorProperties.class)
public class AsyncExecutorConfig {

    private static final Logger log = LoggerFactory.getLogger(AsyncExecutorConfig.class);

    @Bean(name = "adapterTaskExecutor")
    public ThreadPoolTaskExecutor adapterTaskExecutor(AsyncExecutorProperties properties) {
        return buildExecutor(properties.getAdapter(), new ThreadPoolExecutor.CallerRunsPolicy());
    }

    @Bean(name = "eccReportTaskExecutor")
    public ThreadPoolTaskExecutor eccReportTaskExecutor(AsyncExecutorProperties properties) {
        return buildExecutor(properties.getEccReport(), new ThreadPoolExecutor.CallerRunsPolicy());
    }

    @Bean(name = "ssePushTaskExecutor")
    public ThreadPoolTaskExecutor ssePushTaskExecutor(AsyncExecutorProperties properties) {
        RejectedExecutionHandler dropWithWarn = (runnable, executor) ->
                log.warn("SSE push queue saturated [active={}, queued={}], dropping push event",
                        executor.getActiveCount(), executor.getQueue().size());
        return buildExecutor(properties.getSsePush(), dropWithWarn);
    }

    private ThreadPoolTaskExecutor buildExecutor(AsyncExecutorProperties.PoolProperties cfg,
                                                 RejectedExecutionHandler rejectedHandler) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(cfg.getCorePoolSize());
        executor.setMaxPoolSize(cfg.getMaxPoolSize());
        executor.setQueueCapacity(cfg.getQueueCapacity());
        executor.setKeepAliveSeconds(cfg.getKeepAliveSeconds());
        executor.setThreadNamePrefix(cfg.getThreadNamePrefix());
        executor.setRejectedExecutionHandler(rejectedHandler);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        executor.initialize();
        return executor;
    }
}
