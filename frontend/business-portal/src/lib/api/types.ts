import type { components as business } from './generated/business';
import type { components as customer } from './generated/customer';
import type { components as identity } from './generated/identity';
import type { components as purchase } from './generated/purchase';

/** Types generated from contracts/ (never written by hand). */
export type TokenResponse = identity['schemas']['TokenResponse'];
export type Membership = identity['schemas']['Membership'];
export type OwnerRegistrationResponse = identity['schemas']['OwnerRegistrationResponse'];
export type RegistrationStatus = business['schemas']['RegistrationStatus'];
export type BusinessProfile = business['schemas']['BusinessProfile'];
export type UpdateBusinessRequest = business['schemas']['UpdateBusinessRequest'];
export type StaffMember = business['schemas']['StaffMember'];
export type StaffPage = business['schemas']['StaffPage'];
export type ActivationCode = business['schemas']['ActivationCode'];
export type JoinLink = business['schemas']['JoinLink'];

// Phase 3: purchases (contracts/purchase) and business-user customer search (contracts/customer).
export type Purchase = purchase['schemas']['Purchase'];
export type PurchasePage = purchase['schemas']['PurchasePage'];
export type PurchaseStatus = purchase['schemas']['PurchaseStatus'];
export type CreatePurchaseRequest = purchase['schemas']['CreatePurchaseRequest'];
export type CancelPurchaseRequest = purchase['schemas']['CancelPurchaseRequest'];
export type CancelReasonCode = purchase['schemas']['CancelReasonCode'];
export type BusinessCustomer = customer['schemas']['BusinessCustomer'];
export type BusinessCustomerPage = customer['schemas']['BusinessCustomerPage'];
