import { httpError, responseError } from "./apiError";
import i18n, { apiFetch } from "./i18n";
import type { Money } from "./money";
import type { Photo } from "./photo";

/** The showcase the shop's home page shows, which is the only one there is for now */
export const HOME_SHOWCASE = "home";

// A product as the shop shows it, which the showcase's products are
export type ShowcaseProduct = {
  id: string;
  sku: string;
  name: string;
  description: string;
  price: Money;
  available: number;
  photos: Photo[];
};

// Matches Showcase.kt on the server: its products in the order they show, and the version that a
// change to it sends back
export type Showcase = { name: string; version: number; products: ShowcaseProduct[] };

export async function fetchShowcase(name: string, signal?: AbortSignal): Promise<Showcase> {
  const response = await apiFetch(`/showcases/${name}`, { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadShowcase"), response);
  }
  return response.json();
}

// The response is ignored, since the page reloads what a change could have affected
async function sendShowcase(method: string, path: string, body: unknown, fallback: string): Promise<void> {
  const response = await apiFetch(path, {
    method,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    throw await responseError(response, fallback);
  }
}

/** Shows `productId` after the showcase's other products, from the version showing */
export function featureProduct(showcase: Showcase, productId: string): Promise<void> {
  return sendShowcase(
    "POST",
    `/admin/showcases/${showcase.name}/products`,
    { version: showcase.version, productId },
    i18n.t("errors.featureProduct"),
  );
}

export function unfeatureProduct(showcase: Showcase, productId: string): Promise<void> {
  return sendShowcase(
    "POST",
    `/admin/showcases/${showcase.name}/products/${productId}/remove`,
    { version: showcase.version },
    i18n.t("errors.unfeatureProduct"),
  );
}

/** Shows the showcase's products in the order of `products`, which holds each of them once */
export function reorderShowcase(showcase: Showcase, products: string[]): Promise<void> {
  return sendShowcase(
    "PUT",
    `/admin/showcases/${showcase.name}/products`,
    { version: showcase.version, products },
    i18n.t("errors.reorderShowcase"),
  );
}
