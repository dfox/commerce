import type { Product } from "../product/types";

// Matches Showcase.kt on the server: its products in the order they show, and the version that a
// change to it sends back
export type Showcase = { name: string; version: number; products: Product[] };
