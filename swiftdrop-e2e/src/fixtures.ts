import { expect } from '@playwright/test';
import { call, data, show } from './api';
import { recipientEmail, tag, tagEmail } from './env';
import type { Actor } from './actors';

/** Registers a merchant business for a merchant user and walks onboarding up to submit. */
export async function onboardMerchant(m: Actor, label: string) {
  const reg = await call('POST', '/api/v1/merchants/onboarding/register', { token: m.token, actor: m.name, body: {
    businessName: tag(`biz-${label}`), registrationNumber: `PV-${Date.now()}`, businessType: 'PRIVATE_LIMITED',
    contactName: tag(`contact-${label}`), contactPhone: '0771234567', contactEmail: tagEmail(`biz-${label}`),
  } });
  expect(reg.status, `onboarding register: ${show(reg)}`).toBe(201);
  const id: string = data(reg).id;
  const steps: [string, string, unknown][] = [
    // Same order as the onboarding UI: pickup address (with coordinates) before the profile save.
    ['POST', `addresses`, { addressLabel: 'Warehouse', streetAddress: '45 Galle Rd', city: 'Colombo', district: 'Colombo',
      postalCode: '00300', latitude: 6.9271, longitude: 79.8612, contactPhone: '0771234567', isPrimaryPickup: true }],
    ['PUT', `profile`, { businessName: tag(`biz-${label}`), tradeName: tag(`trade-${label}`), businessType: 'PRIVATE_LIMITED',
      contactName: tag(`contact-${label}`), contactEmail: tagEmail(`biz-${label}`), contactPhone: '0771234567',
      pickupStreet: '45 Galle Rd', pickupCity: 'Colombo', pickupDistrict: 'Colombo' }],
    ['PUT', `bank-account`, { bankName: 'E2E Bank', branchName: 'Colombo', accountNumber: '1234567890',
      accountHolderName: tag(`holder-${label}`), settlementCycle: 'WEEKLY' }],
    ['POST', `documents`, { documentType: 'BUSINESS_REGISTRATION', fileName: 'br.pdf',
      fileUrl: 'https://example.com/e2e/br.pdf', fileSizeBytes: 1024, mimeType: 'application/pdf' }],
    ['POST', `submit`, undefined],
  ];
  const out: Record<string, any> = { id };
  for (const [method, step, body] of steps) {
    const r = await call(method, `/api/v1/merchants/onboarding/${id}/${step}`, { token: m.token, body, actor: m.name });
    expect(r.status, `onboarding ${step}: ${show(r)}`).toBeLessThan(300);
    out[step] = data(r);
  }
  return out;
}

export function merchantOrder(label: string) {
  return {
    merchantOrderRef: tag(`order-${label}`),
    recipientName: tag(`recipient-${label}`), recipientPhone: '0771234567', recipientEmail: recipientEmail(`recipient-${label}`),
    pickupAddress: { street: '45 Galle Rd', city: 'Colombo 03', district: 'Colombo', postalCode: '00300' },
    deliveryAddress: { street: '12 Temple Rd', city: 'Kandy', district: 'Kandy', postalCode: '20000' },
    description: 'e2e merchant order', weightKg: 1.5, size: 'STANDARD', fragile: false, paymentMethod: 'COD',
  };
}

/** An approved merchant with an API key and (optionally) a webhook endpoint. Secrets stay in memory only. */
export async function approvedMerchant(label: string, admin: Actor, hookUrl?: string) {
  const { newUser } = await import('./actors');
  const merchant = await newUser('merchant', label);
  const merchantId: string = (await onboardMerchant(merchant, label)).id;
  const ok = await call('POST', `/api/v1/merchants/admin/${merchantId}/approve`, { token: admin.token, actor: admin.name, body: { pricingTier: 'STANDARD' } });
  expect(ok.status, `approve: ${show(ok)}`).toBeLessThan(300);
  const key = await call('POST', `/api/v1/merchants/${merchantId}/credentials`, { token: merchant.token, actor: merchant.name, body: { label } });
  expect(key.status, `api key: ${show(key)}`).toBe(201);
  let secret = '', endpointId = '';
  if (hookUrl) {
    const h = await call('POST', `/api/v1/merchants/${merchantId}/webhooks`, { token: merchant.token, actor: merchant.name,
      body: { url: hookUrl, description: tag(label), subscribedEvents: ['PARCEL_CREATED', 'PARCEL_ASSIGNED', 'PARCEL_PICKED_UP', 'PARCEL_IN_TRANSIT', 'PARCEL_OUT_FOR_DELIVERY', 'PARCEL_DELIVERED', 'PARCEL_DELIVERY_FAILED'] } });
    expect(h.status, `webhook: ${show(h)}`).toBe(201);
    secret = data(h).secret; endpointId = data(h).id;
  }
  return { merchant, merchantId, apiKey: data(key).rawApiKey as string, secret, endpointId };
}

/** A merchant order with structured addresses (Colombo -> Kandy), created with the API key. */
export async function apiOrder(apiKey: string, label: string) {
  const ref = tag(`order-${label}`);
  const r = await call('POST', '/api/v1/merchants/orders', { headers: { 'X-API-Key': apiKey, 'Idempotency-Key': `idem-${ref}` }, actor: `api-key-${label}`, body: {
    merchantOrderRef: ref, recipientName: tag(`recipient-${label}`), recipientPhone: '0771234567', recipientEmail: recipientEmail(`recipient-${label}`),
    pickupAddress: { street: '45 Galle Rd', city: 'Colombo', district: 'Colombo', postalCode: '00300' },
    deliveryAddress: { street: '12 Temple Rd', city: 'Kandy', district: 'Kandy', postalCode: '20000' },
    description: 'e2e order', weightKg: 1.5, size: 'STANDARD', fragile: false, paymentMethod: 'COD' } });
  expect(r.status, `order: ${show(r)}`).toBe(201);
  return data(r) as { id: string; trackingNumber: string; parcelId: string; status: string };
}
