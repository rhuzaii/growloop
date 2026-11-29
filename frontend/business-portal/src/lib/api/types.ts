import type { components as business } from './generated/business';
import type { components as customer } from './generated/customer';
import type { components as identity } from './generated/identity';
import type { components as loyalty } from './generated/loyalty';
import type { components as purchase } from './generated/purchase';
import type { components as rewards } from './generated/rewards';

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

// Phase 4: loyalty (contracts/loyalty).
export type LoyaltyProgram = loyalty['schemas']['Program'];
export type LoyaltyProgramDetail = loyalty['schemas']['ProgramDetail'];
export type ProgramRequest = loyalty['schemas']['ProgramRequest'];
export type ProgramVersion = loyalty['schemas']['ProgramVersion'];
export type EarningRule = loyalty['schemas']['EarningRule'];
export type PreviewResponse = loyalty['schemas']['PreviewResponse'];
export type LedgerEntry = loyalty['schemas']['LedgerEntry'];
export type LedgerPage = loyalty['schemas']['LedgerPage'];
export type LoyaltyAccountPage = loyalty['schemas']['AccountPage'];
export type CustomerLoyaltyAccount = loyalty['schemas']['CustomerAccount'];
export type LoyaltySummary = loyalty['schemas']['LoyaltySummary'];
export type EntryType = loyalty['schemas']['EntryType'];

// Phase 5: rewards and redemption (contracts/rewards).
export type Reward = rewards['schemas']['Reward'];
export type RewardPage = rewards['schemas']['RewardPage'];
export type RewardRequest = rewards['schemas']['RewardRequest'];
export type RewardVersion = rewards['schemas']['RewardVersion'];
export type RewardStatus = rewards['schemas']['RewardStatus'];
export type RewardType = rewards['schemas']['RewardType'];
export type RewardSummary = rewards['schemas']['RewardSummary'];
export type RedemptionStatus = rewards['schemas']['RedemptionStatus'];
export type BusinessRedemption = rewards['schemas']['BusinessRedemption'];
export type BusinessRedemptionPage = rewards['schemas']['BusinessRedemptionPage'];
export type VerifyResponse = rewards['schemas']['VerifyResponse'];
export type RedeemResponse = rewards['schemas']['RedeemResponse'];
