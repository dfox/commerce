import type { Money } from "./money";
import type { ProductAttribute } from "./attributes";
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

// Matches ProductDetails.kt on the server: a product as its own page shows it, with its attributes
export type ProductDetails = Product & { attributes: ProductAttribute[] };

/** Where `id`'s own page is */
export function productPath(id: string): string {
  return `/product.html?${new URLSearchParams({ id })}`;
}
