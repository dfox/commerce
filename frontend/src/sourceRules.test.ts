import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { dirname, join, normalize } from "node:path";
import { describe, test } from "node:test";

// npm runs the tests from the frontend's folder
const SRC = "src";

// The bounded contexts, as the server's packages name them. A context with no code here yet has no folder.
const CONTEXTS = ["catalog", "inventory", "payments", "sales"];

type Source = { path: string; text: string };

const sources: Source[] = readdirSync(SRC, { recursive: true, encoding: "utf8" })
  .map((path) => path.split("\\").join("/"))
  .filter((path) => /\.tsx?$/.test(path) && !path.endsWith(".test.ts") && !path.endsWith(".d.ts"))
  .map((path) => ({ path, text: readFileSync(join(SRC, path), "utf8") }));

/** The files `source` imports, as paths under src without an extension */
function importsOf({ path, text }: Source): string[] {
  return [...text.matchAll(/(?:from|import) "(\.[^"]+)"/g)].map(([, module]) =>
    normalize(join(dirname(path), module)).split("\\").join("/"),
  );
}

/** The folder at the top of `path`, or "" for a file at the root, where `locales` counts as the root */
function folderOf(path: string): string {
  const folder = path.includes("/") ? path.slice(0, path.indexOf("/")) : "";
  return folder === "locales" ? "" : folder;
}

/** Each import from a file in a folder that `applies` to that `allowed` refuses */
function refusedImports(applies: (folder: string) => boolean, allowed: (from: string, imported: string) => boolean): string[] {
  return sources
    .filter(({ path }) => applies(folderOf(path)))
    .flatMap((source) =>
      importsOf(source)
        .filter((imported) => !allowed(folderOf(source.path), imported))
        .map((imported) => `${source.path} imports ${imported}`),
    );
}

describe("source rules", () => {
  test("a context imports only its own files, what every folder shares and what other contexts publish", () => {
    const refused = refusedImports(
      (folder) => CONTEXTS.includes(folder),
      (context, imported) => {
        const folder = folderOf(imported);
        return (
          folder === context ||
          ["", "ui", "events"].includes(folder) ||
          (CONTEXTS.includes(folder) && imported.startsWith(`${folder}/published/`))
        );
      },
    );

    assert.deepEqual(
      refused,
      [],
      "Move what another context needs into its published folder, such as catalog/published, as the server's contexts do. " +
        "A page in pages/ is where contexts are put together.",
    );
  });

  test("ui imports nothing about the shop, so its components can be used anywhere", () => {
    const refused = refusedImports(
      (folder) => folder === "ui",
      (_, imported) => ["", "ui"].includes(folderOf(imported)),
    );

    assert.deepEqual(refused, [], "Pass what a ui component shows as props, or move it to the area it's about.");
  });

  test("the root imports nothing from a folder, since every folder shares it", () => {
    const refused = refusedImports(
      (folder) => folder === "",
      (_, imported) => folderOf(imported) === "",
    );

    assert.deepEqual(refused, [], "Move what the root needs to the root, or what uses the folder into it.");
  });

  test("only a page imports a page, since a page is where everything is put together", () => {
    const refused = refusedImports(
      (folder) => folder !== "pages",
      (_, imported) => folderOf(imported) !== "pages",
    );

    assert.deepEqual(refused, [], "Move what other files need out of pages/, to the area it's about or to ui/.");
  });

  test("only an area's API module makes requests or opens a stream, so every path the server answers on is in one", () => {
    const requesting = sources
      .filter(({ path, text }) => !path.endsWith("Api.ts") && /(?<!function )apiFetch\(|new EventSource\(/.test(text))
      .map(({ path }) => path);

    assert.deepEqual(requesting, [], "Move the request into its area's API module, such as sales/cart/cartApi.ts, and call it from there.");
  });

  test("only apiFetch calls fetch, so every request says which language it wants", () => {
    const fetching = sources.filter(({ text }) => /(?<![\w.])fetch\(/.test(text)).map(({ path }) => path);

    assert.deepEqual(fetching, ["i18n.ts"], "Call apiFetch from an API module, which sends Accept-Language.");
  });
});
