import { useEffect, useState } from "react";
import { useTranslation } from "react-i18next";
import { httpError } from "./apiError";
import i18n, { apiFetch } from "./i18n";
import { formatMoney, type Money } from "./money";
import { describeChange, type ProductChange } from "./productChange";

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

type HistoryState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; versions: ProductVersion[] };

async function fetchHistory(productId: string, signal: AbortSignal): Promise<ProductVersion[]> {
  const response = await apiFetch(`/admin/products/${productId}/history`, { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadHistory"), response);
  }
  return response.json();
}

// Every version is rebuilt from the product's events, so this is its whole history. Changing
// the version reloads it, because a save has added one.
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
  const [state, setState] = useState<HistoryState>({ status: "loading" });

  useEffect(() => {
    const controller = new AbortController();

    fetchHistory(productId, controller.signal)
      .then((versions) => setState({ status: "loaded", versions }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [productId, version, i18n.language]);

  return (
    <div className="admin-form">
      <h3>{t("admin.history")}</h3>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" && (
        // The server gives the oldest first, and the latest is the most useful to see first
        <ol className="product-history" reversed>
          {[...state.versions].reverse().map((version) => (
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
