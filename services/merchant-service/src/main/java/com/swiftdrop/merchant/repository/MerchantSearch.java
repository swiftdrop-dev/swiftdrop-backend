package com.swiftdrop.merchant.repository;

import com.swiftdrop.merchant.entity.Merchant;
import com.swiftdrop.merchant.entity.MerchantContact;
import com.swiftdrop.merchant.entity.enums.MerchantStatus;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Subquery;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Admin search over every merchant (not one page): status, and text in business name, registration number or a contact email. */
public final class MerchantSearch {

    private MerchantSearch() {
    }

    public static Specification<Merchant> of(MerchantStatus status, String text) {
        return (root, query, cb) -> {
            List<Predicate> where = new ArrayList<>();
            if (status != null) {
                where.add(cb.equal(root.get("status"), status));
            }
            String q = text == null ? "" : text.trim().toLowerCase(Locale.ROOT);
            if (!q.isEmpty()) {
                String pattern = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
                Subquery<Integer> byEmail = query.subquery(Integer.class);
                var contact = byEmail.from(MerchantContact.class);
                byEmail.select(cb.literal(1)).where(
                        cb.equal(contact.get("merchant"), root),
                        cb.like(cb.lower(contact.get("email")), pattern, '\\'));
                where.add(cb.or(
                        cb.like(cb.lower(root.get("businessName")), pattern, '\\'),
                        cb.like(cb.lower(root.get("registrationNumber")), pattern, '\\'),
                        cb.exists(byEmail)));
            }
            return cb.and(where.toArray(Predicate[]::new));
        };
    }
}
