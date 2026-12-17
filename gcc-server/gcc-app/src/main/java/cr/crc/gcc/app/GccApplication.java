package cr.crc.gcc.app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * GCC 网格管控中心核心控制面启动入口。
 */
@SpringBootApplication(scanBasePackages = "cr.crc.gcc")
public class GccApplication {

    public static void main(String[] args) {
        SpringApplication.run(GccApplication.class, args);
    }
}
