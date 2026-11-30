import { useTranslation } from "react-i18next";
import { HEADING, PANEL } from "../ui/ui";
import { httpError } from "../apiError";
import { entityLogPath } from "../events/EntityLink";
import i18n, { apiFetch } from "../i18n";
import { formatMoney, type Money } from "../money";
import { pagePath, type Page } from "../paging";
import { describeChange, type ProductChange } from "../catalog/product/productChange";
import { ShowMore } from "../ui/ShowMore";
import { usePagedList } from "../usePagedList";

// Matches AdminProductVersion.kt on the server
type ProductVersion = {
  version: number;
  changedAt: string;
  sku: string;
  name: string;
  description: string;
  price: Money;
  // What's different from the version before, in this language. Empty for the first version.
  changes: ProductChange[];
};

async function fetchHistory(productId: string, after: string | null, signal?: AbortSignal): Promise<Page<ProductVersion>> {
  const response = await apiFetch(pagePath(`/admin/products/${productId}/history`, after), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadHistory"), response);
  }
  return response.json();
}

// The server gives the latest version first, a page at a time. Changing the version reloads it,
// because a save has added one, and another product is another list, so it starts again.
export function ProductHistory({
  productId,
  version,
  onError,
}: {
  productId: string;
  version: number;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  const list = usePagedList(
    (after: string | null, signal?: AbortSignal) => fetchHistory(productId, after, signal),
    version,
    onError,
    productId,
  );
  const { state } = list;

  return (
    <div className={PANEL}>
      <div className="flex flex-wrap items-baseline justify-between gap-4">
        <h3 className={HEADING}>{t("admin.history")}</h3>
        <a href={entityLogPath({ kind: "products", id: productId })} className="text-sm text-ink">{t("entityLog.showEvents")}</a>
      </div>
      {state.status === "loading" && <p className="m-0">{t("loading")}</p>}
      {state.status === "error" && <p className="m-0">{state.message}</p>}
      {state.status === "loaded" && state.items.length > 0 && (
        // Numbered as versions are, from the latest down
        <ol className="m-0 flex list-none flex-col p-0 text-sm" reversed start={state.items[0].version + 1}>
          {state.items.map((version) => (
            <li key={version.version} className="flex flex-col gap-1 border-x-0 border-t-0 border-b border-solid border-line py-3">
              <div className="flex flex-wrap items-baseline justify-between gap-2">
                <strong className="font-medium">{t("admin.version", { version: version.version })}</strong>
                <span className="text-muted">{new Date(version.changedAt).toLocaleString(i18n.language)}</span>
              </div>
              <VersionChanges version={version} />
            </li>
          ))}
        </ol>
      )}
      <ShowMore list={list} label={t("paging.showMoreVersions")} />
    </div>
  );
}

function VersionChanges({ version }: { version: ProductVersion }) {
  const { t } = useTranslation();

  if (version.version === 0) {
    return <p className="m-0 text-muted">{t("admin.createdAs", { name: version.name, price: formatMoney(version.price) })}</p>;
  }
  // A save that changed nothing, or only text in another language, still makes a version
  if (version.changes.length === 0) {
    return <p className="m-0 text-muted">{t("admin.noVisibleChanges")}</p>;
  }
  return (
    <ul className="m-0 list-disc pl-5 text-muted">
      {version.changes.map((change) => (
        <li key={change.type}>{describeChange(change)}</li>
      ))}
    </ul>
  );
}
