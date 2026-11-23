import type { Money } from "./money";
import type { Photo } from "./photo";

// Matches Product.kt on the server: a product as the shop shows it, with how many can still be
// added to a cart
export type Product = {
  id: string;
  sku: string;
  name: string;
  description: string;
  price: Money;
  available: number;
  photos: Photo[];
};
