import { LanguageSwitcher } from "./LanguageSwitcher";

export function PageHeader({
  title,
  links,
}: {
  title: string;
  links: { href: string; label: string }[];
}) {
  return (
    <header className="page-header">
      <h1>{title}</h1>
      <div className="page-header-actions">
        {links.map((link) => (
          <a key={link.href} href={link.href}>{link.label}</a>
        ))}
        <LanguageSwitcher />
      </div>
    </header>
  );
}
