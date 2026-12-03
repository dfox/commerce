import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "../ui/ActionButton";
import { AttributesTable } from "../catalog/attribute/AttributesTable";
import { ErrorBands, useErrorBands } from "../ui/ErrorBands";
import i18n from "../i18n";
import { OrdersTable } from "../sales/order/OrdersTable";
import { PageHeader } from "../ui/PageHeader";
import { SignOutForm } from "../backoffice/SignOutForm";
import { Pager } from "../ui/Pager";
import { NoProducts } from "../catalog/product/NoProducts";
import { SearchBox } from "../catalog/search/SearchBox";
import { RevenuePanel } from "../reporting/RevenuePanel";
import { SalesTable } from "../reporting/SalesTable";
import { DeadLettersView } from "../backoffice/DeadLettersView";
import { ACTIONS, tabClass } from "../ui/ui";
import { FeaturedProducts } from "../catalog/showcase/FeaturedProducts";
import { HOME_SHOWCASE } from "../catalog/showcase/showcase";
import { useShowcase } from "../catalog/showcase/useShowcase";
import { usePages } from "../usePages";
import { rebuildSearch } from "../catalog/search/searchApi";
import { fetchAdminProducts, fetchAdminProduct } from "../catalog/product/adminProductApi";
import { AdminProductTable } from "../catalog/product/AdminProductTable";
import { ProductPanel } from "./ProductPanel";
import { useAction, type RunAction } from "../useAction";
import { useLoad } from "../useLoad";

type Selection = { kind: "edit"; id: string } | { kind: "new" } | null;

export function AdminApp() {
  const { t } = useTranslation();
  const [selection, setSelection] = useState<Selection>(null);
  const [view, setView] = useState<View>("products");
  const [ordersVersion, setOrdersVersion] = useState(0);
  const { errors, showError, dismissError } = useErrorBands();
  useEffect(() => {
    document.title = t("admin.pageTitle");
  }, [t]);

  const [query, setQuery] = useState("");
  const products = usePages((after, signal) => fetchAdminProducts(after, query, signal), 0, showError, query);
  const { state } = products;
  const productTableRef = useRef<HTMLTableElement>(null);
  const showcase = useShowcase(HOME_SHOWCASE);
  const selectedId = selection?.kind === "edit" ? selection.id : null;

  // The product being edited can be on a page that isn't showing, so it's read on its own
  const read = useLoad(
    (signal) => (selectedId === null ? Promise.resolve(null) : fetchAdminProduct(selectedId, signal)),
    [selectedId, i18n.language],
    showError,
  );
  // Reloads whether or not the action worked, because a failure usually means that the page
  // was out of date. For example, a checkout may have reserved the stock being removed.
  const actions = useAction(showError, async () => {
    await Promise.all([products.reload(), read.reload(), showcase.reload()]);
  });
  const run: RunAction = async (action) => {
    await actions.run(action);
  };
  const updating = actions.running;

  // Until the newly selected product loads, the panel waits rather than showing the last one
  const selected = read.state.status === "loaded" ? read.state.value : null;
  const editing = selected !== null && selected.id === selectedId ? selected : undefined;

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <PageHeader
        title={t("admin.title")}
        links={[
          { href: "/admin/events", label: t("eventLog.title") },
          { href: "/admin/log", label: t("entityLog.title") },
          { href: "/admin/records", label: t("records.title") },
          { href: "/", label: t("admin.backToShop") },
        ]}
        actions={<SignOutForm />}
      />
      {/* The page scrolls, and the panel beside the views stays in sight */}
      <main className="mx-auto block h-auto max-w-screen-2xl px-4 py-8 sm:px-6">
        <div
          role="group"
          aria-label={t("admin.views")}
          className="mb-8 flex flex-wrap gap-x-8 gap-y-2 border-x-0 border-t-0 border-b border-solid border-line"
        >
          {VIEWS.map((option) => (
            <ActionButton key={option} className={tabClass(view === option)} aria-pressed={view === option} onClick={() => setView(option)}>
              {viewTitle(option)}
            </ActionButton>
          ))}
        </div>
        <div className="grid grid-cols-1 gap-12 lg:grid-cols-[minmax(0,1fr)_minmax(22rem,36%)]">
          <section className="min-w-0">
            <div className="mb-6 flex flex-wrap items-center justify-between gap-4">
              <h2 className="m-0 text-3xl font-semibold">{viewTitle(view)}</h2>
              {view === "products" && (
                <div className={ACTIONS}>
                  <ActionButton variant="primary" onClick={() => setSelection({ kind: "new" })}>
                    {t("admin.newProduct")}
                  </ActionButton>
                  <ActionButton variant="secondary" disabled={updating} onClick={() => void run(rebuildSearch)}>
                    {t("admin.rebuildSearch")}
                  </ActionButton>
                </div>
              )}
            </div>
            {view === "featured" && <FeaturedProducts state={showcase.state} disabled={updating} run={run} />}
            {view === "attributes" && <AttributesTable onError={showError} />}
            {view === "orders" && <OrdersTable version={ordersVersion} onError={showError} />}
            {view === "sales" && <SalesTable version={ordersVersion} onError={showError} />}
            {view === "deadLetters" && <DeadLettersView onError={showError} />}
            {view === "products" && (
              <>
                <div className="mb-6 max-w-md">
                  <SearchBox onSearch={setQuery} hint={t("admin.searchProducts")} />
                </div>
                {state.status === "loading" && <p>{t("loading")}</p>}
                {state.status === "error" && <p>{state.message}</p>}
                {state.status === "loaded" && state.items.length === 0 && <NoProducts query={query} />}
                {state.status === "loaded" && state.items.length > 0 && (
                  <>
                    <AdminProductTable
                      ref={productTableRef}
                      products={state.items}
                      selectedId={selectedId ?? undefined}
                      onEdit={(id) => setSelection({ kind: "edit", id })}
                    />
                    <Pager pages={products} label={t("paging.productPages")} top={productTableRef} />
                  </>
                )}
              </>
            )}
          </section>
          <section className="flex min-w-0 flex-col gap-8 self-start lg:sticky lg:top-24 lg:max-h-[calc(100dvh-7rem)] lg:overflow-y-auto">
            <RevenuePanel onChange={() => setOrdersVersion((version) => version + 1)} />
            {selection === null && <p className="m-0 text-muted">{t("admin.selectProduct")}</p>}
            {selection?.kind === "new" && (
              <ProductPanel
                key="new"
                disabled={updating}
                run={run}
                onError={showError}
                onCreated={(id) => setSelection({ kind: "edit", id })}
              />
            )}
            {editing && (
              // Keyed so that choosing another product starts from its values
              <ProductPanel
                key={editing.id}
                product={editing}
                showcase={showcase.state}
                disabled={updating}
                run={run}
                onError={showError}
                onEdit={(id) => setSelection({ kind: "edit", id })}
              />
            )}
          </section>
        </div>
      </main>
    </>
  );
}

type View = "products" | "featured" | "attributes" | "orders" | "sales" | "deadLetters";

const VIEWS: View[] = ["products", "featured", "attributes", "orders", "sales", "deadLetters"];

function viewTitle(view: View): string {
  switch (view) {
    case "products":
      return i18n.t("products.title");
    case "featured":
      return i18n.t("admin.featured");
    case "attributes":
      return i18n.t("admin.attributes");
    case "orders":
      return i18n.t("admin.orders");
    case "sales":
      return i18n.t("admin.sales");
    case "deadLetters":
      return i18n.t("admin.deadLetters");
  }
}
