import { expect } from '@playwright/test';
import { call, data, show } from './api';
import { tag, tagEmail } from './env';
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
    recipientName: tag(`recipient-${label}`), recipientPhone: '0771234567',
    pickupAddressText: '45 Galle Rd, Colombo 03', deliveryAddressText: '12 Temple Rd, Kandy',
    description: 'e2e merchant order', weightKg: 1.5, size: 'STANDARD', fragile: false, paymentMethod: 'COD',
  };
}
