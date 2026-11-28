import type { components as business } from './generated/business';
import type { components as identity } from './generated/identity';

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
