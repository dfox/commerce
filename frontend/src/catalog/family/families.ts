import type { FamilyDetails, FamilyOption, FamilyProduct } from "./types";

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
