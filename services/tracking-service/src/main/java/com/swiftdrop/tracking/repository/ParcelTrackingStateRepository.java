package com.swiftdrop.tracking.repository;

import com.swiftdrop.tracking.entity.ParcelTrackingState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface ParcelTrackingStateRepository extends JpaRepository<ParcelTrackingState, String> {

    List<ParcelTrackingState> findByCourierIdAndStatusIn(String courierId, Collection<String> statuses);

    boolean existsByCourierIdAndStatusIn(String courierId, Collection<String> statuses);
}
