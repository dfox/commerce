import { useEffect, useRef, useState, type FormEvent, type Ref } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import { AttributeFields } from "./AttributeFields";
import {
  attributeInputs,
  fetchEveryAttribute,
  type Attribute,
  type ProductAttribute,
  type ProductAttributeInput,
} from "./attributes";
import { AttributesTable } from "./AttributesTable";
import { fetchFacets } from "./facets";
import { httpError, InvalidProductError, responseError, type FieldProblem } from "./apiError";
import { ErrorBands, useErrorBands } from "./ErrorBands";
import i18n, { apiFetch, DEFAULT_LANGUAGE, LANGUAGES } from "./i18n";
import { formatMoney, formatMoneyInput, parseMoneyInput, type Money } from "./money";
import { OrdersTable } from "./OrdersTable";
import type { Photo } from "./photo";
import { ProductPhoto } from "./ProductPhoto";
import { pagePath, type Page } from "./paging";
import { PageHeader } from "./PageHeader";
import { Pager } from "./Pager";
import { ProductHistory } from "./ProductHistory";
import { NoProducts } from "./ProductList";
import { SearchBox } from "./SearchBox";
import { RevenuePanel } from "./RevenuePanel";
import { SalesTable } from "./SalesTable";
import { DeadLettersView } from "./DeadLettersView";
import { FeatureControls, FeaturedProducts } from "./FeaturedProducts";
import { moved } from "./moved";
import { HOME_SHOWCASE } from "./showcase";
import { useShowcase, type ShowcaseState } from "./useShowcase";
import { usePages } from "./usePages";

// What prices are typed in, because the server sets the currency of a new price
const STORE_CURRENCY = "USD";

type ProductText = { name: string; description: string };

type Translations = Record<string, ProductText>;

type AdminProduct = {
  id: string;
  version: number;
  sku: string;
  name: string;
  description: string;
  translations: Translations;
  attributes: ProductAttribute[];
  price: Money;
  stock: { onHand: number; reserved: number; available: number };
  photos: Photo[];
};

type Selection = { kind: "edit"; id: string } | { kind: "new" } | null;

type RunAction = (action: () => Promise<void>) => Promise<void>;

type ProductFields = {
  translations: Translations;
  attributes: ProductAttributeInput[];
  // A decimal string, such as "19.99"
  price: string;
};

async function fetchProducts(
  after: string | null,
  query: string,
  signal?: AbortSignal,
): Promise<Page<AdminProduct>> {
  const response = await apiFetch(pagePath("/admin/products", after, query), { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

// The product being edited can be on a page that isn't showing, so it's loaded on its own
async function fetchProduct(id: string, signal?: AbortSignal): Promise<AdminProduct> {
  const response = await apiFetch(`/admin/products/${id}`, { signal });
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadProducts"), response);
  }
  return response.json();
}

// The search is kept up from the products topic, so writing it again from there puts right one
// that has fallen out of step
async function rebuildSearch(): Promise<void> {
  const response = await apiFetch("/admin/search/rebuild", { method: "POST" });
  if (!response.ok) {
    throw httpError(i18n.t("errors.rebuildSearch"), response);
  }
}

async function sendProduct(
  method: string,
  path: string,
  body: unknown,
  fallback: string,
): Promise<AdminProduct> {
  const response = await apiFetch(path, {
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

// The file goes as it is, and the server judges its type from its bytes
async function uploadPhoto(file: File): Promise<string> {
  const response = await apiFetch("/admin/photos", {
    method: "POST",
    headers: { "Content-Type": file.type || "application/octet-stream" },
    body: file,
  });
  if (!response.ok) {
    throw await responseError(response, i18n.t("errors.uploadPhoto"));
  }
  const uploaded: { id: string } = await response.json();
  return uploaded.id;
}

function addPhoto(id: string, version: number, photoId: string): Promise<AdminProduct> {
  return sendProduct("POST", `/admin/products/${id}/photos`, { version, photoId }, i18n.t("errors.addPhoto"));
}

function removePhoto(id: string, version: number, photoId: string): Promise<AdminProduct> {
  return sendProduct(
    "POST",
    `/admin/products/${id}/photos/${photoId}/remove`,
    { version },
    i18n.t("errors.removePhoto"),
  );
}

function reorderPhotos(id: string, version: number, photos: string[]): Promise<AdminProduct> {
  return sendProduct("PUT", `/admin/products/${id}/photos`, { version, photos }, i18n.t("errors.reorderPhotos"));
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
  const [selection, setSelection] = useState<Selection>(null);
  const [selected, setSelected] = useState<AdminProduct | null>(null);
  const [view, setView] = useState<View>("products");
  const [ordersVersion, setOrdersVersion] = useState(0);
  const [updating, setUpdating] = useState(false);
  const { errors, showError, dismissError } = useErrorBands();
  useEffect(() => {
    document.title = t("admin.pageTitle");
  }, [t]);

  const [query, setQuery] = useState("");
  const products = usePages((after, signal) => fetchProducts(after, query, signal), 0, showError, query);
  const { state } = products;
  const productTableRef = useRef<HTMLTableElement>(null);
  const showcase = useShowcase(HOME_SHOWCASE);
  const selectedId = selection?.kind === "edit" ? selection.id : null;

  useEffect(() => {
    if (selectedId === null) {
      return;
    }
    const controller = new AbortController();

    fetchProduct(selectedId, controller.signal)
      .then(setSelected)
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          showError(error.message);
        }
      });

    return () => controller.abort();
  }, [selectedId, i18n.language]);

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
      await Promise.all([
        products.reload(),
        selectedId === null ? null : fetchProduct(selectedId).then(setSelected),
        showcase.reload(),
      ]);
    } catch (error) {
      showError((error as Error).message);
    } finally {
      setUpdating(false);
    }
  }

  // Until the newly selected product loads, the panel waits rather than showing the last one
  const editing = selected !== null && selected.id === selectedId ? selected : undefined;

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <main>
        <PageHeader
          title={t("admin.title")}
          links={[
            { href: "/admin/events", label: t("eventLog.title") },
            { href: "/admin/log", label: t("entityLog.title") },
            { href: "/", label: t("admin.backToShop") },
          ]}
        />
        <div className="columns">
          <section>
            <div className="section-header">
              <h2>{viewTitle(view)}</h2>
              <div className="admin-actions">
                {view === "products" && (
                  <>
                    <ActionButton onClick={() => setSelection({ kind: "new" })}>
                      {t("admin.newProduct")}
                    </ActionButton>
                    <ActionButton disabled={updating} onClick={() => void runAction(rebuildSearch)}>
                      {t("admin.rebuildSearch")}
                    </ActionButton>
                  </>
                )}
                <ActionButton aria-pressed={view === "products"} onClick={() => setView("products")}>
                  {t("products.title")}
                </ActionButton>
                <ActionButton aria-pressed={view === "featured"} onClick={() => setView("featured")}>
                  {t("admin.featured")}
                </ActionButton>
                <ActionButton aria-pressed={view === "attributes"} onClick={() => setView("attributes")}>
                  {t("admin.attributes")}
                </ActionButton>
                <ActionButton aria-pressed={view === "orders"} onClick={() => setView("orders")}>
                  {t("admin.orders")}
                </ActionButton>
                <ActionButton aria-pressed={view === "sales"} onClick={() => setView("sales")}>
                  {t("admin.sales")}
                </ActionButton>
                <ActionButton aria-pressed={view === "deadLetters"} onClick={() => setView("deadLetters")}>
                  {t("admin.deadLetters")}
                </ActionButton>
              </div>
            </div>
            {view === "featured" && <FeaturedProducts state={showcase.state} disabled={updating} run={runAction} />}
            {view === "attributes" && <AttributesTable onError={showError} />}
            {view === "orders" && <OrdersTable version={ordersVersion} onError={showError} />}
            {view === "sales" && <SalesTable version={ordersVersion} onError={showError} />}
            {view === "deadLetters" && <DeadLettersView onError={showError} />}
            {view === "products" && (
              <>
                <SearchBox onSearch={setQuery} />
                {state.status === "loading" && <p>{t("loading")}</p>}
                {state.status === "error" && <p>{state.message}</p>}
                {state.status === "loaded" && state.items.length === 0 && <NoProducts query={query} />}
                {state.status === "loaded" && state.items.length > 0 && (
                  <>
                    <ProductTable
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
          <section>
            <RevenuePanel onChange={() => setOrdersVersion((version) => version + 1)} />
            {selection === null && <p>{t("admin.selectProduct")}</p>}
            {selection?.kind === "new" && (
              <ProductPanel
                key="new"
                disabled={updating}
                run={runAction}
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
                run={runAction}
                onError={showError}
              />
            )}
          </section>
        </div>
      </main>
    </>
  );
}

type View = "products" | "featured" | "attributes" | "orders" | "sales" | "deadLetters";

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

function ProductTable({
  ref,
  products,
  selectedId,
  onEdit,
}: {
  ref: Ref<HTMLTableElement>;
  products: AdminProduct[];
  selectedId?: string;
  onEdit: (id: string) => void;
}) {
  const { t } = useTranslation();

  return (
    <div className="scrollable">
      <table ref={ref}>
        <thead>
          <tr>
            <th scope="col"><span className="visually-hidden">{t("products.photo")}</span></th>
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
              <td><ProductPhoto photo={product.photos[0]} /></td>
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
  showcase,
  disabled,
  run,
  onError,
  onCreated,
}: {
  product?: AdminProduct;
  // The home page's showcase, which the product can be featured on once it exists
  showcase?: ShowcaseState;
  disabled: boolean;
  run: RunAction;
  onError: (message: string) => void;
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
        <ProductForm product={product} disabled={disabled} run={run} onError={onError} onCreated={onCreated} />
        {product && <PhotoControls product={product} disabled={disabled} run={run} />}
        {product && <StockControls product={product} disabled={disabled} run={run} />}
        {product && showcase && <FeatureControls productId={product.id} state={showcase} disabled={disabled} run={run} />}
        {product && <ProductHistory productId={product.id} version={product.version} onError={onError} />}
      </div>
    </>
  );
}

/** Every language the form offers, as well as any that the product already has */
export function editableTexts(translations: Translations = {}): Translations {
  const empty = Object.fromEntries(
    LANGUAGES.map(({ code }) => [code, { name: "", description: "" }]),
  );
  return { ...empty, ...translations };
}

/** Clearing a language removes its translation, but the default language always stays */
export function filledInTexts(texts: Translations): Translations {
  return Object.fromEntries(
    Object.entries(texts).filter(
      ([code, { name, description }]) =>
        code === DEFAULT_LANGUAGE || name.trim() !== "" || description.trim() !== "",
    ),
  );
}

function isInvalid(problems: FieldProblem[], field: string): boolean {
  return problems.some((problem) => problem.field === field);
}

/** The languages that the problems are about, including one whose translation is missing */
export function languagesWithProblems(problems: FieldProblem[]): string[] {
  return LANGUAGES.map(({ code }) => code).filter((code) =>
    problems.some(
      (problem) =>
        problem.field === `translations.${code}` ||
        problem.field.startsWith(`translations.${code}.`) ||
        (problem.error === "MISSING_KEY" && problem.expected === code),
    ),
  );
}

/** A product's values for each attribute, as the form edits them */
function editableAttributes(product?: AdminProduct): ProductAttributeInput[] {
  return product?.attributes.map(({ attributeId, values }) => ({ attributeId, values })) ?? [];
}

function ProductForm({
  product,
  disabled,
  run,
  onError,
  onCreated,
}: {
  product?: AdminProduct;
  disabled: boolean;
  run: RunAction;
  onError: (message: string) => void;
  onCreated?: (id: string) => void;
}) {
  const { t } = useTranslation();
  const [sku, setSku] = useState(product?.sku ?? "");
  const [texts, setTexts] = useState(() => editableTexts(product?.translations));
  const [price, setPrice] = useState(product ? formatMoneyInput(product.price) : "");
  const [attributeValues, setAttributeValues] = useState(() => editableAttributes(product));
  const [attributes, setAttributes] = useState<Attribute[]>([]);
  const [suggestions, setSuggestions] = useState<Map<string, string[]>>(new Map());
  const [problems, setProblems] = useState<FieldProblem[]>([]);
  // One language shows at a time, starting with the one that the page is in
  const [language, setLanguage] = useState(() =>
    LANGUAGES.find(({ code }) => code === i18n.resolvedLanguage)?.code ?? DEFAULT_LANGUAGE,
  );
  // The version that the form's values came from, which reloading the list doesn't change, so
  // that saving can't silently overwrite a change made since
  const [version, setVersion] = useState(product?.version);

  const text = texts[language];
  const languageName = LANGUAGES.find(({ code }) => code === language)?.name ?? language;
  const withProblems = languagesWithProblems(problems);
  // Changing a field clears its problems, which the next save checks again
  const clearProblems = (field: string) =>
    setProblems((current) => current.filter((problem) => problem.field !== field));
  const setText = (change: Partial<ProductText>) =>
    setTexts((current) => ({ ...current, [language]: { ...text, ...change } }));
  const nameField = `translations.${language}.name`;
  const descriptionField = `translations.${language}.description`;

  // Every attribute, to name the product's and pick from, with the values products already have
  useEffect(() => {
    const controller = new AbortController();

    Promise.all([fetchEveryAttribute(controller.signal), fetchFacets("", [], controller.signal)])
      .then(([every, facets]) => {
        setAttributes(every);
        setSuggestions(new Map(facets.map((facet) => [facet.attributeId, facet.values.map(({ value }) => value)])));
      })
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [i18n.language]);

  function load(latest: AdminProduct) {
    setTexts(editableTexts(latest.translations));
    setAttributeValues(editableAttributes(latest));
    setPrice(formatMoneyInput(latest.price));
    setVersion(latest.version);
    setProblems([]);
  }

  async function save() {
    const parsedPrice = parseMoneyInput(price, STORE_CURRENCY);
    if (parsedPrice === null) {
      throw new InvalidProductError([{ field: "price", error: "NOT_AN_AMOUNT" }]);
    }
    const fields = {
      translations: filledInTexts(texts),
      attributes: attributeInputs(attributeValues),
      price: parsedPrice,
    };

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
          // Otherwise the mistake could be in a language that isn't showing
          const invalid = languagesWithProblems(error.problems);
          if (invalid.length > 0 && !invalid.includes(language)) {
            setLanguage(invalid[0]);
          }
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
      <div className="admin-form-row">
        <label>
          {t("products.sku")}
          <input
            value={sku}
            readOnly={product !== undefined}
            aria-invalid={isInvalid(problems, "sku")}
            onChange={(event) => {
              setSku(event.target.value);
              clearProblems("sku");
            }}
          />
        </label>
        <label>
          {t("admin.priceIn", { currency: STORE_CURRENCY })}
          <input
            inputMode="decimal"
            value={price}
            aria-invalid={isInvalid(problems, "price")}
            onChange={(event) => {
              setPrice(event.target.value);
              clearProblems("price");
            }}
          />
        </label>
      </div>
      <div className="admin-actions admin-languages" role="group" aria-label={t("admin.language")}>
        {LANGUAGES.map(({ code, name }) => {
          const hasProblem = withProblems.includes(code);
          const isEmpty = !(code in filledInTexts(texts));
          return (
            <ActionButton
              key={code}
              lang={code}
              aria-pressed={code === language}
              className={isEmpty ? "admin-language-empty" : undefined}
              aria-label={
                hasProblem
                  ? t("admin.languageHasProblem", { language: name })
                  : isEmpty
                    ? t("admin.languageEmpty", { language: name })
                    : name
              }
              onClick={() => setLanguage(code)}
            >
              {hasProblem ? `${name} ⚠` : name}
            </ActionButton>
          );
        })}
      </div>
      <label>
        {t("admin.nameIn", { language: languageName })}
        <input
          value={text.name}
          aria-invalid={isInvalid(problems, nameField)}
          onChange={(event) => {
            setText({ name: event.target.value });
            clearProblems(nameField);
          }}
        />
      </label>
      <label>
        {t("admin.descriptionIn", { language: languageName })}
        <textarea
          rows={2}
          value={text.description}
          aria-invalid={isInvalid(problems, descriptionField)}
          onChange={(event) => {
            setText({ description: event.target.value });
            clearProblems(descriptionField);
          }}
        />
      </label>
      <AttributeFields
        values={attributeValues}
        attributes={attributes}
        suggestions={suggestions}
        problems={problems}
        onChange={(changed) => {
          setAttributeValues(changed);
          setProblems((current) => current.filter(({ field }) => !field.startsWith("attributes")));
        }}
      />
      <div className="admin-actions">
        <button type="submit" aria-disabled={disabled}>
          {product ? t("admin.save") : t("admin.create")}
        </button>
      </div>
    </form>
  );
}

/**
 * The product's photos in the order they show, which can be moved, removed and added to. Each
 * change is made from the version showing, so one made from out of date photos is refused.
 */
function PhotoControls({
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
    <div className="admin-form">
      <h3 ref={headingRef} tabIndex={-1}>{t("admin.photos")}</h3>
      {product.photos.length === 0 && <p>{t("admin.noPhotos")}</p>}
      {product.photos.length > 0 && (
        <ol className="admin-photos">
          {product.photos.map((photo, index) => {
            const number = index + 1;
            return (
              <li key={photo.id}>
                <img src={photo.url} alt={t("admin.photoNumber", { name: photo.alt, number })} />
                <div className="admin-actions">
                  <ActionButton
                    disabled={disabled || index === 0}
                    aria-label={t("admin.movePhotoEarlier", { number })}
                    onClick={() => move(index, -1)}
                  >
                    {t("admin.earlier")}
                  </ActionButton>
                  <ActionButton
                    disabled={disabled || index === product.photos.length - 1}
                    aria-label={t("admin.movePhotoLater", { number })}
                    onClick={() => move(index, 1)}
                  >
                    {t("admin.later")}
                  </ActionButton>
                  <ActionButton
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
      <label>
        {t("admin.addPhoto")}
        <input
          ref={fileRef}
          type="file"
          accept="image/jpeg,image/png,image/webp"
          aria-disabled={disabled}
          onChange={(event) => {
            const file = event.target.files?.[0];
            if (file && !disabled) {
              add(file);
            }
          }}
        />
      </label>
    </div>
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
