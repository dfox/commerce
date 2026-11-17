import type { Photo } from "./photo";

/**
 * A product's main photo. Without one it's an empty frame of the same size, so the rows of a list
 * still line up, which a screen reader passes over.
 */
export function ProductPhoto({ photo }: { photo?: Photo | null }) {
  return photo ? (
    <img className="product-photo" src={photo.url} alt={photo.alt} loading="lazy" />
  ) : (
    <span className="product-photo none" aria-hidden="true" />
  );
}
