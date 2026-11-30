import type { Money } from "../types";
import type { ProductChange } from "../catalog/published/types";

// Matches DeadLetter.kt on the server. A waiting one is all this list shows.
export type DeadLetter = {
  id: string;
  subscription: string;
  source: string;
  position: string;
  key: string;
  // Null when the record couldn't be read
  eventType: string | null;
  reason: string;
  attempts: number;
  failedReplays: number;
  deadLetteredAt: string;
};

// Matches AdminProductVersion.kt on the server
export type ProductVersion = {
  version: number;
  changedAt: string;
  sku: string;
  name: string;
  description: string;
  price: Money;
  // What's different from the version before, in this language. Empty for the first version.
  changes: ProductChange[];
};

// Matches Messaging.kt and Subscription.kt on the server, of which only the dead letters are read
// here. How far each subscription has got is shown in Grafana, with everything else that lags.
export type Subscription = {
  name: string;
  deadLetters: number;
};

export type Messaging = {
  subscriptions: Subscription[];
};

// Matches ReplayRun.kt on the server
export type ReplayRun = {
  replayed: number;
  failed: number;
  skipped: number;
};
