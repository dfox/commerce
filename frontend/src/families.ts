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

/**
 * The product that choosing `value` for `attributeId` gives a shopper looking at `current`, or
 * undefined if it can't be chosen, since no product with it is in stock. It has what's chosen for
 * the options before that one, and as many as it can of those after, the earlier ones first. So a
 * color can be chosen whichever size is, but only the sizes it comes in can be chosen with it. If
 * later choices always had to stay as they are, some products could never be reached.
 */
export function productChoosing(
  { options, products }: FamilyDetails,
  current: FamilyProduct,
  attributeId: string,
  value: string,
): FamilyProduct | undefined {
  const index = options.findIndex((option) => option.attributeId === attributeId);
  const isSame = (product: FamilyProduct, option: FamilyOption) =>
    product.values[option.attributeId] === current.values[option.attributeId];

  const candidates = products.filter(
    (product) =>
      product.available > 0 &&
      product.values[attributeId] === value &&
      options.slice(0, index).every((option) => isSame(product, option)),
  );
  return options.slice(index + 1).reduce((left, option) => {
    const same = left.filter((product) => isSame(product, option));
    return same.length > 0 ? same : left;
  }, candidates)[0];
}
