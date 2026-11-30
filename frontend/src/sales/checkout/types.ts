import type { Money } from "../../types";

export type Checkout = {
  id: string;
  cartId: string;
  status: string;
  expiresAt: string;
  items: { productId: string; unitPrice: Money; lineTotal: Money }[];
  total: Money;
};
