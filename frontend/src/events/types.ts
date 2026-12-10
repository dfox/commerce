import type { Money } from "../types";
import type { Photo } from "../catalog/published/types";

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

type VersionCommon = { id: string; version: number };

// Matches EntityVersion.kt on the server, which FrontendMirrorTest checks: an entity as it was at
// one version, as its aggregate holds it
export type EntityVersion =
  | (VersionCommon & {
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
  | (VersionCommon & { type: "Attribute"; createdAt: string; name: string; names: Record<string, string> })
  // Its products differ by its attributes, and each has a value for each of them, by the attribute's ID
  | (VersionCommon & {
      type: "ProductFamily";
      createdAt: string;
      name: string;
      description: string;
      attributes: string[];
      products: { productId: string; values: Record<string, string> }[];
    })
  // Its products are in the order they show
  | (VersionCommon & { type: "Showcase"; createdAt: string; name: string; products: string[] })
  | (VersionCommon & {
      type: "Cart";
      updatedAt: string;
      items: { productId: string; productVersion: number; quantity: number; updatedAt: string }[];
      checkoutId: string | null;
    })
  | (VersionCommon & {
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
  | (VersionCommon & {
      type: "Order";
      cartId: string;
      placedAt: string;
      captureId: string;
      lines: OrderLine[];
      total: Money;
      returns: OrderReturn[];
    })
  | (VersionCommon & {
      type: "Reservation";
      holder: string;
      requestedAt: string;
      expiresAt: string;
      lines: { productId: string; quantity: number }[];
      status: "HOLDING" | "ACTIVE" | "PINNED" | "COMMITTED" | "RELEASED";
      releaseReason: "REQUESTED" | "EXPIRED" | null;
    });

// Matches Actor.kt on the server, which FrontendMirrorTest checks: who started the work an event
// came from. It's only ever an ID, never a name, since the topics keep it for good.
export type Actor =
  | { kind: "SHOPPER"; id: string }
  | { kind: "ADMIN"; id: string }
  | { kind: "VISITOR" }
  | { kind: "PROCESS"; name: string };

type EventCommon = {
  // The SSE event id, unique per cart or product and sequence number
  id: string;
  sequenceNumber: number;
  createdAt: string;
  // What ties it to everything else the same request or run did, or null if its record doesn't say
  correlationId: string | null;
  // Who it was for, or null if the work it came from named no one
  actor: Actor | null;
  // The subscription or job that wrote it, or null if the actor's own request did
  via: string | null;
};

type CartEvent = EventCommon & { cartId: string };

// The reference is the checkout that the payment is for
type PaymentEvent = EventCommon & { reference: string; authorizationId: string };
type StockEvent = EventCommon & { productId: string; quantity: number };
type ReturnEvent = EventCommon & { orderId: string; returnId: string };
type CheckoutEvent = EventCommon & { checkoutId: string };
type AttributeEvent = EventCommon & { attributeId: string };
type ProductFamilyEvent = EventCommon & { familyId: string };
type ShowcaseEvent = EventCommon & { showcaseId: string };
type ReservationEvent = EventCommon & { reservationId: string };

type ReturnLine = { productId: string; quantity: number; unitPrice: Money; lineTotal: Money };

// Matches Event.kt on the server, which FrontendMirrorTest checks
export type LogEvent =
  | (CartEvent & { type: "CartCreated" })
  | (CartEvent & { type: "CartItemAdded"; productId: string; productVersion: number; quantity: number })
  | (CartEvent & { type: "CartItemQuantityUpdated"; productId: string; quantity: number })
  | (CartEvent & { type: "CartItemProductVersionChanged"; productId: string; productVersion: number })
  | (CartEvent & { type: "CartItemRemoved"; productId: string })
  | (CartEvent & { type: "CartCheckoutStarted"; checkoutId: string })
  | (CartEvent & { type: "CartCheckoutEnded"; checkoutId: string })
  | (CartEvent & { type: "CartCheckedOut"; checkoutId: string })
  | (CartEvent & { type: "CartExpired" })
  | (CartEvent & { type: "CartOwnerChanged" })
  | (CartEvent & {
      type: "CartItemsMerged";
      fromCartId: string;
      items: { productId: string; quantity: number }[];
    })
  | (CartEvent & { type: "CartMerged"; intoCartId: string })
  | (CheckoutEvent & {
      type: "CheckoutStarted";
      cartId: string;
      reservationId: string;
      total: Money;
      expiresAt: string;
    })
  | (CheckoutEvent & { type: "CheckoutCompletionBegan" })
  | (CheckoutEvent & { type: "CheckoutCompletionAbandoned" })
  | (CheckoutEvent & { type: "CheckoutCompleted" })
  | (CheckoutEvent & { type: "CheckoutEnded"; reason: "CANCELLED" | "EXPIRED" | "CART_CHANGED" })
  | (StockEvent & { type: "StockReceived" })
  | (StockEvent & { type: "StockRemoved" })
  | (StockEvent & { type: "StockReserved"; reservationId: string; expiresAt: string })
  | (StockEvent & { type: "StockPinned"; reservationId: string })
  | (StockEvent & { type: "StockUnpinned"; reservationId: string })
  | (StockEvent & {
      type: "StockReleased";
      reservationId: string;
      reason: "REQUESTED" | "EXPIRED";
    })
  | (StockEvent & { type: "StockCommitted"; reservationId: string })
  | (StockEvent & { type: "StockReturned"; restockId: string })
  | (PaymentEvent & { type: "PaymentAuthorized"; amount: Money })
  | (PaymentEvent & { type: "PaymentCaptured"; captureId: string; amount: Money })
  | (PaymentEvent & { type: "PaymentVoided" })
  // The reference is the return that the refund is for
  | (EventCommon & {
      type: "PaymentRefunded";
      reference: string;
      captureId: string;
      refundId: string;
      amount: Money;
    })
  | (EventCommon & {
      type: "PaymentFailed";
      reference: string | null;
      authorizationId: string | null;
      error:
        | "DECLINED"
        | "INVALID_PAYMENT_METHOD"
        | "UNAVAILABLE"
        | "AUTHORIZATION_NOT_FOUND"
        | "AUTHORIZATION_CLOSED"
        | "CAPTURE_NOT_FOUND"
        | "REFUND_EXCEEDS_CAPTURE"
        | "REFUND_REFUSED";
      reason: "CARD_DECLINED" | "INSUFFICIENT_FUNDS" | "EXPIRED_CARD" | "PROCESSING_ERROR" | null;
    })
  | (EventCommon & {
      type: "OrderPlaced";
      orderId: string;
      cartId: string;
      lines: OrderLine[];
      total: Money;
    })
  | (ReturnEvent & { type: "ReturnStarted"; lines: ReturnLine[]; amount: Money })
  | (ReturnEvent & { type: "ReturnRestocked" })
  | (ReturnEvent & { type: "ReturnRefunded"; refundId: string; amount: Money })
  | (ReturnEvent & { type: "ReturnRefundFailed" })
  | (EventCommon & {
      type: "ProductCreated";
      productId: string;
      sku: string;
      name: string;
      description: string;
      price: Money;
    })
  | (EventCommon & {
      type: "ProductUpdated";
      productId: string;
      name: string;
      description: string;
      price: Money;
    })
  | (EventCommon & { type: "ProductPhotoAdded"; productId: string; photoId: string })
  | (EventCommon & { type: "ProductPhotoRemoved"; productId: string; photoId: string })
  | (EventCommon & { type: "ProductPhotosReordered"; productId: string; photos: string[] })
  // Its attributes' values after it joined, by the attribute's ID
  | (EventCommon & { type: "ProductJoinedFamily"; productId: string; familyId: string; attributes: Record<string, string[]> })
  // Attribute, family, showcase and reservation events only appear in an entity's log, not the stream
  | (AttributeEvent & { type: "AttributeCreated"; name: string })
  | (AttributeEvent & { type: "AttributeRenamed"; name: string })
  | (ProductFamilyEvent & { type: "ProductFamilyCreated"; name: string; description: string; attributes: string[] })
  | (ProductFamilyEvent & { type: "ProductFamilyTextUpdated"; name: string; description: string })
  // Its value for each attribute, by the attribute's ID
  | (ProductFamilyEvent & { type: "ProductFamilyProductAdded"; productId: string; values: Record<string, string> })
  | (ProductFamilyEvent & { type: "ProductFamilyProductRemoved"; productId: string })
  | (ProductFamilyEvent & { type: "ProductFamilyValuesChanged"; productId: string; values: Record<string, string> })
  // Every one of its products, with its values for the new attributes
  | (ProductFamilyEvent & {
      type: "ProductFamilyAttributesChanged";
      attributes: string[];
      products: { productId: string; values: Record<string, string> }[];
    })
  | (ShowcaseEvent & { type: "ShowcaseCreated"; name: string; products: string[] })
  | (ShowcaseEvent & { type: "ShowcaseProductAdded"; productId: string })
  | (ShowcaseEvent & { type: "ShowcaseProductRemoved"; productId: string })
  | (ShowcaseEvent & { type: "ShowcaseProductsReordered"; products: string[] })
  | (ReservationEvent & {
      type: "ReservationRequested";
      holder: string;
      lines: { productId: string; quantity: number }[];
      expiresAt: string;
    })
  | (ReservationEvent & { type: "ReservationHeld" })
  | (ReservationEvent & { type: "ReservationPinned" })
  | (ReservationEvent & { type: "ReservationUnpinned" })
  | (ReservationEvent & { type: "ReservationCommitted" })
  | (ReservationEvent & { type: "ReservationReleased"; reason: "REQUESTED" | "EXPIRED" });

// Distributes over a union, so each case keeps its own fields
type WithoutId<T> = T extends unknown ? Omit<T, "id"> : never;

// An event as the server sends it, before the stream adds its id
export type EventData = WithoutId<LogEvent>;

// The kinds of entity whose log the server gives, as they're named in its paths
export type EntityKind = "products" | "attributes" | "families" | "showcases" | "carts" | "checkouts" | "orders" | "reservations";

export type EntityTarget = { kind: EntityKind; id: string };

// Matches Record.kt on the server, which FrontendMirrorTest checks: one record from a topic, of any
// kind, with the record as the server's log writes it
export type TopicRecord = {
  id: string;
  log: string;
  key: string;
  type: string;
  level: "ERROR" | "WARN" | "INFO";
  writtenAt: string;
  correlationId: string | null;
  actor: Actor | null;
  via: string | null;
  details: Record<string, unknown>;
};

// What the records page finds records by: one request's or run's correlation ID, or an actor, as a
// record's header names them, such as "shopper:<id>"
export type RecordsTarget = { kind: "correlation"; id: string } | { kind: "actor"; actor: string };
