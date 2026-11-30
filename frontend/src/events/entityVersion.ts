import type { Money } from "../money";
import type { Photo } from "../catalog/photo/photo";

type OrderLine = {
  productId: string;
  sku: string;
  name: string;
  quantity: number;
  unitPrice: Money;
  lineTotal: Money;
  returnable: number;
  photo: Photo | null;
};

type OrderReturn = {
  id: string;
  startedAt: string;
  status: "STARTED" | "RESTOCKED" | "REFUNDED" | "REFUND_FAILED";
  lines: { productId: string; quantity: number; unitPrice: Money; lineTotal: Money }[];
  amount: Money;
};

type Common = { id: string; version: number };

// Matches EntityVersion.kt on the server, which FrontendMirrorTest checks: an entity as it was at
// one version, as its aggregate holds it
export type EntityVersion =
  | (Common & {
      type: "Product";
      sku: string;
      name: string;
      description: string;
      price: Money;
      // Each attribute's values, by the attribute's ID
      attributes: Record<string, string[]>;
      // The family it joined, if it has
      familyId: string | null;
    })
  | (Common & { type: "Attribute"; createdAt: string; name: string; names: Record<string, string> })
  // Its products differ by its attributes, and each has a value for each of them, by the attribute's ID
  | (Common & {
      type: "ProductFamily";
      createdAt: string;
      name: string;
      description: string;
      attributes: string[];
      products: { productId: string; values: Record<string, string> }[];
    })
  // Its products are in the order they show
  | (Common & { type: "Showcase"; createdAt: string; name: string; products: string[] })
  | (Common & {
      type: "Cart";
      updatedAt: string;
      items: { productId: string; productVersion: number; quantity: number; updatedAt: string }[];
      checkoutId: string | null;
    })
  | (Common & {
      type: "Checkout";
      cartId: string;
      cartVersion: number;
      reservationId: string;
      lines: { productId: string; quantity: number; unitPrice: Money; lineTotal: Money }[];
      total: Money;
      expiresAt: string;
      status: "ACTIVE" | "COMPLETING" | "COMPLETED" | "ENDED";
      endReason: "CANCELLED" | "EXPIRED" | "CART_CHANGED" | null;
      completionBeganAt: string | null;
    })
  | (Common & {
      type: "Order";
      cartId: string;
      placedAt: string;
      captureId: string;
      lines: OrderLine[];
      total: Money;
      returns: OrderReturn[];
    })
  | (Common & {
      type: "Reservation";
      holder: string;
      requestedAt: string;
      expiresAt: string;
      lines: { productId: string; quantity: number }[];
      status: "HOLDING" | "ACTIVE" | "PINNED" | "COMMITTED" | "RELEASED";
      releaseReason: "REQUESTED" | "EXPIRED" | null;
    });
