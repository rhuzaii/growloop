import type { RouteObject } from 'react-router';
import { Navigate } from 'react-router';
import { LoginPage } from '../features/auth/LoginPage';
import { HomeLayout } from '../features/home/HomeLayout';
import { HomePage } from '../features/home/HomePage';
import { LoyaltyPage } from '../features/home/LoyaltyPage';
import { ProfilePage } from '../features/home/ProfilePage';
import { PurchasesPage } from '../features/home/PurchasesPage';
import { MissionDetailPage } from '../features/engagement/MissionDetailPage';
import { ProgressPage } from '../features/engagement/ProgressPage';
import { AccountDeletedPage } from '../features/account/AccountDeletedPage';
import { DeleteAccountPage } from '../features/account/DeleteAccountPage';
import { JoinPage } from '../features/join/JoinPage';
import { NotificationsPage } from '../features/rewards/NotificationsPage';
import { RedemptionPage } from '../features/rewards/RedemptionPage';
import { RewardDetailPage } from '../features/rewards/RewardDetailPage';
import { RewardsPage } from '../features/rewards/RewardsPage';
import { AppShell } from './AppShell';
import { NotFound } from './pages';

export const routes: RouteObject[] = [
  {
    element: <AppShell />,
    children: [
      { index: true, element: <Navigate to="/home" replace /> },
      { path: 'join/:slug', element: <JoinPage /> },
      { path: 'login', element: <LoginPage /> },
      { path: 'account-deleted', element: <AccountDeletedPage /> },
      {
        path: 'home',
        element: <HomeLayout />,
        children: [
          { index: true, element: <HomePage /> },
          { path: 'loyalty', element: <LoyaltyPage /> },
          { path: 'rewards', element: <RewardsPage /> },
          { path: 'rewards/:rewardId', element: <RewardDetailPage /> },
          { path: 'redemptions/:redemptionId', element: <RedemptionPage /> },
          { path: 'progress', element: <ProgressPage /> },
          { path: 'missions/:missionId', element: <MissionDetailPage /> },
          { path: 'notifications', element: <NotificationsPage /> },
          { path: 'purchases', element: <PurchasesPage /> },
          { path: 'profile', element: <ProfilePage /> },
          { path: 'profile/delete', element: <DeleteAccountPage /> },
        ],
      },
      { path: '*', element: <NotFound /> },
    ],
  },
];
