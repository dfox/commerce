import type { Money } from "../../types";
import type { Photo } from "../../catalog/published/types";

// Matches Order.kt and OrderReturn.kt on the server
export type OrderLine = {
  productId: string;
  name: string;
  quantity: number;
  unitPrice: Money;
  // How many can still be returned
  returnable: number;
  // The product's main photo when the order was placed
  photo: Photo | null;
};

export type ReturnStatus = "STARTED" | "RESTOCKED" | "REFUNDED" | "REFUND_FAILED";

export type OrderReturn = {
  id: string;
  startedAt: string;
  status: ReturnStatus;
  lines: { productId: string; quantity: number }[];
  amount: Money;
};

export type Order = {
  id: string;
  placedAt: string;
  lines: OrderLine[];
  total: Money;
  returns: OrderReturn[];
};
