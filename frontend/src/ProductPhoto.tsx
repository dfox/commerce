import type { Photo } from "./photo";

/**
 * A product's main photo, the first of `photos`. A product with none gets an empty frame of the
 * same size, so the rows of a list still line up, which a screen reader passes over.
 */
export function ProductPhoto({ photos }: { photos: Photo[] }) {
  const photo = photos[0];
  return photo ? (
    <img className="product-photo" src={photo.url} alt={photo.alt} loading="lazy" />
  ) : (
    <span className="product-photo none" aria-hidden="true" />
  );
}
