-- =============================================================================
-- SwiftDrop Dispatch Service
-- Database: dispatcherdb
-- Version: V5
-- Description: Seeds one dispatch zone per pricing zone (pricing-service V1: ZONE_WP_COLOMBO, ZONE_WP_SUBURB,
--              ZONE_CP_KANDY, ZONE_SP_GALLE), so a fresh database matches bookings without a map pin to the
--              couriers inside their zone with no manual step (D13).
--
--              Each circle covers every district its pricing zone prices (merchant-service ServiceZones and the
--              booking form map the 25 districts onto these four codes): the smallest circle around the zone's
--              district capitals, plus a margin for the districts' extent. ZONE_CP_KANDY prices 18 districts from
--              Jaffna to Monaragala, so its circle is large; bookings with a pin are matched by distance instead.
--
--              Existing rows are kept (ON CONFLICT DO NOTHING): a zone an admin has already created or adjusted
--              is not overwritten.
-- =============================================================================

INSERT INTO dispatch_zones (zone_code, zone_name, description, center_latitude, center_longitude, radius_km, is_active)
VALUES
    ('ZONE_WP_COLOMBO', 'Western Province (Colombo)',
     'Colombo district', 6.9271000, 79.8612000, 40.00, TRUE),
    ('ZONE_WP_SUBURB', 'Western Province (Gampaha/Kalutara)',
     'Gampaha and Kalutara districts', 6.8400000, 79.9600000, 60.00, TRUE),
    ('ZONE_CP_KANDY', 'Central Province (Kandy) and the rest of the island',
     'Kandy, Matale, Nuwara Eliya, Kurunegala, Kegalle, Anuradhapura, Polonnaruwa, Badulla, Monaragala, Jaffna, '
         || 'Kilinochchi, Mannar, Vavuniya, Mullaitivu, Batticaloa, Ampara, Trincomalee and Puttalam districts',
     8.2900000, 80.7400000, 200.00, TRUE),
    ('ZONE_SP_GALLE', 'Southern Province (Galle)',
     'Galle, Matara, Hambantota and Ratnapura districts', 6.2700000, 80.6600000, 90.00, TRUE)
ON CONFLICT (zone_code) DO NOTHING;
