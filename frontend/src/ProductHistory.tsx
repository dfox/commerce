import { useTranslation } from "react-i18next";
import { httpError } from "./apiError";
import { entityLogPath } from "./EntityLink";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";
import { pagePath, type Page } from "./paging";
import { describeChange, type ProductChange } from "./productChange";
import { ShowMore } from "./ShowMore";
import { usePagedList } from "./usePagedList";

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
    <div className="admin-form">
      <div className="section-header">
        <h3>{t("admin.history")}</h3>
        <a href={entityLogPath({ kind: "products", id: productId })}>{t("entityLog.showEvents")}</a>
      </div>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" && state.items.length > 0 && (
        // Numbered as versions are, from the latest down
        <ol className="product-history" reversed start={state.items[0].version + 1}>
          {state.items.map((version) => (
            <li key={version.version}>
              <div className="product-history-heading">
                <strong>{t("admin.version", { version: version.version })}</strong>
                <span>{new Date(version.changedAt).toLocaleString(i18n.language)}</span>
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
    return <p>{t("admin.createdAs", { name: version.name, price: formatMoney(version.price) })}</p>;
  }
  // A save that changed nothing, or only text in another language, still makes a version
  if (version.changes.length === 0) {
    return <p>{t("admin.noVisibleChanges")}</p>;
  }
  return (
    <ul>
      {version.changes.map((change) => (
        <li key={change.type}>{describeChange(change)}</li>
      ))}
    </ul>
  );
}
