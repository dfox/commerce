import { useEffect, useRef } from "react";
import { useTranslation } from "react-i18next";
import { ProductHistory } from "../backoffice/ProductHistory";
import { FamilyControls } from "../catalog/family/FamilyControls";
import { FeatureControls } from "../catalog/showcase/FeaturedProducts";
import type { ShowcaseState } from "../catalog/showcase/useShowcase";
import type { AdminProduct } from "../catalog/product/types";
import { ProductForm } from "../catalog/product/ProductForm";
import { StockControls } from "../catalog/product/StockControls";
import { PhotoControls } from "../catalog/photo/PhotoControls";
import type { RunAction } from "../useAction";

/** Creates a product if there's no [product] to edit, and only an existing one can have stock */
export function ProductPanel({
  product,
  showcase,
  disabled,
  run,
  onError,
  onCreated,
  onEdit,
}: {
  product?: AdminProduct;
  // The home page's showcase, which the product can be featured on once it exists
  showcase?: ShowcaseState;
  disabled: boolean;
  run: RunAction;
  onError: (message: string) => void;
  onCreated?: (id: string) => void;
  // Chooses another product to edit, such as one of its variants
  onEdit?: (id: string) => void;
}) {
  const { t } = useTranslation();
  const headingRef = useRef<HTMLHeadingElement>(null);

  // The panel can be a long way from the button that opened it
  useEffect(() => {
    headingRef.current?.focus();
  }, []);

  return (
    <>
      <h2 ref={headingRef} tabIndex={-1} className="m-0 text-2xl font-semibold">{product?.name ?? t("admin.newProduct")}</h2>
      <div className="flex flex-col gap-8">
        <ProductForm product={product} disabled={disabled} run={run} onError={onError} onCreated={onCreated} />
        {product && <PhotoControls product={product} disabled={disabled} run={run} />}
        {product && <StockControls product={product} disabled={disabled} run={run} />}
        {product && onEdit && <FamilyControls product={product} disabled={disabled} run={run} onError={onError} onEdit={onEdit} />}
        {product && showcase && <FeatureControls productId={product.id} state={showcase} disabled={disabled} run={run} />}
        {product && <ProductHistory productId={product.id} version={product.version} onError={onError} />}
      </div>
    </>
  );
}
