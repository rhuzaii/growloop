import type { components as business } from './generated/business';
import type { components as customer } from './generated/customer';
import type { components as identity } from './generated/identity';
import type { components as loyalty } from './generated/loyalty';
import type { components as purchase } from './generated/purchase';
import type { components as engagement } from './generated/engagement';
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
export type ErasureRequest = customer['schemas']['ErasureRequest'];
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
