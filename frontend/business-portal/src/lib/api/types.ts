import type { components as business } from './generated/business';
import type { components as customer } from './generated/customer';
import type { components as identity } from './generated/identity';
import type { components as loyalty } from './generated/loyalty';
import type { components as purchase } from './generated/purchase';
import type { components as engagement } from './generated/engagement';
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

// Phase 6: engagement (contracts/engagement).
export type Mission = engagement['schemas']['Mission'];
export type MissionPage = engagement['schemas']['MissionPage'];
export type MissionRequest = engagement['schemas']['MissionRequest'];
export type MissionStatus = engagement['schemas']['MissionStatus'];
export type MissionType = engagement['schemas']['MissionType'];
export type Metric = engagement['schemas']['Metric'];
export type Goal = engagement['schemas']['Goal'];
export type Progress = engagement['schemas']['Progress'];
export type MyMission = engagement['schemas']['MyMission'];
export type Participant = engagement['schemas']['Participant'];
export type ParticipantPage = engagement['schemas']['ParticipantPage'];
export type Challenge = engagement['schemas']['Challenge'];
export type ChallengePage = engagement['schemas']['ChallengePage'];
export type ChallengeRequest = engagement['schemas']['ChallengeRequest'];
export type MyChallenge = engagement['schemas']['MyChallenge'];
export type EngagementBadge = engagement['schemas']['Badge'];
export type BadgeRequest = engagement['schemas']['BadgeRequest'];
export type BadgeIcon = engagement['schemas']['BadgeIcon'];
export type MyBadge = engagement['schemas']['MyBadge'];
export type Achievement = engagement['schemas']['Achievement'];
export type AchievementPage = engagement['schemas']['AchievementPage'];
export type EngagementSettings = engagement['schemas']['Settings'];
export type SettingsRequest = engagement['schemas']['SettingsRequest'];
export type StreakPage = engagement['schemas']['StreakPage'];
export type MyStreak = engagement['schemas']['MyStreak'];
export type MyEngagement = engagement['schemas']['MyEngagement'];
export type EngagementSummary = engagement['schemas']['Summary'];
