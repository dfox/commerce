import type { Money } from "../../types";

// Matches Photo.kt on the server. The alt text is the product's name in the language asked for.
export type Photo = { id: string; url: string; alt: string };

// Matches ProductChange.kt on the server, which FrontendMirrorTest checks
export type ProductChange =
  | { type: "PRICE_CHANGED"; from: Money; to: Money }
  | { type: "NAME_CHANGED"; from: string; to: string }
  | { type: "DESCRIPTION_CHANGED"; from: string; to: string };
