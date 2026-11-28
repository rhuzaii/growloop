import type { components as business } from './generated/business';
import type { components as customer } from './generated/customer';
import type { components as identity } from './generated/identity';
import type { components as purchase } from './generated/purchase';

/** Types generated from contracts/ (never written by hand). */
export type TokenResponse = identity['schemas']['TokenResponse'];
export type OtpRequestResponse = identity['schemas']['OtpRequestResponse'];
export type Membership = identity['schemas']['Membership'];
export type PublicBusiness = business['schemas']['PublicBusiness'];
export type CustomerProfile = customer['schemas']['CustomerProfile'];
export type CustomerRegistration = customer['schemas']['CustomerRegistration'];
export type RegisterCustomerRequest = customer['schemas']['RegisterCustomerRequest'];
export type Preferences = customer['schemas']['Preferences'];
export type CustomerPurchase = purchase['schemas']['CustomerPurchase'];
export type CustomerPurchasePage = purchase['schemas']['CustomerPurchasePage'];
