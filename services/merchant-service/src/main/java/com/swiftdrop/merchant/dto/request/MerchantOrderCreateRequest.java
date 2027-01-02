package com.swiftdrop.merchant.dto.request;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.DecimalMax;
import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Size;
import java.util.ArrayList;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public class MerchantOrderCreateRequest {

    @JsonAlias({"reference", "orderRef", "merchant_order_ref"})
    private String merchantOrderRef;

    @Valid
    private MerchantRecipientRequest recipient;

    /** Required (or recipient.email): the parcel's delivery code is emailed here. */
    @JsonAlias({"recipient_email", "receiverEmail"})
    @Email(message = "Recipient email must be a valid email address")
    @Size(max = 254, message = "Recipient email must be at most 254 characters")
    private String recipientEmail;

    @JsonAlias({"recipient_name", "receiverName"})
    private String recipientName;

    @JsonAlias({"recipient_phone", "receiverPhone"})
    private String recipientPhone;

    @JsonAlias({"pickup_address", "senderAddress"})
    private MerchantOrderAddressRequest pickupAddress;

    @JsonAlias({"pickupAddressString", "pickup_address_text"})
    private String pickupAddressText;

    @JsonAlias({"delivery_address", "destinationAddress"})
    private MerchantOrderAddressRequest deliveryAddress;

    @JsonAlias({"deliveryAddressString", "delivery_address_text"})
    private String deliveryAddressText;

    private String description;

    @NotNull(message = "Weight is required")
    @DecimalMin(value = "0.01", message = "Weight must be at least 0.01 kg")
    @JsonAlias({"weight", "weight_kg"})
    private BigDecimal weightKg;

    @JsonAlias({"parcelSize", "parcel_size"})
    private String size = "STANDARD";

    @JsonAlias({"declared_value", "value"})
    private BigDecimal declaredValue;

    @JsonAlias({"isFragile", "is_fragile"})
    private Boolean fragile = false;

    @JsonAlias({"instructions", "special_instructions"})
    private String specialInstructions;

    @JsonAlias({"payment_method", "paymentType"})
    private String paymentMethod = "COD";

    /** Cash the courier collects from the recipient for the merchant (LKR). Needs paymentMethod COD. */
    @DecimalMin(value = "0.01", message = "codAmount must be greater than zero")
    @DecimalMax(value = "1000000", message = "codAmount must be at most 1000000")
    @Digits(integer = 7, fraction = 2, message = "codAmount must have at most 2 decimal places")
    @JsonAlias("cod_amount")
    private BigDecimal codAmount;

    public MerchantOrderCreateRequest() {
    }

    public String getEffectiveRecipientName() {
        if (recipient != null && recipient.name() != null && !recipient.name().isBlank()) {
            return recipient.name().trim();
        }
        return blankToNull(recipientName);
    }

    public String getEffectiveRecipientPhone() {
        if (recipient != null && recipient.phone() != null && !recipient.phone().isBlank()) {
            return recipient.phone().trim();
        }
        return blankToNull(recipientPhone);
    }

    public String getEffectiveRecipientEmail() {
        if (recipient != null && recipient.email() != null && !recipient.email().isBlank()) {
            return recipient.email().trim();
        }
        return recipientEmail != null && !recipientEmail.isBlank() ? recipientEmail.trim() : null;
    }

    public String getRecipientEmail() {
        return recipientEmail;
    }

    public void setRecipientEmail(String recipientEmail) {
        this.recipientEmail = recipientEmail;
    }

    public String getEffectivePickupAddress() {
        if (pickupAddress != null) {
            String formatted = pickupAddress.toFormattedString();
            if (!formatted.isBlank()) return formatted;
        }
        return blankToNull(pickupAddressText);
    }

    public String getEffectiveDeliveryAddress() {
        if (deliveryAddress != null) {
            String formatted = deliveryAddress.toFormattedString();
            if (!formatted.isBlank()) return formatted;
        }
        return blankToNull(deliveryAddressText);
    }

    public String getEffectivePickupCity() {
        if (pickupAddress != null && pickupAddress.city() != null && !pickupAddress.city().isBlank()) {
            return pickupAddress.city().trim();
        }
        return null;
    }

    public String getEffectivePickupDistrict() {
        if (pickupAddress != null && pickupAddress.district() != null && !pickupAddress.district().isBlank()) {
            return pickupAddress.district().trim();
        }
        return null;
    }

    public String getEffectiveDeliveryCity() {
        if (deliveryAddress != null && deliveryAddress.city() != null && !deliveryAddress.city().isBlank()) {
            return deliveryAddress.city().trim();
        }
        return null;
    }

    public String getEffectiveDeliveryDistrict() {
        if (deliveryAddress != null && deliveryAddress.district() != null && !deliveryAddress.district().isBlank()) {
            return deliveryAddress.district().trim();
        }
        return null;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /**
     * What a new order is missing (D36): nothing is filled in for the merchant. The addresses must be structured
     * (street, city, district) because the district decides the price and the dispatch zone (D20).
     */
    public List<String> missingRequiredFields() {
        List<String> missing = new ArrayList<>();
        if (getEffectiveRecipientName() == null) missing.add("recipient.name (or recipientName)");
        if (getEffectiveRecipientPhone() == null) missing.add("recipient.phone (or recipientPhone)");
        addressGaps("pickupAddress", pickupAddress, pickupAddressText, missing);
        addressGaps("deliveryAddress", deliveryAddress, deliveryAddressText, missing);
        return missing;
    }

    private static void addressGaps(String field, MerchantOrderAddressRequest address, String text, List<String> missing) {
        if (address == null) {
            missing.add(field + " (street, city and district" + (text != null && !text.isBlank()
                    ? "; a text-only address cannot be priced or dispatched)" : ")"));
            return;
        }
        if (address.street() == null || address.street().isBlank()) missing.add(field + ".street");
        if (address.city() == null || address.city().isBlank()) missing.add(field + ".city");
        if (address.district() == null || address.district().isBlank()) missing.add(field + ".district");
    }

    public String getEffectiveSize() {
        if (size != null && !size.isBlank()) {
            return size.trim().toUpperCase();
        }
        return "STANDARD";
    }

    public String getEffectivePaymentMethod() {
        if (paymentMethod != null && !paymentMethod.isBlank()) {
            return paymentMethod.trim().toUpperCase();
        }
        return "COD";
    }

    public Boolean getEffectiveFragile() {
        return Boolean.TRUE.equals(fragile);
    }

    // Standard getters/setters
    public String getMerchantOrderRef() {
        return merchantOrderRef;
    }

    public void setMerchantOrderRef(String merchantOrderRef) {
        this.merchantOrderRef = merchantOrderRef;
    }

    public MerchantRecipientRequest getRecipient() {
        return recipient;
    }

    public void setRecipient(MerchantRecipientRequest recipient) {
        this.recipient = recipient;
    }

    public String getRecipientName() {
        return recipientName;
    }

    public void setRecipientName(String recipientName) {
        this.recipientName = recipientName;
    }

    public String getRecipientPhone() {
        return recipientPhone;
    }

    public void setRecipientPhone(String recipientPhone) {
        this.recipientPhone = recipientPhone;
    }

    public MerchantOrderAddressRequest getPickupAddress() {
        return pickupAddress;
    }

    public void setPickupAddress(MerchantOrderAddressRequest pickupAddress) {
        this.pickupAddress = pickupAddress;
    }

    public String getPickupAddressText() {
        return pickupAddressText;
    }

    public void setPickupAddressText(String pickupAddressText) {
        this.pickupAddressText = pickupAddressText;
    }

    public MerchantOrderAddressRequest getDeliveryAddress() {
        return deliveryAddress;
    }

    public void setDeliveryAddress(MerchantOrderAddressRequest deliveryAddress) {
        this.deliveryAddress = deliveryAddress;
    }

    public String getDeliveryAddressText() {
        return deliveryAddressText;
    }

    public void setDeliveryAddressText(String deliveryAddressText) {
        this.deliveryAddressText = deliveryAddressText;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public BigDecimal getWeightKg() {
        return weightKg;
    }

    public void setWeightKg(BigDecimal weightKg) {
        this.weightKg = weightKg;
    }

    public String getSize() {
        return size;
    }

    public void setSize(String size) {
        this.size = size;
    }

    public BigDecimal getDeclaredValue() {
        return declaredValue;
    }

    public void setDeclaredValue(BigDecimal declaredValue) {
        this.declaredValue = declaredValue;
    }

    public Boolean getFragile() {
        return fragile;
    }

    public void setFragile(Boolean fragile) {
        this.fragile = fragile;
    }

    public String getSpecialInstructions() {
        return specialInstructions;
    }

    public void setSpecialInstructions(String specialInstructions) {
        this.specialInstructions = specialInstructions;
    }

    public BigDecimal getCodAmount() {
        return codAmount;
    }

    public void setCodAmount(BigDecimal codAmount) {
        this.codAmount = codAmount;
    }

    public String getPaymentMethod() {
        return paymentMethod;
    }

    public void setPaymentMethod(String paymentMethod) {
        this.paymentMethod = paymentMethod;
    }
}
