import { useEffect, useRef, useState, type FormEvent } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";
import {
  createAttribute,
  editableNames,
  fetchAttributes,
  filledInNames,
  renameAttribute,
  type Attribute,
} from "./attributes";
import { LANGUAGES } from "./i18n";
import { ShowMore } from "./ShowMore";
import { usePagedList } from "./usePagedList";

/**
 * The attributes products can be described by, oldest first, with a form that creates one or
 * renames the one being edited. Attributes can't be deleted, since products name them.
 */
export function AttributesTable({ onError }: { onError: (message: string) => void }) {
  const { t } = useTranslation();
  const [version, setVersion] = useState(0);
  const list = usePagedList(fetchAttributes, version, onError);
  const [editing, setEditing] = useState<Attribute | null>(null);
  // Once the user has opened or left an edit, the form that replaces it takes focus
  const [moved, setMoved] = useState(false);

  function edit(attribute: Attribute | null) {
    setEditing(attribute);
    setMoved(true);
  }

  return (
    <>
      <AttributeForm
        // Keyed so that editing another attribute starts from its names
        key={editing?.id ?? "new"}
        attribute={editing ?? undefined}
        focus={moved}
        onDone={() => edit(null)}
        onError={onError}
        // Whether or not saving worked, since a conflict means the list is out of date
        onTried={() => setVersion((current) => current + 1)}
      />
      {list.state.status === "loading" && <p>{t("loading")}</p>}
      {list.state.status === "error" && <p>{list.state.message}</p>}
      {list.state.status === "loaded" && list.state.items.length === 0 && <p>{t("admin.noAttributes")}</p>}
      {list.state.status === "loaded" && list.state.items.length > 0 && (
        <div className="scrollable">
          <table>
            <thead>
              <tr>
                {LANGUAGES.map(({ code, name }) => (
                  <th key={code} scope="col">{t("admin.attributeNameIn", { language: name })}</th>
                ))}
                <th scope="col"><span className="visually-hidden">{t("products.actions")}</span></th>
              </tr>
            </thead>
            <tbody>
              {list.state.items.map((attribute) => (
                <tr
                  key={attribute.id}
                  className={attribute.id === editing?.id ? "selected" : undefined}
                  aria-current={attribute.id === editing?.id ? "true" : undefined}
                >
                  {LANGUAGES.map(({ code }) => (
                    <td key={code} lang={code}>{attribute.names[code]}</td>
                  ))}
                  <td className="number">
                    <ActionButton
                      aria-label={t("admin.renameItem", { name: attribute.name })}
                      onClick={() => edit(attribute)}
                    >
                      {t("admin.rename")}
                    </ActionButton>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <ShowMore list={list} label={t("paging.showMoreAttributes")} />
    </>
  );
}

function AttributeForm({
  attribute,
  focus,
  onDone,
  onError,
  onTried,
}: {
  attribute?: Attribute;
  focus: boolean;
  onDone: () => void;
  onError: (message: string) => void;
  onTried: () => void;
}) {
  const { t } = useTranslation();
  const [names, setNames] = useState(() => editableNames(attribute?.names));
  const [saving, setSaving] = useState(false);
  const headingRef = useRef<HTMLHeadingElement>(null);

  // The form is above the list, which can be long, and the button that opened it can be gone
  useEffect(() => {
    if (focus) {
      headingRef.current?.focus();
    }
  }, []);

  async function save() {
    const filled = filledInNames(names);
    if (attribute) {
      await renameAttribute(attribute.id, attribute.version, filled);
    }
    else {
      await createAttribute(filled);
      setNames(editableNames());
    }
    onDone();
  }

  function submit(event: FormEvent) {
    event.preventDefault();
    if (saving) {
      return;
    }
    setSaving(true);
    save()
      .catch((error: Error) => onError(error.message))
      .finally(() => {
        setSaving(false);
        onTried();
      });
  }

  return (
    <form className="admin-form" onSubmit={submit}>
      <h3 ref={headingRef} tabIndex={-1}>
        {attribute ? t("admin.renameAttribute", { name: attribute.name }) : t("admin.newAttribute")}
      </h3>
      <div className="admin-form-row">
        {LANGUAGES.map(({ code, name }) => (
          <label key={code}>
            {t("admin.attributeNameIn", { language: name })}
            <input
              lang={code}
              value={names[code]}
              onChange={(event) => setNames((current) => ({ ...current, [code]: event.target.value }))}
            />
          </label>
        ))}
      </div>
      <div className="admin-actions">
        <button type="submit" aria-disabled={saving}>
          {attribute ? t("admin.save") : t("admin.create")}
        </button>
        {attribute && (
          <ActionButton onClick={onDone}>{t("admin.cancel")}</ActionButton>
        )}
      </div>
    </form>
  );
}
