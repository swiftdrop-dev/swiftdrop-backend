package com.swiftdrop.merchant.security;

/** Lets tests outside this package save and restore the bound owner lookup. */
public final class OwnerLookupTestSupport {
    private OwnerLookupTestSupport() {
    }

    public static SecurityUtils.MerchantOwnerLookup current() {
        return SecurityUtils.currentMerchantOwnerLookup();
    }
}
