import type { Money } from "../../types";
import type { Photo } from "../../catalog/photo/types";
import type { ProductChange } from "../../catalog/product/types";

export type CartItem = {
  productId: string;
  // The product's current version, sent back to acknowledge the changes shown with it
  productVersion: number;
  sku: string;
  name: string;
  description: string;
  quantity: number;
  unitPrice: Money;
  lineTotal: Money;
  updatedAt: string;
  // What's different about the product since it was added or last acknowledged
  changes: ProductChange[];
  photos: Photo[];
};

export type Cart = {
  id: string;
  items: CartItem[];
  total: Money;
};
