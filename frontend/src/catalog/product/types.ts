import type { Money } from "../../types";
import type { Photo } from "../photo/types";
import type { ProductAttribute, ProductAttributeInput } from "../attribute/types";
import type { FamilyDetails } from "../family/types";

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

// Matches ProductChange.kt on the server, which FrontendMirrorTest checks
export type ProductChange =
  | { type: "PRICE_CHANGED"; from: Money; to: Money }
  | { type: "NAME_CHANGED"; from: string; to: string }
  | { type: "DESCRIPTION_CHANGED"; from: string; to: string };

export type ProductText = { name: string; description: string };

export type Translations = Record<string, ProductText>;

export type AdminProduct = {
  id: string;
  version: number;
  sku: string;
  name: string;
  description: string;
  translations: Translations;
  attributes: ProductAttribute[];
  price: Money;
  stock: { onHand: number; reserved: number; available: number };
  photos: Photo[];
  // The family it's in, if it's in one
  familyId: string | null;
};

export type ProductFields = {
  translations: Translations;
  attributes: ProductAttributeInput[];
  // A decimal string, such as "19.99"
  price: string;
};
