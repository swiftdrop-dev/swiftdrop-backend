package com.swiftdrop.courier.db;

import com.swiftdrop.courier.entity.Courier;
import com.swiftdrop.courier.repository.CourierRepository;
import com.swiftdrop.courier.service.CourierService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Hibernate validates the courier mapping against a disposable copy of the existing schema.
 */
@SpringBootTest
@Transactional
class CourierSchemaCompatibilityTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> CourierPostgres.URL);
        registry.add("spring.datasource.username", CourierPostgres::username);
        registry.add("spring.datasource.password", CourierPostgres::password);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("swiftdrop.migration.mode", () -> "local");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.PostgreSQLDialect");
    }

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private CourierRepository courierRepository;

    @Autowired
    private CourierService courierService;

    @Test
    void validatesNumericRatingAndReadsExistingValuesWithoutRounding() {
        Object[] column = (Object[]) entityManager.createNativeQuery("""
                SELECT data_type, numeric_precision, numeric_scale
                FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'couriers' AND column_name = 'rating'
                """).getSingleResult();
        assertThat(column[0]).isEqualTo("numeric");
        assertThat(((Number) column[1]).intValue()).isEqualTo(3);
        assertThat(((Number) column[2]).intValue()).isEqualTo(2);

        entityManager.createNativeQuery("""
                INSERT INTO public.couriers (id, name, rating, is_available, deliveries_today, total_deliveries)
                VALUES ('cou_sql', 'Sql Courier', 4.67, true, 2, 20)
                """).executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.couriers (id, name, rating, is_available, deliveries_today, total_deliveries)
                VALUES ('cou_none', 'Unrated Courier', NULL, false, 0, 0)
                """).executeUpdate();
        entityManager.flush();
        entityManager.clear();

        Courier stored = courierRepository.findById("cou_sql").orElseThrow();
        assertThat(stored.getRating()).isEqualByComparingTo("4.67");
        assertThat(stored.getRating().scale()).isEqualTo(2);
        assertThat(courierService.getCourierById("cou_sql").id()).isEqualTo("cou_sql");
        assertThat(courierService.getCourierById("cou_sql").rating())
                .isEqualTo(new BigDecimal("4.67").doubleValue());
        assertThat(courierService.getCourierById("cou_none").rating()).isNull();

        var updated = courierService.updateAvailability("cou_sql", false);
        assertThat(updated.available()).isFalse();
        assertThat(updated.rating()).isEqualTo(new BigDecimal("4.67").doubleValue());
        entityManager.flush();
        entityManager.clear();
        assertThat(courierRepository.findById("cou_sql").orElseThrow().getRating())
                .isEqualByComparingTo("4.67");
    }

    @Test
    void persistsAScaleTwoRatingAndReturnsItAsAnApiNumber() {
        Courier courier = new Courier("cou_new", "New Courier", "new@example.com", "0700000000",
                "motorcycle", "ABC-9999", new BigDecimal("4.25"), true, 1, 4);
        courierRepository.saveAndFlush(courier);
        entityManager.clear();

        Courier loaded = courierRepository.findById("cou_new").orElseThrow();
        assertThat(loaded.getRating()).isEqualByComparingTo("4.25");
        assertThat(loaded.getRating().scale()).isEqualTo(2);
        assertThat(courierService.getCourierById("cou_new").rating()).isEqualTo(4.25d);
        assertThat(text("SELECT rating::text FROM public.couriers WHERE id = 'cou_new'")).isEqualTo("4.25");
        assertThat(text("SELECT pg_typeof(rating)::text FROM public.couriers WHERE id = 'cou_new'")).isEqualTo("numeric");
    }

    private String text(String sql) {
        Object value = entityManager.createNativeQuery(sql).getSingleResult();
        return value == null ? null : value.toString();
    }
}
