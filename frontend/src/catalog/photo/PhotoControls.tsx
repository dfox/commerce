import { useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../../ui/ActionButton";
import { ACTIONS, HEADING, LABEL, PANEL } from "../../ui/ui";
import { moved } from "../../moved";
import type { AdminProduct } from "../product/types";
import { addPhoto, removePhoto, reorderPhotos } from "../product/adminProductApi";
import { uploadPhoto } from "./photoApi";
import type { RunAction } from "../../useAction";

/**
 * The product's photos in the order they show, which can be moved, removed and added to. Each
 * change is made from the version showing, so one made from out of date photos is refused.
 */
export function PhotoControls({
  product,
  disabled,
  run,
}: {
  product: AdminProduct;
  disabled: boolean;
  run: RunAction;
}) {
  const { t } = useTranslation();
  const headingRef = useRef<HTMLHeadingElement>(null);
  const fileRef = useRef<HTMLInputElement>(null);
  // Whether the last photo chosen came while another change was saving, so it wasn't added
  const [skipped, setSkipped] = useState(false);
  const ids = product.photos.map((photo) => photo.id);

  function add(file: File) {
    void run(async () => {
      try {
        await addPhoto(product.id, product.version, await uploadPhoto(file));
      } finally {
        // So choosing the same file again still adds it
        if (fileRef.current) {
          fileRef.current.value = "";
        }
      }
    });
  }

  async function remove(photoId: string) {
    await run(() => removePhoto(product.id, product.version, photoId).then(() => undefined));
    // The button that was pressed has gone with its photo
    headingRef.current?.focus();
  }

  function move(index: number, by: number) {
    void run(() => reorderPhotos(product.id, product.version, moved(ids, index, by)).then(() => undefined));
  }

  return (
    <div className={PANEL}>
      <h3 ref={headingRef} tabIndex={-1} className={HEADING}>{t("admin.photos")}</h3>
      {product.photos.length === 0 && <p className="m-0 text-muted">{t("admin.noPhotos")}</p>}
      {product.photos.length > 0 && (
        <ol className="m-0 flex list-none flex-col gap-3 p-0">
          {product.photos.map((photo, index) => {
            const number = index + 1;
            return (
              <li key={photo.id} className="flex flex-wrap items-center gap-4">
                <img
                  className="block aspect-square w-20 bg-surface object-cover"
                  src={photo.url}
                  alt={t("admin.photoNumber", { name: photo.alt, number })}
                />
                <div className={ACTIONS}>
                  <ActionButton
                    variant="small"
                    disabled={disabled || index === 0}
                    aria-label={t("admin.movePhotoEarlier", { number })}
                    onClick={() => move(index, -1)}
                  >
                    {t("admin.earlier")}
                  </ActionButton>
                  <ActionButton
                    variant="small"
                    disabled={disabled || index === product.photos.length - 1}
                    aria-label={t("admin.movePhotoLater", { number })}
                    onClick={() => move(index, 1)}
                  >
                    {t("admin.later")}
                  </ActionButton>
                  <ActionButton
                    variant="small"
                    disabled={disabled}
                    aria-label={t("admin.removePhoto", { number })}
                    onClick={() => void remove(photo.id)}
                  >
                    {t("admin.remove")}
                  </ActionButton>
                </div>
              </li>
            );
          })}
        </ol>
      )}
      <label className={LABEL}>
        {t("admin.addPhoto")}
        <input
          className="font-sans text-sm normal-case tracking-normal text-ink"
          ref={fileRef}
          type="file"
          accept="image/jpeg,image/png,image/webp"
          aria-disabled={disabled}
          onChange={(event) => {
            const file = event.target.files?.[0];
            setSkipped(file !== undefined && disabled);
            if (file && !disabled) {
              add(file);
            }
            else {
              // So choosing the same file again still counts as a change
              event.target.value = "";
            }
          }}
        />
      </label>
      {skipped && <p role="status" className="m-0">{t("admin.photoWhileSaving")}</p>}
    </div>
  );
}
