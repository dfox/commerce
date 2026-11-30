import { type ReactNode } from "react";
import { useTranslation } from "react-i18next";
import { EntityLink } from "./EntityLink";
import type { EntityVersion } from "./types";
import { formatMoney } from "../money";
import i18n from "../i18n";

export function VersionDetails({ entity }: { entity: EntityVersion }) {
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
