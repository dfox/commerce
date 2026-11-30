/** Matches Attribute.kt on the server. `name` is in the page's language, and `names` in every one. */
export type Attribute = {
  id: string;
  version: number;
  name: string;
  names: Record<string, string>;
};

/** Matches ProductAttribute.kt on the server: a product's values for one attribute */
export type ProductAttribute = { attributeId: string; name: string; values: string[] };

/** A product's values for one attribute, as they're sent to the server */
export type ProductAttributeInput = { attributeId: string; values: string[] };
