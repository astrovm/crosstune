import { native } from "./native.ts";

async function start(): Promise<void> {
  const app = document.getElementById("app");
  if (app !== null) app.textContent = `Crosstune on ${await native.platform()}`;
}

void start();
