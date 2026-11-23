import type { ComponentProps } from "react";

export type ButtonVariant = "primary" | "secondary" | "small" | "quiet";

// Each sets its own border, background and font, since a browser's own button styles show through
// until Tailwind's reset is on (#93). They're in the variants rather than here, since two classes
// for one property don't override in the order they're written.
const BASE =
  "inline-flex cursor-pointer items-center justify-center gap-2 rounded-none border border-solid font-sans text-sm font-medium uppercase tracking-widest transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent aria-disabled:cursor-not-allowed aria-disabled:opacity-50";

const VARIANTS: Record<ButtonVariant, string> = {
  primary: "border-ink bg-ink px-6 py-3 text-canvas not-aria-disabled:hover:border-accent not-aria-disabled:hover:bg-accent not-aria-disabled:hover:text-on-accent",
  secondary: "border-ink bg-transparent px-6 py-3 text-ink not-aria-disabled:hover:bg-ink not-aria-disabled:hover:text-canvas",
  small: "border-line bg-transparent px-3 py-1.5 text-ink not-aria-disabled:hover:border-ink",
  quiet: "border-transparent bg-transparent p-0 text-ink underline-offset-4 not-aria-disabled:hover:underline",
};

/** The classes that style a button as [variant], for one that can't be an ActionButton, such as a form's submit button */
export function buttonClass(variant: ButtonVariant): string {
  return `${BASE} ${VARIANTS[variant]}`;
}

// Uses aria-disabled because a disabled button loses keyboard focus, which would send the
// user back to the top of the page each time it was briefly disabled during a request.
// Without a variant, it keeps the old stylesheet's look, until its page is converted (#93).
export function ActionButton({
  disabled,
  onClick,
  variant,
  className,
  ...props
}: Omit<ComponentProps<"button">, "aria-disabled"> & { variant?: ButtonVariant }) {
  return (
    <button
      {...props}
      type="button"
      className={[variant && buttonClass(variant), className].filter(Boolean).join(" ") || undefined}
      aria-disabled={disabled}
      onClick={disabled ? undefined : onClick}
    />
  );
}
