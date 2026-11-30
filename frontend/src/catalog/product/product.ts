import type { Money } from "../../money";
import type { ProductAttribute } from "../attribute/attributes";
import type { FamilyDetails } from "../family/families";
import type { Photo } from "../photo/photo";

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

// Matches Listing.kt on the server: one entry of the shop's list, which is a product or a whole
// family. A family's has the ID and photos of the product showing for it, its own name, the lowest
// of its prices and how many are available of them all.
export type Listing = Product & {
  family: {
    id: string;
    // The IDs of its products
    products: string[];
    pricesDiffer: boolean;
    // How many values its products have for each attribute they differ by
    options: { attributeId: string; name: string; count: number }[];
  } | null;
};

// Matches ProductDetails.kt on the server: a product as its own page shows it, with its attributes
// and its family, if it's in one
export type ProductDetails = Product & { attributes: ProductAttribute[]; family: FamilyDetails | null };

/** Where `id`'s own page is */
export function productPath(id: string): string {
  return `/product.html?${new URLSearchParams({ id })}`;
}
