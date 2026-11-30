import { statusAfter, type ConnectionEvent } from "../connectionState";
import type { ConnectionStatus, Money } from "../types";

/** The revenue's total as the server last sent it, or null before it has, and how the stream of it is */
export type RevenueState = { total: Money | null; status: ConnectionStatus };

/** What happened to the stream of the revenue's total */
export type RevenueEvent = ConnectionEvent | { type: "TotalReceived"; total: Money };

export const initialRevenue: RevenueState = { total: null, status: "connecting" };

export function applyEvent(state: RevenueState, event: RevenueEvent): RevenueState {
  switch (event.type) {
    case "Connected":
    case "ConnectionLost":
      return { ...state, status: statusAfter(event) };
    case "TotalReceived":
      return { ...state, total: event.total };
  }
}
