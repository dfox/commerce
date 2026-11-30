import type { Money } from "../../types";
import type { Translations } from "../product/types";
import type { ProductAttributeInput, ProductAttribute } from "../attribute/types";

// Matches AdminFamily.kt on the server: a family as an admin sees it. A product hasn't joined if
// adding it stopped part way.
export type AdminFamily = {
  id: string;
  version: number;
  name: string;
  translations: Translations;
  attributes: { attributeId: string; name: string }[];
  products: AdminFamilyProduct[];
};

export type AdminFamilyProduct = {
  id: string;
  sku: string;
  name: string;
  price: Money;
  values: Record<string, string>;
  joined: boolean;
};

/** A product's value for one of the attributes its family's products differ by */
export type FamilyValue = { attributeId: string; value: string };

export type NewVariant = {
  sku: string;
  translations: Translations;
  attributes: ProductAttributeInput[];
  price: string;
  values: FamilyValue[];
};

// Matches FamilyDetails in ProductDetails.kt on the server: a family as one of its products' pages
// shows it. Its options are the attributes its products differ by, in the order they're chosen,
// and each product has a value for each of them, by the attribute's ID.
export type FamilyDetails = {
  id: string;
  name: string;
  description: string;
  options: FamilyOption[];
  products: FamilyProduct[];
};

export type FamilyOption = { attributeId: string; name: string; values: string[] };

export type FamilyProduct = { id: string; values: Record<string, string>; available: number };

/** What the panel's product has that a variant of it starts from */
export type FamilyProductSource = {
  id: string;
  version: number;
  sku: string;
  attributes: ProductAttribute[];
  price: Money;
  familyId: string | null;
};
