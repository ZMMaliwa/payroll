import { StrictMode, useCallback, useEffect, useRef, useState, type FormEvent, type ReactNode } from "react";
import { createRoot } from "react-dom/client";
import { actAs, call, dayName, download, money, monthName, readMoney, type Audit, type Employee, type Kind, type Pay, type Person, type Run, type RunView, type Slip } from "./api";
import "./style.css";

const TABS = { run: "Pay run", people: "Employees", whatif: "Salary calculator", history: "Record of changes" } as const;
type Tab = keyof typeof TABS;
const PEOPLE: Record<Person, string> = { preparer: "Naledi, payroll", approver: "Thabo, finance" };
const STATUS = { DRAFT: "Draft", SUBMITTED: "Waiting for approval", APPROVED: "Approved", PAID: "Paid" };

function App() {
  const [tab, setTab] = useState<Tab>("run");
  const [person, setPerson] = useState<Person>("preparer");
  const [runs, setRuns] = useState<Run[]>([]);
  const [chosen, setChosen] = useState<string | null>(null);
  const [view, setView] = useState<RunView | null>(null);
  const [message, setMessage] = useState<{ text: string; bad?: boolean } | null>(null);
  const [busy, setBusy] = useState(false);
  actAs(person);

  const load = useCallback(async (id?: string | null) => {
    const all = await call<Run[]>("/runs");
    const run = all.find((r) => r.id === id) ?? all[0]!;
    const next = await call<RunView>(`/runs/${run.id}`);
    setRuns(all); setChosen(run.id); setView(next);
  }, []);
  useEffect(() => { load().catch((e) => setMessage({ text: e.message, bad: true })); }, [load]);

  /** Runs one action, shows the outcome, and always shows the figures as the server now has them. */
  const act = async (work: () => Promise<unknown>, done?: string, go = chosen) => {
    setBusy(true); setMessage(null);
    try { await work(); await load(go); if (done) setMessage({ text: done }); return true; }
    catch (e) { setMessage({ text: (e as Error).message, bad: true }); return false; }
    finally { setBusy(false); }
  };

  return (
    <>
      <header>
        <div className="bar">
          <strong className="brand">Karoo Coffee Roasters <span>Payroll</span></strong>
          <label className="who">You are
            <select value={person} onChange={(e) => { setPerson(e.target.value as Person); setMessage(null); }}>
              {Object.entries(PEOPLE).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
            </select>
          </label>
        </div>
        <nav aria-label="Sections">{(Object.keys(TABS) as Tab[]).map((t) => <button key={t} aria-current={t === tab ? "page" : undefined} onClick={() => { setTab(t); setMessage(null); }}>{TABS[t]}</button>)}</nav>
      </header>
      <main>
        <p className="note">A demonstration with made-up people and money. It uses the SARS tables for 2026/27, but don't use it to pay anyone.</p>
        <div aria-live="polite">{message && <p className={message.bad ? "message bad" : "message"}>{message.text}</p>}</div>
        {tab === "whatif" ? <WhatIf /> : tab === "history" ? <History /> : !view ? <p>{message ? "" : "Opening your demo company…"}</p>
          : tab === "people" ? <People act={act} busy={busy} locked={person === "approver"} />
          : <PayRun key={view.run.id} {...{ view, runs, person, busy, act }} choose={(id) => load(id).catch((e) => setMessage({ text: e.message, bad: true }))} />}
      </main>
    </>
  );
}

type Act = (work: () => Promise<unknown>, done?: string, go?: string | null) => Promise<boolean>;

function PayRun({ view, runs, person, busy, act, choose }: { view: RunView; runs: Run[]; person: Person; busy: boolean; act: Act; choose: (id: string) => void }) {
  const { run, slips, totals } = view;
  const [open, setOpen] = useState<string | null>(null);
  const slip = slips.find((s) => s.employeeId === open);
  const flagged = slips.filter((s) => s.warnings.length).length;
  const step = (name: string, done: string) => act(() => call(`/runs/${run.id}/${name}`, "POST"), done);
  const mine = person === "preparer";

  return (
    <>
      <div className="title">
        <h1>{monthName(run.month)}</h1>
        <span className={"status " + run.status}>{STATUS[run.status]}</span>
        <label className="month">Month <select value={run.id} onChange={(e) => choose(e.target.value)}>{runs.map((r) => <option key={r.id} value={r.id}>{monthName(r.month)}</option>)}</select></label>
      </div>
      <section className="summary" aria-label="Totals">
        <div className="big"><span>Take-home pay for {slips.length} people</span><strong>{money(totals.net)}</strong></div>
        <dl>
          <div><dt>Owed to SARS by {dayName(totals.sarsBy)}</dt><dd>{money(totals.dueToSars)}</dd></div>
          <div><dt>Total cost to the company</dt><dd>{money(totals.cost)}</dd></div>
        </dl>
        <div className="actions">
          {run.status === "DRAFT" && <><button className="main" disabled={busy || !mine} onClick={() => step("submit", "Sent for approval. The figures are now locked. Switch to Thabo at the top to approve it.")}>Send for approval</button><p>{mine ? (flagged ? `${flagged} ${flagged === 1 ? "person needs" : "people need"} a look first` : "Nothing stands out") : "Naledi prepares the run and sends it to you"}</p></>}
          {run.status === "SUBMITTED" && <><button className="main" disabled={busy} onClick={() => step("approve", "Approved. The bank file is ready.")}>Approve</button><button disabled={busy} onClick={() => step("send-back", "Sent back to draft.")}>Send back</button><p>Sent by {run.submittedBy}. Someone else has to approve it</p></>}
          {run.status === "APPROVED" && <><button className="main" disabled={busy} onClick={() => step("paid", "Marked as paid. This run can't change any more.")}>Mark as paid</button><button disabled={busy} onClick={() => step("send-back", "Sent back to draft.")}>Send back</button></>}
          {(run.status === "APPROVED" || run.status === "PAID") && <button disabled={busy} onClick={() => act(() => download(`/runs/${run.id}/bank-file`, `bank-${run.month.slice(0, 7)}.csv`))}>Download bank file</button>}
          {run.status === "PAID" && runs[0]!.id === run.id && <button className="main" disabled={busy || !mine} onClick={() => act(() => call("/runs", "POST"), "Next month is open.", null)}>Start next month</button>}
        </div>
      </section>

      <div className="scroll"><table>
        <caption>Choose a person to see how their pay was worked out</caption>
        <thead><tr><th>Name</th><th className="n">Gross</th><th className="n wide">PAYE</th><th className="n">Take-home</th><th className="n wide">Last month</th></tr></thead>
        <tbody>{slips.map((s) => (
          <tr key={s.employeeId}>
            <td><button className="link" onClick={() => setOpen(s.employeeId)}>{s.name}</button><small>{s.job}</small>{s.warnings.map((w) => <em key={w}>{w}</em>)}</td>
            <td className="n">{money(s.pay.gross)}</td><td className="n wide">{money(s.pay.paye)}</td><td className="n"><b>{money(s.pay.net)}</b></td><td className="n wide">{s.lastNet === null ? "None" : money(s.lastNet)}</td>
          </tr>))}</tbody>
      </table></div>

      <details><summary>Accounting entries for this run</summary>
        <div className="scroll"><table><thead><tr><th>Account</th><th className="n">Debit</th><th className="n">Credit</th></tr></thead>
          <tbody>{view.journal.map((l) => <tr key={l.account}><td>{l.account}</td><td className="n">{l.debit ? money(l.debit) : ""}</td><td className="n">{l.credit ? money(l.credit) : ""}</td></tr>)}
            <tr><th>Total</th><td className="n"><b>{money(view.journal.reduce((a, l) => a + l.debit, 0))}</b></td><td className="n"><b>{money(view.journal.reduce((a, l) => a + l.credit, 0))}</b></td></tr></tbody></table></div>
      </details>
      {slip && <Panel title={slip.name} close={() => setOpen(null)}><SlipView {...{ slip, view, act, busy }} canEdit={run.status === "DRAFT" && mine} /></Panel>}
    </>
  );
}

function Panel({ title, close, children }: { title: string; close: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => { const d = ref.current!; d.showModal(); return () => d.close(); }, []);
  return (
    <dialog ref={ref} aria-label={title} onCancel={(e) => { e.preventDefault(); close(); }} onClick={(e) => { if (e.target === ref.current) close(); }}>
      <div className="panel"><div className="top"><h2>{title}</h2><button onClick={close}>Close</button></div>{children}</div>
    </dialog>
  );
}

function Working({ pay }: { pay: Pay }) {
  const part = (heading: string, lines: Pay["earnings"]) => (
    <section className="lines"><h3>{heading}</h3>{lines.map((l, i) => <div key={i}><span>{l.label}<small>{l.why}</small></span><b>{money(l.cents)}</b></div>)}</section>
  );
  return (
    <>
      {part("Earnings", pay.earnings)}{part("Deductions", pay.deductions)}
      <p className="net"><span>Take-home pay</span><strong>{money(pay.net)}</strong></p>
      <p className="quiet">The company also pays {money(pay.employerUif)} UIF and {money(pay.employerSdl)} skills levy, so the total cost is {money(pay.cost)}.</p>
    </>
  );
}

const KINDS: Record<Kind, [string, "hours" | "days" | "money"]> = {
  OVERTIME: ["Overtime (1.5 times)", "hours"], SUNDAY: ["Sunday work (double)", "hours"], UNPAID_LEAVE: ["Unpaid leave", "days"],
  BONUS: ["Bonus", "money"], REPAYMENT: ["Repay an expense", "money"], DEDUCTION: ["Deduct after tax", "money"],
};

function SlipView({ slip, view, act, busy, canEdit }: { slip: Slip; view: RunView; act: Act; busy: boolean; canEdit: boolean }) {
  const [kind, setKind] = useState<Kind>("OVERTIME");
  const [amount, setAmount] = useState("");
  const [note, setNote] = useState("");
  const [error, setError] = useState("");
  const unit = KINDS[kind][1];
  const mine = view.extras.filter((x) => x.employeeId === slip.employeeId);
  const add = async (e: FormEvent) => {
    e.preventDefault();
    const value = unit === "money" ? readMoney(amount) : Number(amount.replace(",", "."));
    if (!value || value < 0) return setError(unit === "money" ? "Enter an amount, like 1500 or 1500.50" : `Enter the number of ${unit}`);
    setError("");
    if (await act(() => call(`/runs/${view.run.id}/extras`, "POST", { employeeId: slip.employeeId, kind, note: note || null, ...(unit === "money" ? { cents: value } : { quantity: value }) }))) { setAmount(""); setNote(""); }
    else setError("That couldn't be added. Check the amount and try again.");
  };
  return (
    <>
      <p className="quiet">{slip.job}. {slip.bankLast4 ? `Paid to the account ending ${slip.bankLast4}.` : "No bank account on record."}</p>
      {slip.warnings.map((w) => <p className="flag" key={w}>{w}</p>)}
      <Working pay={slip.pay} />
      <button onClick={() => act(() => download(`/runs/${view.run.id}/payslips/${slip.employeeId}`, `payslip-${slip.name.replaceAll(" ", "-")}-${view.run.month.slice(0, 7)}.pdf`))}>Download payslip (PDF)</button>
      {canEdit && <form onSubmit={add} className="change">
        <h3>Change this month</h3>
        {mine.map((x) => <p key={x.id} className="extra"><span>{x.note}: {x.cents ? money(x.cents) : `${x.quantity} ${KINDS[x.kind][1]}`}</span><button type="button" disabled={busy} onClick={() => act(() => call(`/runs/${view.run.id}/extras/${x.id}`, "DELETE"))}>Remove</button></p>)}
        <div className="fields">
          <label>What<select value={kind} onChange={(e) => { setKind(e.target.value as Kind); setError(""); }}>{Object.entries(KINDS).map(([k, [label]]) => <option key={k} value={k}>{label}</option>)}</select></label>
          <label>{unit === "money" ? "Amount in rand" : unit === "hours" ? "Hours" : "Days"}<input inputMode="decimal" value={amount} onChange={(e) => setAmount(e.target.value)} /></label>
          {unit === "money" && <label>Shown on the payslip as<input maxLength={60} value={note} placeholder={kind === "BONUS" ? "Bonus" : kind === "REPAYMENT" ? "Repayment" : "Deduction"} onChange={(e) => setNote(e.target.value)} /></label>}
        </div>
        {error && <p className="flag" role="alert">{error}</p>}
        <button className="main" disabled={busy}>Add</button>
      </form>}
    </>
  );
}

function People({ act, busy, locked }: { act: Act; busy: boolean; locked: boolean }) {
  const [list, setList] = useState<Employee[] | null>(null);
  const [raise, setRaise] = useState<Employee | null>(null);
  const [adding, setAdding] = useState(false);
  const [error, setError] = useState("");
  const load = useCallback(() => call<Employee[]>("/employees").then(setList).catch((e) => setError(e.message)), []);
  useEffect(() => { load(); }, [load]);
  const saveRaise = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const cents = readMoney(String(new FormData(e.currentTarget).get("salary")));
    if (!cents) return setError("Enter a salary, like 25000");
    const who = raise!;
    if (await act(() => call(`/employees/${who.id}/salary`, "PUT", { monthlyCents: cents }), `${who.name}'s salary is now ${money(cents)} a month.`)) await load();
    setRaise(null); setError("");
  };
  const hire = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const f = Object.fromEntries(new FormData(e.currentTarget)) as Record<string, string>;
    const cents = readMoney(f.salary!);
    if (!cents) return setError("Enter a salary, like 25000");
    const ok = await act(() => call("/employees", "POST", { name: f.name, job: f.job, born: f.born, started: f.started, hoursPerWeek: Number(f.hours), retirementPercent: Number(f.retirement), medicalMembers: Number(f.medical), bankLast4: f.bank || null, monthlyCents: cents }), `${f.name} was added.`);
    setAdding(false); setError("");
    if (ok) await load();
  };
  return (
    <>
      <div className="title"><h1>Employees</h1><button className="main" disabled={locked} onClick={() => { setAdding(true); setError(""); }}>Add an employee</button></div>
      {error && !adding && !raise && <p className="message bad">{error}</p>}
      <div className="scroll"><table>
        <thead><tr><th>Name</th><th className="n">Monthly salary</th><th className="wide">Hours a week</th><th className="wide">Retirement</th><th className="wide">On medical aid</th><th></th></tr></thead>
        <tbody>{list?.map((e) => <tr key={e.id}><td><b>{e.name}</b><small>{e.job}, since {dayName(e.started)}</small></td><td className="n">{money(e.monthlyCents)}</td><td className="wide">{e.hoursPerWeek}</td><td className="wide">{e.retirementPercent ? `${e.retirementPercent}%` : "None"}</td><td className="wide">{e.medicalMembers || "None"}</td><td className="n"><button disabled={locked} onClick={() => { setRaise(e); setError(""); }}>Change salary</button></td></tr>)}</tbody>
      </table></div>
      {raise && <Panel title={`${raise.name}'s salary`} close={() => setRaise(null)}><form onSubmit={saveRaise} className="fields one"><p className="quiet">Applies from the open pay run. Payslips already paid stay as they were.</p><label>Monthly salary in rand<input name="salary" inputMode="decimal" defaultValue={raise.monthlyCents / 100} autoFocus /></label>{error && <p className="flag" role="alert">{error}</p>}<button className="main" disabled={busy}>Save</button></form></Panel>}
      {adding && <Panel title="Add an employee" close={() => setAdding(false)}><form onSubmit={hire} className="fields one">
        <p className="quiet">Use made-up details. This is a public demonstration.</p>
        <label>Name<input name="name" required maxLength={60} autoFocus /></label><label>Job<input name="job" required maxLength={60} /></label>
        <label>Date of birth<input name="born" type="date" required /></label><label>First day<input name="started" type="date" required /></label>
        <label>Monthly salary in rand<input name="salary" required inputMode="decimal" /></label><label>Hours a week<input name="hours" type="number" min={1} max={45} step={0.5} defaultValue={40} required /></label>
        <label>Retirement fund, % of salary<input name="retirement" type="number" min={0} max={27.5} step={0.5} defaultValue={0} required /></label><label>People on their medical aid, themselves included<input name="medical" type="number" min={0} max={20} defaultValue={0} required /></label>
        <label>Last 4 digits of bank account<input name="bank" pattern="\d{4}" maxLength={4} inputMode="numeric" /></label>
        {error && <p className="flag" role="alert">{error}</p>}<button className="main" disabled={busy}>Add</button></form></Panel>}
    </>
  );
}

function WhatIf() {
  const [form, setForm] = useState({ amount: "25000", fromNet: false, age: "35", retirement: "0", medical: "0" });
  const [result, setResult] = useState<{ salary: number; pay: Pay } | null>(null);
  const [error, setError] = useState("");
  const set = (x: Partial<typeof form>) => setForm((f) => ({ ...f, ...x }));
  useEffect(() => {
    const cents = readMoney(form.amount), age = Number(form.age), retirement = Number(form.retirement.replace(",", ".")), medical = Number(form.medical);
    if (!cents || !(age >= 15 && age <= 110) || !(retirement >= 0 && retirement <= 27.5) || !(Number.isInteger(medical) && medical >= 0 && medical <= 20)) return setError("Check the numbers. Age is 15 to 110, retirement up to 27.5%.");
    let current = true;
    const t = setTimeout(() => call<{ salary: number; pay: Pay }>("/what-if", "POST", { cents, fromNet: form.fromNet, age, retirementPercent: retirement, medicalMembers: medical })
      .then((r) => { if (current) { setResult(r); setError(""); } }).catch((e) => { if (current) setError(e.message); }), 250);
    return () => { current = false; clearTimeout(t); };
  }, [form]);
  return (
    <>
      <div className="title"><h1>Salary calculator</h1></div>
      <div className="split">
        <div className="fields one">
          <label>I know the<select value={form.fromNet ? "net" : "gross"} onChange={(e) => set({ fromNet: e.target.value === "net" })}><option value="gross">salary before tax</option><option value="net">take-home pay I want</option></select></label>
          <label>Amount a month, in rand<input inputMode="decimal" value={form.amount} onChange={(e) => set({ amount: e.target.value })} /></label>
          <label>Age<input inputMode="numeric" value={form.age} onChange={(e) => set({ age: e.target.value })} /></label>
          <label>Retirement fund, % of salary<input inputMode="decimal" value={form.retirement} onChange={(e) => set({ retirement: e.target.value })} /></label>
          <label>People on your medical aid, yourself included<input inputMode="numeric" value={form.medical} onChange={(e) => set({ medical: e.target.value })} /></label>
        </div>
        <div aria-live="polite">{error ? <p className="flag">{error}</p> : result && <>{form.fromNet && <p className="answer">You need a salary of <strong>{money(result.salary)}</strong> a month.</p>}<Working pay={result.pay} /></>}</div>
      </div>
    </>
  );
}

function History() {
  const [audit, setAudit] = useState<Audit | null>(null);
  const [error, setError] = useState("");
  useEffect(() => { call<Audit>("/audit").then(setAudit).catch((e) => setError(e.message)); }, []);
  if (!audit) return <p>{error || "Loading…"}</p>;
  return (
    <>
      <div className="title"><h1>Record of changes</h1></div>
      <p className={audit.intact ? "message" : "message bad"}>{audit.intact ? "Checked just now: no record has been changed or removed." : "Warning: a record was changed or removed after it was written."}</p>
      <ol className="history" reversed start={audit.rows[0]?.n}>{audit.rows.map((r) => <li key={r.n}><b>{r.what}</b><small>{r.who}, {new Date(r.at).toLocaleString("en-ZA", { dateStyle: "medium", timeStyle: "short" })}. Fingerprint {r.hash.slice(0, 12)}</small></li>)}</ol>
    </>
  );
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
