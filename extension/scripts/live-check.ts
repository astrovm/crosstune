// Checks the same public routes as try.mjs, but never logs a title or URL from a service's answer.
import { appendFileSync, readFileSync } from "node:fs";
import { setTimeout as wait } from "node:timers/promises";
import { fileURLToPath } from "node:url";
import { decide, type Decision, type How } from "../src/destination.ts";
import { realFetcher } from "../src/http.ts";
import { obj } from "../src/json.ts";
import { linkFor } from "../src/links.ts";
import { isService, SERVICE_NAMES, type Service } from "../src/services.ts";

export interface Check {
  title: string;
  type: "track" | "album" | "artist";
  url: string;
  destination: Service;
}

export type Outcome = How | "leave";
type Result = { check: Check; outcomes: readonly Outcome[] };
type Decide = (url: string, destination: Service) => Promise<Decision>;
type Report = { status: "healthy" | "regression" | "inconclusive"; body: string };
const RETRIES = 2;
const RETRY_PAUSE_MS = 120_000;
const ISSUE_TITLE = "Live music matcher lost exact matches";

export function readChecks(input: unknown): Check[] {
  if (!Array.isArray(input) || input.length === 0) throw new Error("The live matcher list has no links.");
  const seen = new Set<string>();
  return input.map((entry: unknown, index) => {
    const data = obj(entry);
    const { title, type, url, destination } = data ?? {};
    if (typeof title !== "string" || title.trim() === "" || typeof url !== "string" ||
        (type !== "track" && type !== "album" && type !== "artist") || !isService(destination)) {
      throw new Error(`Invalid baseline at row ${index + 1}.`);
    }
    const source = linkFor(url);
    if (source === null || source.type !== type || source.service === destination) {
      throw new Error(`Invalid link for ${type} → ${destination} at row ${index + 1}.`);
    }
    const key = `${destination}/${type}`;
    if (seen.has(key)) throw new Error(`The live matcher list has a duplicate baseline for ${key}.`);
    seen.add(key);
    return { title, type, url, destination };
  });
}

export async function runChecks(
  checks: readonly Check[],
  resolve: Decide,
  pause: (ms: number) => Promise<void>,
  onAttempt?: (check: Check, outcome: Outcome, attempt: number) => void,
): Promise<Result[]> {
  const results = checks.map((check) => ({ check, outcomes: new Array<Outcome>() }));
  for (let attempt = 1; attempt <= RETRIES + 1; attempt++) {
    for (const { check, outcomes } of results) {
      if (outcomes.at(-1) === "exact") continue;
      const decision = await resolve(check.url, check.destination);
      const outcome = decision.kind === "leave" ? "leave" : decision.how;
      outcomes.push(outcome);
      onAttempt?.(check, outcome, attempt);
    }
    if (attempt <= RETRIES && results.some(({ outcomes }) => outcomes.at(-1) !== "exact")) {
      await pause(RETRY_PAUSE_MS);
    } else {
      break;
    }
  }
  return results;
}

function nameOf(check: Check): string {
  return `${check.type === "track" ? "song" : check.type} → ${SERVICE_NAMES[check.destination]}`;
}

export function summarize(results: readonly Result[]): Report {
  const failed = results.filter(({ outcomes }) => outcomes.at(-1) !== "exact");
  const total = results.length;
  if (failed.length * 2 > total) {
    return {
      status: "inconclusive",
      body: `${failed.length} of ${total} links did not match after ${RETRIES + 1} attempts. Most links failed, so no issue was changed.`,
    };
  }
  if (failed.length === 0) {
    return { status: "healthy", body: `All ${total} fixed links matched exactly again. Closing the live matcher issue.` };
  }
  return {
    status: "regression",
    body: [
      "<!-- crosstune-live-matcher -->",
      `${failed.length} of ${total} fixed links no longer opened an exact match after ${RETRIES + 1} attempts:`,
      "",
      ...failed.map(({ check, outcomes }) => `- [${check.title}](${check.url}) (${nameOf(check)}): expected exact, got ${outcomes.join(", ")}.`),
    ].join("\n"),
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const file = new URL("live-check-links.json", import.meta.url);
  const country = process.env.COUNTRY ?? "US";
  const io = { fetch: realFetcher(5_000), country };
  console.log(`Checking fixed links with COUNTRY=${country}.`);
  const results = await runChecks(
    readChecks(JSON.parse(readFileSync(file, "utf8"))),
    (url, destination) => decide(url, destination, io),
    (ms) => wait(ms),
    (check, outcome, attempt) => console.log(`Attempt ${attempt}: ${check.title} (${nameOf(check)}) → ${outcome}`),
  );
  const { status, body } = summarize(results);
  if (status === "inconclusive") {
    console.error(body);
    process.exitCode = 1;
  } else {
    const run = process.env.RUN_URL;
    const report = { status, title: ISSUE_TITLE, body: run ? `${body}\n\n[Check run](${run})` : body };
    const output = process.env.GITHUB_OUTPUT;
    if (output) appendFileSync(output, `report=${JSON.stringify(report)}\n`);
    if (process.env.DRY_RUN !== "false") {
      console.log(status === "regression"
        ? `\nDry run, would open or update "${report.title}":\n${report.body}`
        : `\nDry run, would comment and close "${report.title}" if open:\n${report.body}`);
    }
  }
}
