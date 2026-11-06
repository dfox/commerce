import { LanguageSwitcher } from "./LanguageSwitcher";

export function PageHeader({
  title,
  link,
}: {
  title: string;
  link: { href: string; label: string };
}) {
  return (
    <header className="page-header">
      <h1>{title}</h1>
      <div className="page-header-actions">
        <a href={link.href}>{link.label}</a>
        <LanguageSwitcher />
      </div>
    </header>
  );
}
