import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

export default defineConfig({
  plugins: [react()],
  build: {
    // Gradle packages this directory into the server's resources
    outDir: "../build/frontend",
    emptyOutDir: true,
  },
  server: {
    proxy: {
      "/cart": "http://localhost:8080",
      "/events": "http://localhost:8080",
      "/products": "http://localhost:8080",
    },
  },
});
