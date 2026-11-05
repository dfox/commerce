import type { ComponentProps } from "react";

// Uses aria-disabled because a disabled button loses keyboard focus, which would send the
// user back to the top of the page each time it was briefly disabled during a request.
export function ActionButton({
  disabled,
  onClick,
  ...props
}: Omit<ComponentProps<"button">, "aria-disabled">) {
  return (
    <button
      {...props}
      type="button"
      aria-disabled={disabled}
      onClick={disabled ? undefined : onClick}
    />
  );
}
