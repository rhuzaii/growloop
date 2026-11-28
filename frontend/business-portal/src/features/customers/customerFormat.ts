import type { BusinessCustomer } from '../../lib/api/types';

export const MIN_SEARCH = 3;

/** The number the server allows this role to see: full for OWNER/MANAGER, masked for STAFF. */
export function customerPhone(c: BusinessCustomer): string {
  return c.view === 'FULL' ? c.mobileNumber : c.mobileNumberMasked;
}
