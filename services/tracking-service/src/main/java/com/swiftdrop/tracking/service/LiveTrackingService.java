package com.swiftdrop.tracking.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.swiftdrop.tracking.dto.response.CustomerTrackingResponse;
import com.swiftdrop.tracking.dto.response.LiveTrackingSnapshot;
import com.swiftdrop.tracking.dto.response.PublicTrackingResponse;
import com.swiftdrop.tracking.entity.ParcelTrackingState;
import com.swiftdrop.tracking.repository.ParcelTrackingStateRepository;

//Builds the initial snapshot sent on each live stream. Authorization is enforced by the query service
@Service
public class LiveTrackingService {

    private final TrackingQueryService trackingQueryService;
    private final ParcelTrackingStateRepository stateRepository;
    private final CourierLocationService courierLocationService;

    public LiveTrackingService(TrackingQueryService trackingQueryService,
                               ParcelTrackingStateRepository stateRepository,
                               CourierLocationService courierLocationService) {
        this.trackingQueryService = trackingQueryService;
        this.stateRepository = stateRepository;
        this.courierLocationService = courierLocationService;
    }

    @Transactional(readOnly = true)
    public LiveTrackingSnapshot ownerSnapshot(String trackingNumber, String userId, String userRoles) {
        // Throws 401/403/404 before any location is looked up.
        CustomerTrackingResponse tracking = trackingQueryService.getCustomerTracking(trackingNumber, userId, userRoles);
        ParcelTrackingState state = stateRepository.findById(trackingNumber).orElse(null);
        boolean sharing = state != null && state.isSharingLocation();
        return new LiveTrackingSnapshot(
                tracking,
                sharing,
                courierLocationService.findShareableLocation(state).orElse(null));
    }

    @Transactional(readOnly = true)
    public PublicTrackingResponse publicSnapshot(String trackingNumber) {
        return trackingQueryService.getPublicTracking(trackingNumber);
    }
}
