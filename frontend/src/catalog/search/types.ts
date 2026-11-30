/** Matches Facet.kt on the server: an attribute the product list can be narrowed by */
export type Facet = {
  attributeId: string;
  name: string;
  values: { value: string; count: number; picked: boolean }[];
};

/** The attribute values a shopper has picked, which the server matches exactly */
export type Picked = { attributeId: string; value: string }[];
