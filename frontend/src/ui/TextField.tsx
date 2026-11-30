import type { ComponentProps, ReactNode } from "react";
import { INPUT, LABEL } from "./ui";

/** A labelled text input, marked invalid when the server refused what's in it */
export function TextField({ label, invalid, ...input }: { label: ReactNode; invalid: boolean } & ComponentProps<"input">) {
  return (
    <label className={LABEL}>
      {label}
      <input {...input} className={INPUT} aria-invalid={invalid} />
    </label>
  );
}
