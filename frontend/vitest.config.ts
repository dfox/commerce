import { defineConfig } from "vitest/config";

export default defineConfig({
  test: {
    // The modules set up i18next, which writes the page's language to the document
    environment: "jsdom",
    include: ["src/**/*.test.ts"],
  },
});
