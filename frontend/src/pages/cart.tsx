import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { CartPage } from "./CartPage";
import "../i18n";
import "@fontsource-variable/jost/wght.css";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <CartPage />
  </StrictMode>,
);
