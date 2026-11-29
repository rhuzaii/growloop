import type { RouteObject } from 'react-router';
import { Navigate } from 'react-router';
import { ActivatePage } from '../features/auth/ActivatePage';
import { LoginPage } from '../features/auth/LoginPage';
import { RegisterPage } from '../features/auth/RegisterPage';
import { SelectBusinessPage } from '../features/auth/SelectBusinessPage';
import { DashboardLayout } from '../features/dashboard/DashboardLayout';
import { OverviewPage } from '../features/dashboard/OverviewPage';
import { SettingsPage } from '../features/dashboard/SettingsPage';
import { StaffPage } from '../features/dashboard/StaffPage';
import { CustomerDetailPage } from '../features/customers/CustomerDetailPage';
import { CustomersPage } from '../features/customers/CustomersPage';
import { PurchaseDetailPage } from '../features/purchases/PurchaseDetailPage';
import { PurchasesPage } from '../features/purchases/PurchasesPage';
import { RecordPurchasePage } from '../features/purchases/RecordPurchasePage';
import { LoyaltyAccountsPage } from '../features/loyalty/LoyaltyAccountsPage';
import { LoyaltyActivityPage } from '../features/loyalty/LoyaltyActivityPage';
import { LoyaltyPage } from '../features/loyalty/LoyaltyPage';
import { ProgramFormPage } from '../features/loyalty/ProgramFormPage';
import { RedemptionDetailPage } from '../features/rewards/RedemptionDetailPage';
import { RedemptionsPage } from '../features/rewards/RedemptionsPage';
import { RewardFormPage } from '../features/rewards/RewardFormPage';
import { RewardsPage } from '../features/rewards/RewardsPage';
import { VerifyRedemptionPage } from '../features/rewards/VerifyRedemptionPage';
import { BadgesPage } from '../features/engagement/BadgesPage';
import { ChallengesPage } from '../features/engagement/ChallengesPage';
import { EngagementPage } from '../features/engagement/EngagementPage';
import { MissionFormPage } from '../features/engagement/MissionFormPage';
import { MissionsPage } from '../features/engagement/MissionsPage';
import { AppShell } from './AppShell';
import { NotFound } from './pages';

export const routes: RouteObject[] = [
  { path: '/', element: <Navigate to="/app" replace /> },
  {
    element: <AppShell />,
    children: [
      { path: '/login', element: <LoginPage /> },
      { path: '/register', element: <RegisterPage /> },
      { path: '/activate', element: <ActivatePage /> },
      { path: '/select-business', element: <SelectBusinessPage /> },
      { path: '*', element: <NotFound /> },
    ],
  },
  {
    path: '/app',
    element: <DashboardLayout />,
    children: [
      { index: true, element: <OverviewPage /> },
      { path: 'purchases', element: <PurchasesPage /> },
      { path: 'purchases/new', element: <RecordPurchasePage /> },
      { path: 'purchases/:purchaseId', element: <PurchaseDetailPage /> },
      { path: 'customers', element: <CustomersPage /> },
      { path: 'customers/:customerId', element: <CustomerDetailPage /> },
      { path: 'loyalty', element: <LoyaltyPage /> },
      { path: 'loyalty/programs/new', element: <ProgramFormPage /> },
      { path: 'loyalty/programs/:programId/edit', element: <ProgramFormPage /> },
      { path: 'loyalty/activity', element: <LoyaltyActivityPage /> },
      { path: 'loyalty/accounts', element: <LoyaltyAccountsPage /> },
      { path: 'rewards', element: <RewardsPage /> },
      { path: 'rewards/new', element: <RewardFormPage /> },
      { path: 'rewards/:rewardId/edit', element: <RewardFormPage /> },
      { path: 'rewards/redemptions', element: <RedemptionsPage /> },
      { path: 'rewards/redemptions/:redemptionId', element: <RedemptionDetailPage /> },
      { path: 'redeem', element: <VerifyRedemptionPage /> },
      { path: 'engagement', element: <EngagementPage /> },
      { path: 'engagement/missions', element: <MissionsPage /> },
      { path: 'engagement/missions/new', element: <MissionFormPage /> },
      { path: 'engagement/missions/:missionId/edit', element: <MissionFormPage /> },
      { path: 'engagement/challenges', element: <ChallengesPage /> },
      { path: 'engagement/badges', element: <BadgesPage /> },
      { path: 'staff', element: <StaffPage /> },
      { path: 'settings', element: <SettingsPage /> },
    ],
  },
];
