import { useEffect, useId, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import type { Photo } from "./photo";
import { ProductPhoto } from "./ProductPhoto";

/**
 * A product's main photo, which opens all of its photos in a dialog, since the shop has no page
 * for each product. A product with no photos shows the empty frame, with nothing to open. A
 * `large` one fills its width, square, as a product card shows it.
 *
 * The dialog is only in the page while it's open. A browser loads an image even when it's hidden,
 * so a list with a closed dialog on every row would load every photo of every product.
 */
export function PhotoGallery({ name, photos, large = false }: { name: string; photos: Photo[]; large?: boolean }) {
  const { t } = useTranslation();
  const [open, setOpen] = useState(false);
  const openerRef = useRef<HTMLButtonElement>(null);

  if (photos.length === 0) {
    return large ? <span className="block aspect-square w-full bg-surface" aria-hidden="true" /> : <ProductPhoto />;
  }

  return (
    <>
      <button
        ref={openerRef}
        type="button"
        className={large ? "photo-opener block w-full overflow-hidden rounded-none bg-surface" : "photo-opener"}
        aria-haspopup="dialog"
        aria-label={t("products.showPhotos", { name, count: photos.length })}
        onClick={() => setOpen(true)}
      >
        {large ? (
          <img
            className="aspect-square w-full object-cover transition-transform duration-500 hover:scale-105"
            src={photos[0].url}
            alt={photos[0].alt}
            loading="lazy"
          />
        ) : (
          <ProductPhoto photo={photos[0]} />
        )}
      </button>
      {open && (
        <PhotoDialog
          name={name}
          photos={photos}
          onClose={() => {
            setOpen(false);
            openerRef.current?.focus();
          }}
        />
      )}
    </>
  );
}

/**
 * Every one of [photos], one at a time, starting with the first. It's modal, so focus stays inside
 * it, and Escape closes it as the Close button does.
 */
function PhotoDialog({ name, photos, onClose }: { name: string; photos: Photo[]; onClose: () => void }) {
  const { t } = useTranslation();
  const [index, setIndex] = useState(0);
  const dialogRef = useRef<HTMLDialogElement>(null);
  const headingId = useId();

  // Strict mode runs this twice, and opening an open dialog is refused
  useEffect(() => {
    const dialog = dialogRef.current;
    if (dialog && !dialog.open) {
      dialog.showModal();
    }
  }, []);

  // The photos are read again with the list, so the product can have fewer than when this opened
  const shown = Math.min(index, photos.length - 1);
  const number = shown + 1;
  const count = photos.length;

  return (
    <dialog ref={dialogRef} className="photo-gallery" aria-labelledby={headingId} onClose={onClose}>
      <div className="photo-gallery-header">
        <h2 id={headingId}>{name}</h2>
        <button type="button" onClick={() => dialogRef.current?.close()}>
          {t("products.closePhotos")}
        </button>
      </div>
      <img
        className="photo-gallery-photo"
        src={photos[shown].url}
        alt={t("products.photoOf", { name: photos[shown].alt, number, count })}
      />
      {count > 1 && (
        <>
          <div className="photo-gallery-steps">
            <ActionButton disabled={shown === 0} onClick={() => setIndex(shown - 1)}>
              {t("products.previousPhoto")}
            </ActionButton>
            <p role="status">{t("products.photoPosition", { number, count })}</p>
            <ActionButton disabled={shown === count - 1} onClick={() => setIndex(shown + 1)}>
              {t("products.nextPhoto")}
            </ActionButton>
          </div>
          <ul className="photo-gallery-thumbnails">
            {photos.map((photo, photoIndex) => (
              <li key={photo.id}>
                <button
                  type="button"
                  aria-label={t("products.showPhoto", { number: photoIndex + 1 })}
                  aria-current={photoIndex === shown ? "true" : undefined}
                  onClick={() => setIndex(photoIndex)}
                >
                  <img src={photo.url} alt="" />
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
    </dialog>
  );
}
