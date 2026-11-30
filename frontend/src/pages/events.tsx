import { StrictMode } from "react";
import { createRoot } from "react-dom/client";
import { EventLogApp } from "./EventLogApp";
import "../i18n";
import "@fontsource-variable/jost/wght.css";

createRoot(document.getElementById("root")!).render(
  <StrictMode>
    <EventLogApp />
  </StrictMode>,
);
