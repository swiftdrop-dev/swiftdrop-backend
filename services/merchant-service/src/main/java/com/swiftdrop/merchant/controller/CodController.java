package com.swiftdrop.merchant.controller;

import com.swiftdrop.merchant.dto.ApiResponse;
import com.swiftdrop.merchant.dto.CodContracts.CollectionView;
import com.swiftdrop.merchant.dto.CodContracts.CourierBalance;
import com.swiftdrop.merchant.dto.CodContracts.CreatePayoutRequest;
import com.swiftdrop.merchant.dto.CodContracts.HandInRequest;
import com.swiftdrop.merchant.dto.CodContracts.HandInResult;
import com.swiftdrop.merchant.dto.CodContracts.MarkPaidRequest;
import com.swiftdrop.merchant.dto.CodContracts.MerchantBalance;
import com.swiftdrop.merchant.dto.CodContracts.PayoutView;
import com.swiftdrop.merchant.repository.CodCollectionRepository.CourierCash;
import com.swiftdrop.merchant.repository.CodCollectionRepository.MerchantPayable;
import com.swiftdrop.merchant.security.SecurityUtils;
import com.swiftdrop.merchant.service.CodService;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Cash on delivery for admins (/admin/cod), merchants (/{merchantId}/cod) and couriers (/cod/courier/me). */
@RestController
@RequestMapping("/api/v1/merchants")
public class CodController {

    private static final int MAX_PAGE_SIZE = 100;

    private final CodService codService;

    public CodController(CodService codService) {
        this.codService = codService;
    }

    @GetMapping("/admin/cod/couriers")
    public ApiResponse<List<CourierCash>> cashWithCouriers() {
        SecurityUtils.requireAdminUserId();
        return ApiResponse.success(codService.cashWithCouriers());
    }

    @PostMapping("/admin/cod/hand-ins")
    public ApiResponse<HandInResult> handIn(@Valid @RequestBody HandInRequest request) {
        UUID adminId = SecurityUtils.requireAdminUserId();
        return ApiResponse.success(codService.handIn(request.courierId(), request.amount(), adminId));
    }

    @GetMapping("/admin/cod/payable")
    public ApiResponse<List<MerchantPayable>> payable() {
        SecurityUtils.requireAdminUserId();
        return ApiResponse.success(codService.payableByMerchant());
    }

    @GetMapping("/admin/cod/payouts")
    public ApiResponse<Page<PayoutView>> payouts(@RequestParam(defaultValue = "0") int page,
                                                 @RequestParam(defaultValue = "20") int size) {
        SecurityUtils.requireAdminUserId();
        return ApiResponse.success(codService.allPayouts(pageOf(page, size)));
    }

    @PostMapping("/admin/cod/payouts")
    public ApiResponse<PayoutView> createPayout(@Valid @RequestBody CreatePayoutRequest request) {
        UUID adminId = SecurityUtils.requireAdminUserId();
        return ApiResponse.success(codService.createPayout(request.merchantId(), adminId));
    }

    @PostMapping("/admin/cod/payouts/{payoutId}/paid")
    public ApiResponse<PayoutView> markPaid(@PathVariable UUID payoutId, @Valid @RequestBody MarkPaidRequest request) {
        UUID adminId = SecurityUtils.requireAdminUserId();
        return ApiResponse.success(codService.markPaid(payoutId, request.bankReference(), adminId));
    }

    @PostMapping("/admin/cod/payouts/{payoutId}/cancel")
    public ApiResponse<PayoutView> cancelPayout(@PathVariable UUID payoutId) {
        UUID adminId = SecurityUtils.requireAdminUserId();
        return ApiResponse.success(codService.cancelPayout(payoutId, adminId));
    }

    @GetMapping("/{merchantId}/cod/balance")
    public ApiResponse<MerchantBalance> merchantBalance(@PathVariable UUID merchantId) {
        SecurityUtils.requireMerchantAccess(merchantId);
        return ApiResponse.success(codService.merchantBalance(merchantId));
    }

    @GetMapping("/{merchantId}/cod/collections")
    public ApiResponse<Page<CollectionView>> merchantCollections(@PathVariable UUID merchantId,
                                                                 @RequestParam(defaultValue = "0") int page,
                                                                 @RequestParam(defaultValue = "20") int size) {
        SecurityUtils.requireMerchantAccess(merchantId);
        return ApiResponse.success(codService.merchantCollections(merchantId, pageOf(page, size)));
    }

    @GetMapping("/{merchantId}/cod/payouts")
    public ApiResponse<Page<PayoutView>> merchantPayouts(@PathVariable UUID merchantId,
                                                         @RequestParam(defaultValue = "0") int page,
                                                         @RequestParam(defaultValue = "20") int size) {
        SecurityUtils.requireMerchantAccess(merchantId);
        return ApiResponse.success(codService.merchantPayouts(merchantId, pageOf(page, size)));
    }

    @GetMapping("/cod/courier/me")
    public ApiResponse<CourierBalance> courierBalance() {
        return ApiResponse.success(codService.courierBalance(SecurityUtils.requireCurrentUserId()));
    }

    private static Pageable pageOf(int page, int size) {
        return PageRequest.of(Math.max(0, page), Math.max(1, Math.min(MAX_PAGE_SIZE, size)));
    }
}
