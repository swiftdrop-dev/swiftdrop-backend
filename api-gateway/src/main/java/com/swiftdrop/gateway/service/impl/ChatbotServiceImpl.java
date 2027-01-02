package com.swiftdrop.gateway.service.impl;

import java.util.LinkedHashMap;
import java.util.Collections;
import com.swiftdrop.gateway.dto.response.ChatbotMessageResponse;
import com.swiftdrop.gateway.dto.response.ChatbotUsageResponse;
import com.swiftdrop.gateway.exception.RateLimitExceededException;
import com.swiftdrop.gateway.service.ChatbotService;
import com.fasterxml.jackson.databind.JsonNode;
import com.swiftdrop.gateway.service.GeminiService;
import com.swiftdrop.gateway.service.TrackingLookupService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class ChatbotServiceImpl implements ChatbotService {

    public static final String ASK_FOR_TRACKING_NUMBER =
            "I can check that for you. Please send your tracking number (for example SWF-2026-1A2B3C4D or SD-2026-10000).";
    static final String TRACKING_UNAVAILABLE =
            "I couldn't reach the tracking system just now. Please try again in a moment, or use the tracking page (/track).";
    // Seeded parcels use SD-2026-10000; booked parcels use SWF-2026-1A2B3C4D. Only letters, digits
    // and hyphens can match, so the value is safe to place in the tracking-service URL.
    private static final Pattern TRACKING_NUMBER =
            Pattern.compile("(?i)\\b(?:SD|SWF|SWD)-[0-9]{4}-[0-9A-Z]{4,12}\\b");
    private static final DateTimeFormatter TIME_FORMAT =
            DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH).withZone(ZoneId.of("Asia/Colombo"));

    private static final int MAX_TRACKED_CALLERS = 10_000;

    /** Messages allowed per quota key; 0 or less disables the limit. */
    @Value("${chatbot.free-limit:0}")
    private int freeLimit;

    private final GeminiService geminiService;
    private final TrackingLookupService trackingLookupService;
    // Process-local quota only. This is not a distributed rate limiter.
    // Bounded: once it is full, the caller seen longest ago is forgotten, so memory use stays flat.
    private final Map<String, Integer> usageByQuotaKey = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
                    return size() > MAX_TRACKED_CALLERS;
                }
            });

    public ChatbotServiceImpl(GeminiService geminiService, TrackingLookupService trackingLookupService) {
        this.geminiService = geminiService;
        this.trackingLookupService = trackingLookupService;
    }

    @Override
    public ChatbotMessageResponse processMessage(String quotaKey, String userMessage) {
        String key = requireQuotaKey(quotaKey);
        boolean limited = freeLimit > 0;
        int used = usageByQuotaKey.compute(key, (ignored, current) -> {
            int prior = current == null ? 0 : current;
            if (limited && prior >= freeLimit) {
                throw new RateLimitExceededException(
                        "You have reached your " + freeLimit + "-message free limit. Please try again later.",
                        freeLimit);
            }
            return prior + 1;
        });
        // Unlimited: totalLimit 0 and remainingUses -1.
        int remaining = limited ? Math.max(0, freeLimit - used) : -1;
        int total = limited ? freeLimit : 0;

        // Parcel questions never go to Gemini: answers come only from the public tracking data.
        Matcher trackingNumber = userMessage == null ? null : TRACKING_NUMBER.matcher(userMessage);
        if (trackingNumber != null && trackingNumber.find()) {
            String reply = describeTracking(trackingNumber.group().toUpperCase(Locale.ROOT));
            return new ChatbotMessageResponse(reply, remaining, total);
        }
        if (isParcelSpecificRequest(userMessage)) {
            return new ChatbotMessageResponse(ASK_FOR_TRACKING_NUMBER, remaining, total);
        }

        Optional<String> geminiReply = geminiService.generateResponse(userMessage);
        String reply = geminiReply.orElseGet(() -> generateDomainResponse(userMessage));
        return new ChatbotMessageResponse(reply, remaining, total);
    }

    @Override
    public ChatbotUsageResponse getUsage(String quotaKey) {
        String key = requireQuotaKey(quotaKey);
        int used = usageByQuotaKey.getOrDefault(key, 0);
        if (freeLimit <= 0) {
            return new ChatbotUsageResponse(used, -1, 0, false);
        }
        int remaining = Math.max(0, freeLimit - used);
        return new ChatbotUsageResponse(used, remaining, freeLimit, used >= freeLimit);
    }

    private String describeTracking(String trackingNumber) {
        TrackingLookupService.Result result = trackingLookupService.lookup(trackingNumber);
        if (result.outcome() == TrackingLookupService.Outcome.UNAVAILABLE) {
            return TRACKING_UNAVAILABLE;
        }
        if (result.outcome() == TrackingLookupService.Outcome.NOT_FOUND || result.tracking() == null) {
            return "I couldn't find a parcel with tracking number " + trackingNumber
                    + ". Please check the number and try again.";
        }

        JsonNode tracking = result.tracking();
        StringBuilder reply = new StringBuilder("📦 Parcel ").append(trackingNumber).append('\n')
                .append("Status: ").append(friendlyStatus(tracking.path("currentStatus").asText("")));

        JsonNode timeline = tracking.path("timeline");
        if (timeline.isArray() && !timeline.isEmpty()) {
            JsonNode latest = timeline.get(timeline.size() - 1);
            String title = latest.path("title").asText("");
            String location = latest.path("location").asText("");
            String when = formatTime(latest.path("timestamp").asText(""));
            if (!title.isBlank()) {
                reply.append("\nLatest update: ").append(title);
                if (!location.isBlank()) reply.append(" (").append(location).append(')');
                if (!when.isBlank()) reply.append(" on ").append(when);
            }
        } else {
            String when = formatTime(tracking.path("latestUpdate").asText(""));
            if (!when.isBlank()) reply.append("\nLast updated: ").append(when);
        }
        reply.append("\n\nFor live updates, open the tracking page (/track).");
        return reply.toString();
    }

    private static String friendlyStatus(String status) {
        return switch (status.toUpperCase(Locale.ROOT)) {
            case "CREATED", "BOOKED", "PENDING" -> "Booked, waiting for a courier";
            case "ASSIGNED" -> "Courier assigned";
            case "PICKED_UP" -> "Picked up by the courier";
            case "IN_TRANSIT" -> "In transit";
            case "OUT_FOR_DELIVERY" -> "Out for delivery";
            case "DELIVERED" -> "Delivered ✅";
            case "FAILED", "DELIVERY_FAILED" -> "Delivery attempt failed";
            case "RETURNED" -> "Returned to sender";
            case "CANCELLED" -> "Cancelled";
            case "" -> "Unknown";
            default -> status.replace('_', ' ').toLowerCase(Locale.ROOT);
        };
    }

    private static String formatTime(String isoInstant) {
        if (isoInstant == null || isoInstant.isBlank()) return "";
        try {
            return TIME_FORMAT.format(Instant.parse(isoInstant));
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    public void resetUsage(String quotaKey) {
        if (quotaKey != null && !quotaKey.isBlank()) {
            usageByQuotaKey.remove(quotaKey);
        }
    }

    private static String requireQuotaKey(String quotaKey) {
        if (quotaKey == null || quotaKey.isBlank()) {
            throw new IllegalArgumentException("A server-derived chatbot quota key is required");
        }
        return quotaKey;
    }

    private static boolean isParcelSpecificRequest(String message) {
        if (message == null) return false;
        String normalized = message.toLowerCase(Locale.ROOT);
        return normalized.contains("my parcel")
                || normalized.contains("my package")
                || normalized.contains("my shipment")
                || normalized.contains("my order")
                || normalized.contains("parcel status")
                || normalized.contains("shipment status")
                || normalized.contains("where is my");
    }

    private static String generateDomainResponse(String userMessage) {
        if (userMessage == null || userMessage.trim().isEmpty()) {
            return "How can I help you with SwiftDrop today?";
        }
        String msg = userMessage.toLowerCase(Locale.ROOT).trim();
        if (msg.matches(".*\\b(hi|hello|hey|good\\s*morning|good\\s*afternoon|good\\s*evening)\\b.*")) {
            return "Hello! I'm SwiftBot, your SwiftDrop assistant. I can help with general delivery information. How can I help?";
        }
        if (msg.contains("track") || msg.contains("where is") || msg.contains("status")) {
            return ASK_FOR_TRACKING_NUMBER;
        }
        if (msg.contains("book") || msg.contains("send parcel") || msg.contains("create parcel") || msg.contains("order")) {
            return "Customers can book a parcel from the dashboard. Merchants can use the merchant booking tools.";
        }
        if (msg.contains("price") || msg.contains("cost") || msg.contains("rate") || msg.contains("fee") || msg.contains("how much")) {
            return "Delivery rates depend on route, parcel size and service options. Use the booking page for an estimate.";
        }
        if (msg.contains("how long") || msg.contains("time") || msg.contains("fast") || msg.contains("duration") || msg.contains("same day")) {
            return "Delivery times depend on the route and service selected. The booking page shows the estimate for your shipment.";
        }
        if (msg.contains("courier") || msg.contains("driver") || msg.contains("rider")) {
            return "Courier assignment and delivery updates are available in the authenticated shipment view.";
        }
        if (msg.contains("contact") || msg.contains("support") || msg.contains("help") || msg.contains("call") || msg.contains("phone")) {
            return "Please use the support contact details listed in the SwiftDrop application.";
        }
        return "I'm SwiftBot. I can help with general information about bookings, delivery estimates and support.";
    }
}
