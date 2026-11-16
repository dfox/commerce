import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { EventLogApp } from "./EventLogApp";
import "./i18n";
import "./index.css";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <EventLogApp />
  </StrictMode>,
);
