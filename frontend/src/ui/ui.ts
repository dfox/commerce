// Class lists that the admin's tables, forms and panels share, so that they look alike. Each sets
// only properties the others don't, since two classes for one property don't override in the
// order they're written, so a cell's alignment, for one, is left to `NUMBER`.

export const TABLE = "w-full border-collapse text-sm";

export const TH =
  "border-x-0 border-t-0 border-b border-solid border-line bg-canvas px-3 py-2 text-xs font-medium uppercase tracking-widest text-muted";

export const TD = "border-x-0 border-t-0 border-b border-solid border-line px-3 py-3 align-middle";

/** For a cell holding a number, which lines up on the right */
export const NUMBER = "text-right tabular-nums";

export const INPUT =
  "border border-solid border-line bg-canvas px-3 py-2 font-sans text-base text-ink focus:border-ink focus:outline-none aria-invalid:border-danger read-only:text-muted";

/** One of a set of buttons, such as the admin's views, that shows which is chosen with `aria-pressed` */
export function tabClass(pressed: boolean): string {
  return `cursor-pointer border-x-0 border-t-0 border-b-2 border-solid bg-transparent px-0 pb-3 font-sans text-xs font-medium uppercase tracking-widest ${
    pressed ? "border-ink text-ink" : "border-transparent text-muted hover:text-ink"
  }`;
}

export const LABEL = "flex flex-col gap-1 text-xs font-medium uppercase tracking-widest text-muted";

/** A part of a panel, set off from the one above it by a line */
export const PANEL = "flex flex-col gap-4 border-x-0 border-b-0 border-t border-solid border-line pt-6";

/** How a small heading's text looks, for one that sets its own margins, such as a form's legend */
export const HEADING_TEXT = "text-xs font-medium uppercase tracking-widest text-muted";

/** A small heading, such as one over a panel or a table */
export const HEADING = `m-0 ${HEADING_TEXT}`;

export const ACTIONS = "flex flex-wrap items-center gap-2";
