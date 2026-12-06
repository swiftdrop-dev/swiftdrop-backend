package com.swiftdrop.merchant.repository;

import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantContact;
import com.swiftdrop.merchant.entity.enums.BusinessType;
import com.swiftdrop.merchant.entity.enums.MerchantStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** D38: the admin review list is searched on the server, across every merchant, not within the first page. */
@DataJpaTest
class MerchantSearchTest {

    @Autowired
    MerchantRepository repository;

    private final Instant start = Instant.parse("2026-01-01T00:00:00Z");

    @BeforeEach
    void sixtyPendingApplications() {
        for (int i = 0; i < 60; i++) {
            Merchant m = new Merchant();
            m.setUserId(UUID.randomUUID());
            m.setBusinessName(i == 0 ? "Oldest Spice Traders" : "Shop " + i);
            m.setRegistrationNumber(i == 1 ? "PV-OLD-0001" : "PV-" + i);
            m.setBusinessType(BusinessType.INDIVIDUAL);
            m.setStatus(i == 59 ? MerchantStatus.APPROVED : MerchantStatus.SUBMITTED);
            m.setCreatedAt(start.plusSeconds(i));
            MerchantContact c = new MerchantContact();
            c.setName("Owner " + i);
            c.setPhone("077000" + i);
            c.setEmail(i == 2 ? "Finance@Tea-Hills.lk" : "owner" + i + "@example.lk");
            m.addContact(c);
            repository.save(m);
        }
    }

    private Page<Merchant> search(MerchantStatus status, String q, int size) {
        return repository.findAll(MerchantSearch.of(status, q),
                PageRequest.of(0, size, Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    @Test
    void findsAnApplicationBeyondTheFirstPageByBusinessName() {
        Page<Merchant> page = search(MerchantStatus.SUBMITTED, "  oldest SPICE ", 50);
        assertThat(page.getContent()).extracting(Merchant::getBusinessName).containsExactly("Oldest Spice Traders");
    }

    @Test
    void findsByRegistrationNumberAndByContactEmail() {
        assertThat(search(null, "pv-old", 50).getContent()).extracting(Merchant::getRegistrationNumber).containsExactly("PV-OLD-0001");
        assertThat(search(null, "finance@tea-hills", 50).getContent()).extracting(Merchant::getBusinessName).containsExactly("Shop 2");
    }

    @Test
    void statusFilterAppliesWithAndWithoutText() {
        assertThat(search(MerchantStatus.SUBMITTED, null, 100).getTotalElements()).isEqualTo(59);
        assertThat(search(MerchantStatus.APPROVED, "shop", 100).getContent()).extracting(Merchant::getBusinessName).containsExactly("Shop 59");
    }

    @Test
    void newestFirstAndLikeWildcardsAreLiteral() {
        assertThat(search(MerchantStatus.SUBMITTED, null, 1).getContent().get(0).getBusinessName()).isEqualTo("Shop 58");
        assertThat(search(null, "%", 100).getTotalElements()).isZero();
        assertThat(search(null, "_", 100).getTotalElements()).isZero();
    }
}
