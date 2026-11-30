import type { ComponentProps } from "react";

/** A panel that drops from a button in the header, over the page below it */
export function DropdownPanel({ className = "", ...props }: ComponentProps<"div">) {
  return (
    <div
      {...props}
      className={`absolute right-0 top-full z-20 mt-4 flex w-80 max-w-[calc(100vw-2rem)] flex-col gap-4 border border-solid border-line bg-canvas p-6 text-sm font-normal normal-case tracking-normal shadow-lg ${className}`}
    />
  );
}
