import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { EntityLogApp } from "./EntityLogApp";
import "./i18n";
import "./index.css";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <EntityLogApp />
  </StrictMode>,
);
