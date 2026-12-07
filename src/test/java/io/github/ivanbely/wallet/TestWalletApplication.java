package io.github.ivanbely.wallet;

import org.springframework.boot.SpringApplication;

/** Runs the service locally against a throwaway PostgreSQL container: {@code ./mvnw spring-boot:test-run}. */
public class TestWalletApplication {

    public static void main(String[] args) {
        SpringApplication.from(WalletApplication::main).with(TestcontainersConfiguration.class).run(args);
    }
}
