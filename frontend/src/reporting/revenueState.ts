import type { ConnectionStatus } from "../events/types";
import type { Money } from "../types";

/** The revenue's total as the server last sent it, or null before it has, and how the stream of it is */
export type RevenueState = { total: Money | null; status: ConnectionStatus };

/** What happened to the stream of the revenue's total */
export type RevenueEvent =
  | { type: "Connected" }
  // A stream that's closed won't connect again by itself, where one that isn't is trying to
  | { type: "ConnectionLost"; closed: boolean }
  | { type: "TotalReceived"; total: Money };

export const initialRevenue: RevenueState = { total: null, status: "connecting" };

export function applyEvent(state: RevenueState, event: RevenueEvent): RevenueState {
  switch (event.type) {
    case "Connected":
      return { ...state, status: "connected" };
    case "ConnectionLost":
      return { ...state, status: event.closed ? "disconnected" : "connecting" };
    case "TotalReceived":
      return { ...state, total: event.total };
  }
}
