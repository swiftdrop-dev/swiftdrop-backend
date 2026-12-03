package com.swiftdrop.tracking.dto.response;

/**
 * @param stored            whether the position was kept (false when stale, out of order, or no active delivery)
 * @param sharedWithParcels number of parcels whose owners receive this position
 */
public record CourierLocationUpdateResponse(boolean stored, int sharedWithParcels) {
}
