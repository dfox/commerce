import { useEffect, useRef, useState } from "react";
import { useTranslation } from "react-i18next";
import { ActionButton } from "./ActionButton";

const DISMISS_AFTER_MS = 10_000;

export type BandError = {
  id: number;
  message: string;
};

export function useErrorBands() {
  const [errors, setErrors] = useState<BandError[]>([]);
  const lastErrorId = useRef(0);

  // Newest first, so a band doesn't move when an older one below it goes. Repeating a message
  // replaces it, which restarts its timer rather than piling up copies.
  function showError(message: string) {
    lastErrorId.current += 1;
    const id = lastErrorId.current;
    setErrors((current) => [{ id, message }, ...current.filter((e) => e.message !== message)]);
  }

  function dismissError(id: number) {
    setErrors((current) => current.filter((e) => e.id !== id));
  }

  return { errors, showError, dismissError };
}

export function ErrorBands({
  errors,
  onDismiss,
}: {
  errors: BandError[];
  onDismiss: (id: number) => void;
}) {
  const stackRef = useRef<HTMLDivElement>(null);
  const returnFocus = useRef<HTMLElement | null>(null);

  useEffect(() => {
    const active = document.activeElement as HTMLElement | null;
    if (!stackRef.current?.contains(active)) {
      returnFocus.current = active;
    }
  }, [errors]);

  // Removing a band takes its focused button with it, so focus moves to the next band's button,
  // or back to where it was outside the bands if this is the last one
  function moveFocusFrom(band: HTMLElement) {
    const next = band.nextElementSibling ?? band.previousElementSibling;
    const target = next?.querySelector("button") ?? returnFocus.current;
    target?.focus();
  }

  return (
    <div ref={stackRef} className="fixed inset-x-0 top-0 z-30 max-h-[50dvh] overflow-y-auto">
      {errors.map((error) => (
        <ErrorBand
          key={error.id}
          message={error.message}
          onMoveFocus={moveFocusFrom}
          onDismiss={() => onDismiss(error.id)}
        />
      ))}
    </div>
  );
}

function ErrorBand({
  message,
  onMoveFocus,
  onDismiss,
}: {
  message: string;
  onMoveFocus: (band: HTMLElement) => void;
  onDismiss: () => void;
}) {
  const { t } = useTranslation();
  const bandRef = useRef<HTMLDivElement>(null);

  function dismiss() {
    const band = bandRef.current;
    if (band?.contains(document.activeElement)) {
      onMoveFocus(band);
    }
    onDismiss();
  }

  useEffect(() => {
    const timer = setTimeout(dismiss, DISMISS_AFTER_MS);
    return () => clearTimeout(timer);
  }, []);

  return (
    <div
      ref={bandRef}
      className="flex items-center justify-between gap-4 border-x-0 border-t-0 border-b border-solid border-canvas bg-danger px-4 py-3 text-on-danger"
    >
      <p role="alert" className="m-0">{message}</p>
      <ActionButton
        className="flex-none cursor-pointer border-0 bg-transparent px-2 font-sans text-xl text-on-danger focus-visible:outline-2 focus-visible:outline-current"
        aria-label={t("errors.dismiss")}
        onClick={dismiss}
      >
        ×
      </ActionButton>
    </div>
  );
}
