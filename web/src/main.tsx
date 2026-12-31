import { createRoot } from "react-dom/client";
import { App } from "./App";
import { open } from "./store";
import "./style.css";

void open();
createRoot(document.getElementById("root")!).render(<App />);
