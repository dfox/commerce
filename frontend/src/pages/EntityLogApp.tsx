import { useEffect, useState, type ReactNode } from "react";
import { ACTIONS, HEADING, INPUT, LABEL, NUMBER, TABLE, TD, TH } from "../ui/ui";
import { useTranslation } from "react-i18next";
import { ActionButton, buttonClass } from "../ui/ActionButton";
import { httpError } from "../apiError";
import { ENTITY_KINDS, EntityLink, entityTargetIn, type EntityTarget } from "../events/EntityLink";
import type { EntityVersion, EventData } from "../events/types";
import { ErrorBands, useErrorBands } from "../ui/ErrorBands";
import { EventDetails } from "../events/EventLog";
import i18n, { apiFetch } from "../i18n";
import { formatMoney } from "../money";
import { PageHeader } from "../ui/PageHeader";
import { pagePath } from "../paging";
import { ShowMore } from "../ui/ShowMore";
import { usePagedList } from "../usePagedList";
import type { Page } from "../types";

type VersionState =
  | { status: "loading" }
  | { status: "error"; message: string }
  // Null when nothing is left of the entity at that version, as when a cart expires
  | { status: "loaded"; entity: EntityVersion | null };

function entityPath({ kind, id }: EntityTarget): string {
  return `/admin/entities/${kind}/${encodeURIComponent(id)}`;
}

// A 404 means there's no such entity, which is worth saying plainly, since a mistyped ID is one
async function fetchEvents(target: EntityTarget, after: string | null, signal?: AbortSignal): Promise<Page<EventData>> {
  const response = await apiFetch(pagePath(`${entityPath(target)}/events`, after), { signal });
  if (response.status === 404) {
    throw new Error(i18n.t("entityLog.notFound", { kind: i18n.t(`entityLog.kindNames.${target.kind}`) }));
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadEntityLog"), response);
  }
  return response.json();
}

// The version is one of the entity's own, so a 404 means nothing is left of it there
async function fetchVersion(target: EntityTarget, version: number, signal: AbortSignal): Promise<EntityVersion | null> {
  const response = await apiFetch(`${entityPath(target)}/versions/${version}`, { signal });
  if (response.status === 404) {
    return null;
  }
  if (!response.ok) {
    throw httpError(i18n.t("errors.loadEntityVersion"), response);
  }
  return response.json();
}

/**
 * The entity log page: any entity's events, newest first, and the entity as it was straight after
 * any one of them. The entity is in the address, so following an ID to another entity is a link
 * like any other, and the back button returns to the one before.
 */
export function EntityLogApp() {
  const { t } = useTranslation();
  const { errors, showError, dismissError } = useErrorBands();
  const target = entityTargetIn(window.location.search);

  useEffect(() => {
    document.title = t("entityLog.title");
  }, [t]);

  return (
    <>
      <ErrorBands errors={errors} onDismiss={dismissError} />
      <PageHeader
        title={t("entityLog.title")}
        links={[
          { href: "/admin/events", label: t("eventLog.title") },
          { href: "/admin", label: t("admin.backToAdmin") },
        ]}
      />
      <main className="mx-auto flex max-w-screen-2xl flex-col gap-8 px-4 py-8 sm:px-6">
        {/* A plain form, so showing an entity puts it in the address as a link to it does */}
        <form className="flex flex-wrap items-end gap-4" method="get" action="/admin/log">
          <label className={LABEL}>
            {t("entityLog.kind")}
            <select className={INPUT} name="kind" defaultValue={target?.kind ?? "orders"}>
              {ENTITY_KINDS.map((option) => (
                <option key={option} value={option}>{t(`entityLog.kinds.${option}`)}</option>
              ))}
            </select>
          </label>
          <label className={LABEL}>
            {t("entityLog.id")}
            <input className={`${INPUT} w-[38ch] max-w-full`} name="id" defaultValue={target?.id ?? ""} required spellCheck={false} />
          </label>
          <button type="submit" className={buttonClass("primary")}>{t("entityLog.show")}</button>
        </form>
        {target === null ? <p className="text-muted">{t("entityLog.choose")}</p> : <EntityHistory target={target} onError={showError} />}
      </main>
    </>
  );
}

function EntityHistory({ target, onError }: { target: EntityTarget; onError: (message: string) => void }) {
  const { t } = useTranslation();
  const [reloads, setReloads] = useState(0);
  const list = usePagedList(
    (after: string | null, signal?: AbortSignal) => fetchEvents(target, after, signal),
    reloads,
    onError,
  );
  const { state } = list;
  const [selected, setSelected] = useState<number | null>(null);
  const latest = state.status === "loaded" ? (state.items[0]?.sequenceNumber ?? null) : null;
  // Until one is chosen, the entity is shown as it is now
  const shown = selected ?? latest;

  return (
    <div className="grid grid-cols-1 gap-12 lg:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
      <div className="flex min-w-0 flex-col gap-4">
        <div className={ACTIONS}>
          <ActionButton variant="small" onClick={() => setReloads((count) => count + 1)}>{t("entityLog.reload")}</ActionButton>
        </div>
        {state.status === "loading" && <p>{t("loading")}</p>}
        {state.status === "error" && <p>{state.message}</p>}
        {state.status === "loaded" && (
          <div className="overflow-auto lg:max-h-[calc(100dvh-16rem)]" tabIndex={0} aria-label={t("entityLog.eventsOf", { id: target.id.slice(0, 8) })}>
            <table className={TABLE}>
              <thead>
                <tr>
                  <th scope="col" className={`${TH} ${NUMBER}`}>{t("eventLog.sequence")}</th>
                  <th scope="col" className={TH}>{t("eventLog.time")}</th>
                  <th scope="col" className={TH}>{t("eventLog.event")}</th>
                  <th scope="col" className={TH}>{t("eventLog.details.title")}</th>
                  <th scope="col" className={TH}><span className="sr-only">{t("products.actions")}</span></th>
                </tr>
              </thead>
              <tbody>
                {state.items.map((event) => (
                  <tr key={event.sequenceNumber} className={event.sequenceNumber === shown ? "bg-surface" : undefined}>
                    <td className={`${TD} ${NUMBER}`}>{event.sequenceNumber}</td>
                    <td className={TD}>{new Date(event.createdAt).toLocaleString(i18n.language)}</td>
                    <td className={TD}>{event.type}</td>
                    <td className={TD}><EventDetails event={event} /></td>
                    <td className={TD}>
                      <ActionButton
                        variant="small"
                        className="aria-pressed:border-ink aria-pressed:font-semibold"
                        aria-pressed={event.sequenceNumber === shown}
                        aria-label={t("entityLog.showVersion", { version: event.sequenceNumber })}
                        onClick={() => setSelected(event.sequenceNumber)}
                      >
                        {t("entityLog.show")}
                      </ActionButton>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        <ShowMore list={list} label={t("paging.showMoreEvents")} />
      </div>
      {shown !== null && <VersionPanel target={target} version={shown} reloads={reloads} onError={onError} />}
    </div>
  );
}

// Loads the version whenever another is chosen, or the log is reloaded, so the server stays the
// source of truth
function VersionPanel({
  target,
  version,
  reloads,
  onError,
}: {
  target: EntityTarget;
  version: number;
  reloads: number;
  onError: (message: string) => void;
}) {
  const { t } = useTranslation();
  const [state, setState] = useState<VersionState>({ status: "loading" });

  useEffect(() => {
    const controller = new AbortController();
    setState({ status: "loading" });

    fetchVersion(target, version, controller.signal)
      .then((entity) => setState({ status: "loaded", entity }))
      .catch((error: Error) => {
        if (!controller.signal.aborted) {
          setState({ status: "error", message: error.message });
          onError(error.message);
        }
      });

    return () => controller.abort();
  }, [target, version, reloads, i18n.language]);

  return (
    <div className="flex min-w-0 flex-col gap-4 self-start bg-surface p-6">
      <h3 role="status" className={HEADING}>{t("entityLog.atVersion", { version })}</h3>
      {state.status === "loading" && <p>{t("loading")}</p>}
      {state.status === "error" && <p>{state.message}</p>}
      {state.status === "loaded" &&
        (state.entity === null ? <p>{t("entityLog.nothingLeft")}</p> : <VersionDetails entity={state.entity} />)}
    </div>
  );
}

function VersionDetails({ entity }: { entity: EntityVersion }) {
  const { t } = useTranslation();
  const time = (value: string) => new Date(value).toLocaleString(i18n.language);
  const none = t("entityLog.fields.none");

  switch (entity.type) {
    case "Product":
      return (
        <Fields
          fields={[
            [t("entityLog.fields.sku"), entity.sku],
            [t("entityLog.fields.name"), entity.name],
            [t("entityLog.fields.description"), entity.description],
            [t("entityLog.fields.price"), formatMoney(entity.price)],
            [
              t("entityLog.fields.attributes"),
              Object.keys(entity.attributes).length === 0
                ? none
                : Object.entries(entity.attributes).map(([attributeId, values]) => (
                    <div key={attributeId}>
                      <EntityLink target={{ kind: "attributes", id: attributeId }} />: {values.join(", ")}
                    </div>
                  )),
            ],
            [
              t("entityLog.fields.family"),
              entity.familyId === null ? none : <EntityLink target={{ kind: "families", id: entity.familyId }} />,
            ],
          ]}
        />
      );
    case "Attribute":
      return (
        <Fields
          fields={[
            [t("entityLog.fields.name"), entity.name],
            [
              t("entityLog.fields.names"),
              Object.entries(entity.names).map(([tag, name]) => <div key={tag}>{tag}: {name}</div>),
            ],
            [t("entityLog.fields.createdAt"), time(entity.createdAt)],
          ]}
        />
      );
    case "ProductFamily":
      return (
        <Fields
          fields={[
            [t("entityLog.fields.name"), entity.name],
            [t("entityLog.fields.description"), entity.description],
            [
              t("entityLog.fields.attributes"),
              entity.attributes.map((attributeId) => (
                <div key={attributeId}>
                  <EntityLink target={{ kind: "attributes", id: attributeId }} />
                </div>
              )),
            ],
            [
              t("entityLog.fields.products"),
              entity.products.length === 0
                ? none
                : entity.products.map(({ productId, values }) => (
                    <div key={productId}>
                      <EntityLink target={{ kind: "products", id: productId }} />:{" "}
                      {entity.attributes.map((attributeId) => values[attributeId]).join(", ")}
                    </div>
                  )),
            ],
            [t("entityLog.fields.createdAt"), time(entity.createdAt)],
          ]}
        />
      );
    case "Showcase":
      return (
        <Fields
          fields={[
            [t("entityLog.fields.name"), entity.name],
            [
              t("entityLog.fields.products"),
              entity.products.length === 0
                ? none
                : entity.products.map((productId) => (
                    <div key={productId}>
                      <EntityLink target={{ kind: "products", id: productId }} />
                    </div>
                  )),
            ],
            [t("entityLog.fields.createdAt"), time(entity.createdAt)],
          ]}
        />
      );
    case "Cart":
      return (
        <Fields
          fields={[
            [t("entityLog.fields.updatedAt"), time(entity.updatedAt)],
            [
              t("entityLog.fields.checkout"),
              entity.checkoutId === null ? none : <EntityLink target={{ kind: "checkouts", id: entity.checkoutId }} />,
            ],
            [
              t("entityLog.fields.items"),
              entity.items.length === 0
                ? none
                : entity.items.map((item) => (
                    <div key={item.productId}>
                      {t("entityLog.cartItem", { quantity: item.quantity, version: item.productVersion })}{" "}
                      <EntityLink target={{ kind: "products", id: item.productId }} />
                    </div>
                  )),
            ],
          ]}
        />
      );
    case "Checkout":
      return (
        <Fields
          fields={[
            [
              t("entityLog.fields.status"),
              entity.endReason === null
                ? t(`entityLog.checkoutStatuses.${entity.status}`)
                : `${t(`entityLog.checkoutStatuses.${entity.status}`)}, ${t(`eventLog.details.endReasons.${entity.endReason}`)}`,
            ],
            [t("entityLog.fields.cart"), <EntityLink target={{ kind: "carts", id: entity.cartId }} />],
            [t("entityLog.fields.cartVersion"), entity.cartVersion],
            [t("entityLog.fields.reservation"), <EntityLink target={{ kind: "reservations", id: entity.reservationId }} />],
            [t("entityLog.fields.total"), formatMoney(entity.total)],
            [t("entityLog.fields.expiresAt"), time(entity.expiresAt)],
            [
              t("entityLog.fields.completionBeganAt"),
              entity.completionBeganAt === null ? none : time(entity.completionBeganAt),
            ],
            [
              t("entityLog.fields.lines"),
              entity.lines.map((line) => (
                <div key={line.productId}>
                  {t("entityLog.line", { quantity: line.quantity, price: formatMoney(line.unitPrice) })}{" "}
                  <EntityLink target={{ kind: "products", id: line.productId }} />
                </div>
              )),
            ],
          ]}
        />
      );
    case "Order":
      return (
        <Fields
          fields={[
            [t("entityLog.fields.placedAt"), time(entity.placedAt)],
            [t("entityLog.fields.cart"), <EntityLink target={{ kind: "carts", id: entity.cartId }} />],
            [t("entityLog.fields.capture"), entity.captureId],
            [t("entityLog.fields.total"), formatMoney(entity.total)],
            [
              t("entityLog.fields.lines"),
              entity.lines.map((line) => (
                <div key={line.productId}>
                  {t("admin.orderLine", { quantity: line.quantity, name: line.name, price: formatMoney(line.unitPrice) })}
                </div>
              )),
            ],
            [
              t("entityLog.fields.returns"),
              entity.returns.length === 0
                ? none
                : entity.returns.map((orderReturn) => (
                    <div key={orderReturn.id}>
                      {formatMoney(orderReturn.amount)}, {t(`admin.returnStatus.${orderReturn.status}`)}
                    </div>
                  )),
            ],
          ]}
        />
      );
    case "Reservation":
      return (
        <Fields
          fields={[
            [
              t("entityLog.fields.status"),
              entity.releaseReason === null
                ? t(`entityLog.reservationStatuses.${entity.status}`)
                : `${t(`entityLog.reservationStatuses.${entity.status}`)}, ${t(`eventLog.details.reasons.${entity.releaseReason}`)}`,
            ],
            [t("entityLog.fields.holder"), entity.holder],
            [t("entityLog.fields.requestedAt"), time(entity.requestedAt)],
            [t("entityLog.fields.expiresAt"), time(entity.expiresAt)],
            [
              t("entityLog.fields.lines"),
              entity.lines.map((line) => (
                <div key={line.productId}>
                  {line.quantity} × <EntityLink target={{ kind: "products", id: line.productId }} />
                </div>
              )),
            ],
          ]}
        />
      );
    default: {
      // Assigning to never makes a missing case a compile error, and at runtime this shows an
      // entity from a newer server rather than losing it
      const unknown: never = entity;
      return <code>{JSON.stringify(unknown)}</code>;
    }
  }
}

function Fields({ fields }: { fields: [name: string, value: ReactNode][] }) {
  return (
    <dl className="grid grid-cols-[auto_minmax(0,1fr)] gap-x-6 gap-y-2 text-sm">
      {fields.map(([name, value]) => (
        <div key={name} className="contents">
          <dt className="text-muted">{name}</dt>
          <dd>{value}</dd>
        </div>
      ))}
    </dl>
  );
}
