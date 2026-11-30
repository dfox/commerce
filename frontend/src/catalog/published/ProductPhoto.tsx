import type { Photo } from "./types";

/**
 * A product's main photo, cropped to the same shape whatever its own, and `small` in a list of
 * lines. Without one it's an empty frame of the same size, so the rows of a list still line up,
 * which a screen reader passes over.
 */
export function ProductPhoto({ photo, small = false }: { photo?: Photo | null; small?: boolean }) {
  const size = `block aspect-[4/3] bg-surface object-cover ${small ? "w-10" : "w-16"}`;
  return photo ? (
    <img className={size} src={photo.url} alt={photo.alt} loading="lazy" />
  ) : (
    <span className={size} aria-hidden="true" />
  );
}
