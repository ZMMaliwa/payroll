export type Line = { label: string; cents: number; why: string };
export type Pay = { earnings: Line[]; deductions: Line[]; gross: number; net: number; paye: number; uif: number; employerUif: number; employerSdl: number; cost: number };
export type Status = "DRAFT" | "SUBMITTED" | "APPROVED" | "PAID";
export type Run = { id: string; month: string; status: Status; submittedBy: string | null; approvedBy: string | null };
export type Slip = { employeeId: string; name: string; job: string; bankLast4: string | null; pay: Pay; lastNet: number | null; warnings: string[] };
export type Extra = { id: number; employeeId: string; kind: Kind; quantity: number; cents: number; note: string };
export type Kind = "OVERTIME" | "SUNDAY" | "UNPAID_LEAVE" | "BONUS" | "REPAYMENT" | "DEDUCTION";
export type RunView = {
  run: Run; slips: Slip[]; extras: Extra[];
  totals: { gross: number; net: number; paye: number; uif: number; sdl: number; retirement: number; cost: number; dueToSars: number; sarsBy: string };
  journal: { account: string; debit: number; credit: number }[];
};
export type Employee = { id: string; name: string; job: string; started: string; hoursPerWeek: number; retirementPercent: number; medicalMembers: number; bankLast4: string | null; monthlyCents: number };
export type Audit = { rows: { n: number; at: string; who: string; what: string; hash: string }[]; intact: boolean };
export type Person = "preparer" | "approver";

let person: Person = "preparer";
export const actAs = (p: Person) => { person = p; };

const KEY = "payroll-key";
let opening: Promise<string> | null = null;

async function request(path: string, method: string, body: unknown, key: string | null) {
  const res = await fetch("/api" + path, {
    method,
    headers: { "X-Person": person, ...(key && { Authorization: `Bearer ${key}` }), ...(body !== undefined && { "Content-Type": "application/json" }) },
    ...(body !== undefined && { body: JSON.stringify(body) }),
  }).catch(() => { throw new Error("Can't reach the server. Check your connection and try again."); });
  return res;
}

async function open() {
  const res = await request("/companies", "POST", undefined, null);
  const data = await res.json().catch(() => null);
  if (!res.ok) throw new Error(data?.error ?? "The demo couldn't start. Try again in a minute.");
  localStorage.setItem(KEY, data.key);
  return data.key as string;
}

/** Every visitor gets their own company. If the server has cleared it away, a new one opens. */
async function send(path: string, method = "GET", body?: unknown): Promise<Response> {
  const key = localStorage.getItem(KEY) ?? (await (opening ??= open().finally(() => { opening = null; })));
  const res = await request(path, method, body, key);
  if (res.status === 401) {
    if (localStorage.getItem(KEY) === key) localStorage.removeItem(KEY);
    if (method === "GET" && path === "/runs") return send(path);
    location.reload();
    return new Promise(() => {});
  }
  if (!res.ok) throw new Error((await res.json().catch(() => null))?.error ?? "Something went wrong. Try again.");
  return res;
}

export async function call<T>(path: string, method = "GET", body?: unknown): Promise<T> {
  const text = await (await send(path, method, body)).text();
  return (text ? JSON.parse(text) : undefined) as T;
}

export async function download(path: string, name: string) {
  const url = URL.createObjectURL(await (await send(path)).blob());
  const a = Object.assign(document.createElement("a"), { href: url, download: name });
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

export function money(cents: number) {
  const [rand, c] = (Math.abs(cents) / 100).toFixed(2).split(".") as [string, string];
  return `${cents < 0 ? "−" : ""}R${rand.replace(/\B(?=(\d{3})+$)/g, "\u00a0")}.${c}`;
}
/** "12 500,50" or "12500.50" to cents. */
export function readMoney(text: string): number | null {
  const clean = text.replace(/[Rr\s\u00a0]/g, "").replace(",", ".");
  return /^\d{1,8}(\.\d{1,2})?$/.test(clean) ? Math.round(Number(clean) * 100) : null;
}
export const monthName = (d: string) => new Date(d + "T12:00").toLocaleDateString("en-ZA", { month: "long", year: "numeric" });
export const dayName = (d: string) => new Date(d + "T12:00").toLocaleDateString("en-ZA", { day: "numeric", month: "long", year: "numeric" });
