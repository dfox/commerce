import { useState } from "react";
import { useTranslation } from "react-i18next";
import type { Photo } from "../published/types";

/**
 * Every photo of the product, one large, with a button for each that shows it. With none, it's
 * an empty frame, which a screen reader passes over.
 */
export function ProductPhotos({ name, photos }: { name: string; photos: Photo[] }) {
  const { t } = useTranslation();
  const [index, setIndex] = useState(0);

  if (photos.length === 0) {
    return <span className="block aspect-square w-full bg-surface" aria-hidden="true" />;
  }
  // The product is read again after an action, so it can have fewer than when this was chosen
  const shown = Math.min(index, photos.length - 1);
  const count = photos.length;

  return (
    <div className="flex flex-col gap-4">
      <img
        className="aspect-square w-full bg-surface object-cover"
        src={photos[shown].url}
        alt={t("products.photoOf", { name: photos[shown].alt, number: shown + 1, count })}
      />
      {count > 1 && (
        <ul className="m-0 grid list-none grid-cols-5 gap-3 p-0">
          {photos.map((photo, photoIndex) => (
            <li key={photo.id}>
              <button
                type="button"
                className={`block w-full cursor-pointer border border-solid bg-transparent p-0 ${photoIndex === shown ? "border-ink" : "border-transparent"}`}
                aria-label={t("products.showPhoto", { number: photoIndex + 1 })}
                aria-current={photoIndex === shown ? "true" : undefined}
                onClick={() => setIndex(photoIndex)}
              >
                <img className="block aspect-square w-full object-cover" src={photo.url} alt="" />
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
