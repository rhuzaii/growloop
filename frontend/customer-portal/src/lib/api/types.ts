import type { components as business } from './generated/business';
import type { components as customer } from './generated/customer';
import type { components as identity } from './generated/identity';
import type { components as loyalty } from './generated/loyalty';
import type { components as purchase } from './generated/purchase';
import type { components as rewards } from './generated/rewards';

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
export type MyLoyalty = loyalty['schemas']['MyLoyalty'];
export type MyLedgerPage = loyalty['schemas']['MyLedgerPage'];
export type MyLedgerEntry = loyalty['schemas']['MyLedgerEntry'];
export type PublicProgram = loyalty['schemas']['PublicProgram'];

// Phase 5: rewards, wallet, redemption and notifications (contracts/rewards).
export type CustomerReward = rewards['schemas']['CustomerReward'];
export type CustomerRewardPage = rewards['schemas']['CustomerRewardPage'];
export type RewardSummary = rewards['schemas']['RewardSummary'];
export type Unlock = rewards['schemas']['Unlock'];
export type UnlockPage = rewards['schemas']['UnlockPage'];
export type UnlockStatus = rewards['schemas']['UnlockStatus'];
export type Redemption = rewards['schemas']['Redemption'];
export type RedemptionPage = rewards['schemas']['RedemptionPage'];
export type RedemptionStatus = rewards['schemas']['RedemptionStatus'];
export type IssuedRedemption = rewards['schemas']['IssuedRedemption'];
export type PendingRedemption = rewards['schemas']['PendingRedemption'];
export type RewardNotification = rewards['schemas']['Notification'];
export type NotificationPage = rewards['schemas']['NotificationPage'];
