import { useEffect, useRef, useState, type FormEvent } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { httpError, InvalidProductError, responseError, type ProductProblem } from "./apiError";
import { ErrorBands, useErrorBands } from "./ErrorBands";
import { EventLog } from "./EventLog";
import i18n from "./i18n";
import { formatMoney, formatMoneyInput, parseMoneyInput, type Money } from "./money";
import { PageHeader } from "./PageHeader";

// What prices are typed in, because the server sets the currency of a new price
const STORE_CURRENCY = "USD";

type AdminProduct = {
  id: string;
  version: number;
  sku: string;
  name: string;
  description: string;
  price: Money;
  stock: { onHand: number; reserved: number; available: number };
};

type ProductsState =
  | { status: "loading" }
  | { status: "error"; message: string }
  | { status: "loaded"; products: AdminProduct[] };

type Selection = { kind: "edit"; id: string } | { kind: "new" } | null;

type RunAction = (action: () => Promise<void>) => Promise<void>;

type ProductFields = {
  name: string;
  description: string;
  priceAmount: number;
};

async function fetchProducts(signal?: AbortSignal): Promise<AdminProduct[]> {
  const response = await fetch("/admin/products", { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

async function sendProduct(
  method: string,
  path: string,
  body: unknown,
  fallback: string,
): Promise<AdminProduct> {
  const response = await fetch(path, {
    method,
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(body),
  });
  if (!response.ok) {
    throw await responseError(response, fallback);
  }
  return response.json();
}

function createProduct(sku: string, fields: ProductFields): Promise<AdminProduct> {
  return sendProduct("POST", "/admin/products", { sku, ...fields }, i18n.t("errors.createProduct"));
}

function updateProduct(id: string, version: number, fields: ProductFields): Promise<AdminProduct> {
  return sendProduct(
    "PUT",
    `/admin/products/${id}`,
    { version, ...fields },
    i18n.t("errors.updateProduct"),
  );
}

function changeStock(id: string, change: "receive" | "remove", quantity: number): Promise<AdminProduct> {
  return sendProduct(
    "POST",
    `/admin/products/${id}/stock/${change}`,
    { quantity },
    i18n.t("errors.changeStock"),
  );
}

export function AdminApp() {
  const { t } = useTranslation();
  const [state, setState] = useState<ProductsState>({ status: "loading" });
  const [selection, setSelection] = useState<Selection>(null);
  const [updating, setUpdating] = useState(false);
  const { errors, showError, dismissError } = useErrorBands();

  useEffect(() => {
    document.title = t("admin.pageTitle");
  }, [t]);

  useEffect(() => {
    const controller = new AbortController();

    fetchProducts(controller.signal)
      .then((products) => setState({ status: "loaded", products }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          showError(error.message);
        }
      });

    return () => controller.abort();
  }, []);

  // Reloads whether or not the action worked, because a failure usually means that the page
  // was out of date. For example, a checkout may have reserved the stock being removed.
  async function runAction(action: () => Promise<void>) {
    setUpdating(true);

    try {
      await action();
    } catch (error) {
      showError((error as Error).message);
    }

    try {
      setState({ status: "loaded", products: await fetchProducts() });
    } catch (error) {
      showError((error as Error).message);
    } finally {
      setUpdating(false);
    }
  }

  const selected =
    state.status === "loaded" && selection?.kind === "edit"
      ? state.products.find((product) => product.id === selection.id)
      : undefined;

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <main>
        <PageHeader title={t("admin.title")} link={{ href: "/", label: t("admin.backToShop") }} />
        <div className="columns">
          <section>
            <div className="section-header">
              <h2>{t("products.title")}</h2>
              <ActionButton onClick={() => setSelection({ kind: "new" })}>
                {t("admin.newProduct")}
              </ActionButton>
            </div>
            {state.status === "loading" && <p>{t("loading")}</p>}
            {state.status === "error" && <p>{state.message}</p>}
            {state.status === "loaded" && state.products.length === 0 && (
              <p>{t("products.empty")}</p>
            )}
            {state.status === "loaded" && state.products.length > 0 && (
              <ProductTable
                products={state.products}
                selectedId={selected?.id}
                onEdit={(id) => setSelection({ kind: "edit", id })}
              />
            )}
          </section>
          <section>
            {selection === null && <p>{t("admin.selectProduct")}</p>}
            {selection?.kind === "new" && (
              <ProductPanel
                key="new"
                disabled={updating}
                run={runAction}
                onCreated={(id) => setSelection({ kind: "edit", id })}
              />
            )}
            {selected && (
              // Keyed so that choosing another product starts from its values
              <ProductPanel key={selected.id} product={selected} disabled={updating} run={runAction} />
            )}
          </section>
        </div>
        <EventLog />
      </main>
    </>
  );
}

function ProductTable({
  products,
  selectedId,
  onEdit,
}: {
  products: AdminProduct[];
  selectedId?: string;
  onEdit: (id: string) => void;
}) {
  const { t } = useTranslation();

  return (
    <div className="scrollable">
      <table>
        <thead>
          <tr>
            <th scope="col">{t("products.sku")}</th>
            <th scope="col">{t("products.name")}</th>
            <th scope="col" className="number">{t("products.price")}</th>
            <th scope="col" className="number">{t("admin.onHand")}</th>
            <th scope="col" className="number">{t("admin.reserved")}</th>
            <th scope="col" className="number">{t("products.available")}</th>
            <th scope="col"><span className="visually-hidden">{t("products.actions")}</span></th>
          </tr>
        </thead>
        <tbody>
          {products.map((product) => (
            <tr
              key={product.id}
              className={product.id === selectedId ? "selected" : undefined}
              aria-current={product.id === selectedId ? "true" : undefined}
            >
              <td>{product.sku}</td>
              <td>{product.name}</td>
              <td className="number">{formatMoney(product.price)}</td>
              <td className="number">{product.stock.onHand}</td>
              <td className="number">{product.stock.reserved}</td>
              <td className="number">{product.stock.available}</td>
              <td className="number">
                <ActionButton
                  aria-label={t("admin.editItem", { name: product.name })}
                  onClick={() => onEdit(product.id)}
                >
                  {t("admin.edit")}
                </ActionButton>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

/** Creates a product if there's no [product] to edit, and only an existing one can have stock */
function ProductPanel({
  product,
  disabled,
  run,
  onCreated,
}: {
  product?: AdminProduct;
  disabled: boolean;
  run: RunAction;
  onCreated?: (id: string) => void;
}) {
  const { t } = useTranslation();
  const headingRef = useRef<HTMLHeadingElement>(null);

  // The panel can be a long way from the button that opened it
  useEffect(() => {
    headingRef.current?.focus();
  }, []);

  return (
    <>
      <h2 ref={headingRef} tabIndex={-1}>{product?.name ?? t("admin.newProduct")}</h2>
      <div className="scrollable">
        <ProductForm product={product} disabled={disabled} run={run} onCreated={onCreated} />
        {product && <StockControls product={product} disabled={disabled} run={run} />}
      </div>
    </>
  );
}

function ProductForm({
  product,
  disabled,
  run,
  onCreated,
}: {
  product?: AdminProduct;
  disabled: boolean;
  run: RunAction;
  onCreated?: (id: string) => void;
}) {
  const { t } = useTranslation();
  const [sku, setSku] = useState(product?.sku ?? "");
  const [name, setName] = useState(product?.name ?? "");
  const [description, setDescription] = useState(product?.description ?? "");
  const [price, setPrice] = useState(product ? formatMoneyInput(product.price) : "");
  const [problems, setProblems] = useState<ProductProblem[]>([]);
  // The version that the form's values came from, which reloading the list doesn't change, so
  // that saving can't silently overwrite a change made since
  const [version, setVersion] = useState(product?.version);

  function load(latest: AdminProduct) {
    setName(latest.name);
    setDescription(latest.description);
    setPrice(formatMoneyInput(latest.price));
    setVersion(latest.version);
    setProblems([]);
  }

  async function save() {
    const priceAmount = parseMoneyInput(price, STORE_CURRENCY);
    if (priceAmount === null) {
      throw new InvalidProductError(["INVALID_PRICE"]);
    }
    const fields = { name, description, priceAmount };

    if (product && version !== undefined) {
      load(await updateProduct(product.id, version, fields));
    }
    else {
      onCreated?.((await createProduct(sku, fields)).id);
    }
  }

  function submit(event: FormEvent) {
    event.preventDefault();
    if (disabled) {
      return;
    }
    setProblems([]);
    void run(async () => {
      try {
        await save();
      } catch (error) {
        if (error instanceof InvalidProductError) {
          setProblems(error.problems);
        }
        throw error;
      }
    });
  }

  return (
    <form className="admin-form" onSubmit={submit}>
      {product && product.version !== version && (
        <div className="admin-notice" role="status">
          <p>{t("admin.changedNotice")}</p>
          <ActionButton disabled={disabled} onClick={() => load(product)}>
            {t("admin.loadLatest")}
          </ActionButton>
        </div>
      )}
      <label>
        {t("products.sku")}
        <input
          value={sku}
          readOnly={product !== undefined}
          aria-invalid={problems.includes("INVALID_SKU")}
          onChange={(event) => setSku(event.target.value)}
        />
      </label>
      <label>
        {t("products.name")}
        <input
          value={name}
          aria-invalid={problems.includes("INVALID_NAME")}
          onChange={(event) => setName(event.target.value)}
        />
      </label>
      <label>
        {t("products.description")}
        <textarea
          rows={3}
          value={description}
          aria-invalid={problems.includes("INVALID_DESCRIPTION")}
          onChange={(event) => setDescription(event.target.value)}
        />
      </label>
      <label>
        {t("admin.priceIn", { currency: STORE_CURRENCY })}
        <input
          inputMode="decimal"
          value={price}
          aria-invalid={problems.includes("INVALID_PRICE")}
          onChange={(event) => setPrice(event.target.value)}
        />
      </label>
      <div className="admin-actions">
        <button type="submit" aria-disabled={disabled}>
          {product ? t("admin.save") : t("admin.create")}
        </button>
      </div>
    </form>
  );
}

function StockControls({
  product,
  disabled,
  run,
}: {
  product: AdminProduct;
  disabled: boolean;
  run: RunAction;
}) {
  const { t } = useTranslation();
  const [quantity, setQuantity] = useState("");

  function change(kind: "receive" | "remove") {
    void run(async () => {
      const parsed = Number(quantity);
      if (!Number.isInteger(parsed)) {
        throw new Error(i18n.t("errors.invalidQuantity", { quantity }));
      }
      await changeStock(product.id, kind, parsed);
      setQuantity("");
    });
  }

  return (
    <div className="admin-form">
      <h3>{t("admin.stock")}</h3>
      <dl className="stock-levels">
        <div><dt>{t("admin.onHand")}</dt><dd>{product.stock.onHand}</dd></div>
        <div><dt>{t("admin.reserved")}</dt><dd>{product.stock.reserved}</dd></div>
        <div><dt>{t("products.available")}</dt><dd>{product.stock.available}</dd></div>
      </dl>
      <label>
        {t("admin.quantity")}
        <input
          type="number"
          min={1}
          step={1}
          value={quantity}
          onChange={(event) => setQuantity(event.target.value)}
        />
      </label>
      <div className="admin-actions">
        <ActionButton disabled={disabled} onClick={() => change("receive")}>
          {t("admin.receive")}
        </ActionButton>
        <ActionButton disabled={disabled} onClick={() => change("remove")}>
          {t("admin.remove")}
        </ActionButton>
      </div>
    </div>
  );
}
