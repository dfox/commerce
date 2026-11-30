import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { EntityLogApp } from "./EntityLogApp";
import "../i18n";
import "@fontsource-variable/jost/wght.css";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <EntityLogApp />
  </StrictMode>,
);
