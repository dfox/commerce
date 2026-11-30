/** Where `id`'s own page is */
export function productPath(id: string): string {
  return `/product.html?${new URLSearchParams({ id })}`;
}
