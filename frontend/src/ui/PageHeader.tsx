import type { ReactNode } from "react";
import { LanguageSwitcher } from "./LanguageSwitcher";

/**
 * The header of a page behind the shop, such as the admin page, with its title, links to the
 * others, and anything else the page puts beside them, such as a way to sign out
 */
export function PageHeader({
  title,
  links,
  actions,
}: {
  title: string;
  links: { href: string; label: string }[];
  actions?: ReactNode;
}) {
  return (
    <header className="sticky top-0 z-10 border-x-0 border-t-0 border-b border-solid border-line bg-canvas/95 backdrop-blur">
      <div className="mx-auto flex max-w-screen-2xl flex-wrap items-center gap-x-10 gap-y-3 px-4 py-4 sm:px-6">
        <h1 className="m-0 text-2xl font-semibold tracking-tight">{title}</h1>
        <nav className="ml-auto flex flex-wrap items-center gap-6 text-xs font-medium uppercase tracking-widest">
          {links.map((link) => (
            <a key={link.href} href={link.href} className="text-ink no-underline hover:text-accent">{link.label}</a>
          ))}
          {actions}
          <LanguageSwitcher />
        </nav>
      </div>
    </header>
  );
}
