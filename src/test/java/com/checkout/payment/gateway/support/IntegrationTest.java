package com.checkout.payment.gateway.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.wiremock.spring.ConfigureWireMock;
import org.wiremock.spring.EnableWireMock;

@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Tag("integration")
@SpringBootTest
@Import({PostgresContainerConfiguration.class, FixedClockConfiguration.class,
    PaymentsTable.class})
@EnableWireMock(@ConfigureWireMock(name = "bank", baseUrlProperties = "gateway.bank.base-url"))
public @interface IntegrationTest {
}
