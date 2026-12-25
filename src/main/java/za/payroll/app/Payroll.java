package za.payroll.app;

import static za.payroll.engine.Money.rand;
import static za.payroll.engine.Money.show;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import za.payroll.engine.*;
import za.payroll.engine.PayInput.*;

@Service
public class Payroll {
  public record Employee(UUID id, String name, String job, LocalDate born, LocalDate started, LocalDate ended, BigDecimal hoursPerWeek,
      BigDecimal retirementPercent, int medicalMembers, String bankLast4, long monthlyCents) {}
  public record Run(UUID id, LocalDate month, String status, String submittedBy, String approvedBy) {}
  public record ExtraRow(long id, UUID employeeId, Kind kind, BigDecimal quantity, long cents, String note) {}
  public record Slip(UUID employeeId, String name, String job, String bankLast4, Payslip pay, Long lastNet, List<String> warnings) {}
  public record Totals(long gross, long net, long paye, long uif, long sdl, long retirement, long cost, long dueToSars, LocalDate sarsBy) {}
  public record JournalLine(String account, long debit, long credit) {}
  public record RunView(Run run, List<Slip> slips, List<ExtraRow> extras, Totals totals, List<JournalLine> journal) {}
  public record AuditRow(int n, OffsetDateTime at, String who, String what, String hash) {}
  public record AuditView(List<AuditRow> rows, boolean intact) {}

  static final String PREPARER = "Naledi (payroll)", APPROVER = "Thabo (finance)";
  static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
  private static final int MAX_EMPLOYEES = 40;

  private final JdbcClient db;
  private final JsonMapper json;
  private final SecureRandom random = new SecureRandom();

  Payroll(JdbcClient db, JsonMapper json) {
    this.db = db;
    this.json = json;
  }

  // ─── Companies ───────────────────────────────────────────────────────────

  UUID companyFor(String key) {
    return db.sql("UPDATE company SET last_seen = now() WHERE key_hash = ? RETURNING id").param(sha256(key)).query(UUID.class).optional()
        .orElseThrow(() -> new Refused(HttpStatus.UNAUTHORIZED, "This demo company has closed. Reload the page for a new one."));
  }

  @Transactional
  public String openDemo() {
    if (db.sql("SELECT count(*) FROM company").query(Integer.class).single() >= 200) throw new Refused(HttpStatus.SERVICE_UNAVAILABLE, "The demo is full right now. Try again later.");
    byte[] bytes = new byte[24];
    random.nextBytes(bytes);
    String key = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    UUID company = db.sql("INSERT INTO company (key_hash, name) VALUES (?, 'Karoo Coffee Roasters') RETURNING id").param(sha256(key)).query(UUID.class).single();
    new DemoData(this).fill(company);
    return key;
  }

  int closeIdle(Duration after) {
    return db.sql("DELETE FROM company WHERE last_seen < now() - make_interval(secs => ?)").param((double) after.toSeconds()).update();
  }

  // ─── Employees ───────────────────────────────────────────────────────────

  public List<Employee> employees(UUID company, LocalDate month) {
    return db.sql("""
        SELECT e.id, e.name, e.job, e.born, e.started, e.ended, e.hours_per_week, e.retirement_percent, e.medical_members, e.bank_last4,
               coalesce((SELECT monthly_cents FROM salary s WHERE s.employee_id = e.id AND s.from_month <= ? ORDER BY from_month DESC LIMIT 1),
                        (SELECT monthly_cents FROM salary s WHERE s.employee_id = e.id ORDER BY from_month LIMIT 1)) AS monthly_cents
        FROM employee e WHERE company_id = ? ORDER BY e.name""").params(month, company).query(Employee.class).list();
  }

  @Transactional
  public UUID hire(UUID company, String who, Employee e) {
    lock(company);
    if (db.sql("SELECT count(*) FROM employee WHERE company_id = ?").param(company).query(Integer.class).single() >= MAX_EMPLOYEES) throw Refused.conflict("This demo stops at " + MAX_EMPLOYEES + " employees.");
    if (e.started().isAfter(TaxYear.lastKnownDay())) throw Refused.conflict("There are no tax tables for that start date yet.");
    UUID id = db.sql("""
        INSERT INTO employee (company_id, name, job, born, started, hours_per_week, retirement_percent, medical_members, bank_last4)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (company_id, name) DO NOTHING RETURNING id""")
        .params(company, e.name(), e.job(), e.born(), e.started(), e.hoursPerWeek(), e.retirementPercent(), e.medicalMembers(), e.bankLast4())
        .query(UUID.class).optional().orElseThrow(() -> Refused.conflict("There's already someone called " + e.name() + "."));
    db.sql("INSERT INTO salary VALUES (?, ?, ?)").params(id, e.started().withDayOfMonth(1), e.monthlyCents()).update();
    record(company, who, "Added %s, %s, on %s a month".formatted(e.name(), e.job(), show(e.monthlyCents())));
    return id;
  }

  @Transactional
  public void raise(UUID company, String who, UUID employee, long cents) {
    lock(company);
    Run run = openRun(company);
    if (!run.status().equals("DRAFT")) throw Refused.conflict("Send the pay run back to draft first.");
    Employee e = employees(company, run.month()).stream().filter(x -> x.id().equals(employee)).findFirst().orElseThrow(() -> Refused.missing("employee"));
    db.sql("INSERT INTO salary VALUES (?, ?, ?) ON CONFLICT (employee_id, from_month) DO UPDATE SET monthly_cents = excluded.monthly_cents").params(employee, run.month(), cents).update();
    record(company, who, "Changed %s's salary from %s to %s, from %s".formatted(e.name(), show(e.monthlyCents()), show(cents), MONTH.format(run.month())));
  }

  // ─── Pay runs ────────────────────────────────────────────────────────────

  public List<Run> runs(UUID company) {
    return db.sql("SELECT id, month, status, submitted_by, approved_by FROM pay_run WHERE company_id = ? ORDER BY month DESC").param(company).query(Run.class).list();
  }

  private Run run(UUID company, UUID id) {
    return runs(company).stream().filter(r -> r.id().equals(id)).findFirst().orElseThrow(() -> Refused.missing("pay run"));
  }

  private Run openRun(UUID company) {
    return runs(company).stream().filter(r -> !r.status().equals("PAID")).findFirst().orElseThrow(() -> Refused.conflict("Start the next pay run first."));
  }

  Run start(UUID company, LocalDate month) {
    TaxYear.of(month);
    return db.sql("INSERT INTO pay_run (company_id, month) VALUES (?, ?) RETURNING id, month, status, submitted_by, approved_by").params(company, month).query(Run.class).single();
  }

  @Transactional
  public Run startNext(UUID company, String who) {
    lock(company);
    Run last = runs(company).getFirst();
    if (!last.status().equals("PAID")) throw Refused.conflict("Finish " + MONTH.format(last.month()) + " first.");
    LocalDate month = last.month().plusMonths(1);
    if (month.isAfter(TaxYear.lastKnownDay())) throw Refused.conflict("The tax tables for " + MONTH.format(month) + " aren't out yet, so this run can't start.");
    Run run = start(company, month);
    record(company, who, "Started the %s pay run".formatted(MONTH.format(month)));
    return run;
  }

  @Transactional
  public void addExtra(UUID company, String who, UUID runId, ExtraRow x) {
    lock(company);
    Run run = draft(company, runId);
    Employee e = working(company, run.month()).stream().filter(p -> p.id().equals(x.employeeId())).findFirst().orElseThrow(() -> Refused.missing("employee"));
    if (db.sql("SELECT count(*) FROM extra WHERE run_id = ?").param(runId).query(Integer.class).single() >= 200) throw Refused.conflict("That's enough changes for one run.");
    db.sql("INSERT INTO extra (run_id, employee_id, kind, quantity, cents, note) VALUES (?, ?, ?, ?, ?, ?)")
        .params(runId, x.employeeId(), x.kind().name(), x.quantity(), x.cents(), x.note()).update();
    record(company, who, "%s for %s: %s".formatted(x.note(), e.name(), x.cents() > 0 ? show(x.cents()) : x.quantity().stripTrailingZeros().toPlainString() + (x.kind() == Kind.UNPAID_LEAVE ? " days" : " hours")));
  }

  @Transactional
  public void removeExtra(UUID company, String who, UUID runId, long id) {
    lock(company);
    draft(company, runId);
    String note = db.sql("DELETE FROM extra WHERE id = ? AND run_id = ? RETURNING note").params(id, runId).query(String.class).optional().orElseThrow(() -> Refused.missing("change"));
    record(company, who, "Removed: " + note);
  }

  private Run draft(UUID company, UUID id) {
    Run run = run(company, id);
    if (!run.status().equals("DRAFT")) throw Refused.conflict("This run is locked. Send it back to draft to change it.");
    return run;
  }

  /** Fixes the figures. From here the database refuses any change to them. */
  @Transactional
  public void submit(UUID company, String who, UUID id) {
    lock(company);
    Run run = draft(company, id);
    List<Slip> slips = work(company, run, extras(id));
    if (slips.isEmpty()) throw Refused.conflict("Nobody is paid in this run.");
    slips.stream().filter(s -> s.pay().net() < 0).findFirst().ifPresent(s -> { throw Refused.conflict(s.name() + " would owe money. Lower the deductions first."); });
    for (Slip s : slips) save(id, s.employeeId(), s.pay());
    db.sql("UPDATE pay_run SET status = 'SUBMITTED', submitted_by = ? WHERE id = ?").params(who, id).update();
    record(company, who, "Sent the %s run for approval: %s for %d people".formatted(MONTH.format(run.month()), show(slips.stream().mapToLong(s -> s.pay().net()).sum()), slips.size()));
  }

  @Transactional
  public void approve(UUID company, String who, UUID id) {
    lock(company);
    Run run = expect(company, id, "SUBMITTED", "Only a run that's waiting for approval can be approved.");
    if (who.equals(run.submittedBy())) throw new Refused(HttpStatus.FORBIDDEN, "You sent this run, so someone else has to approve it.");
    db.sql("UPDATE pay_run SET status = 'APPROVED', approved_by = ? WHERE id = ?").params(who, id).update();
    record(company, who, "Approved the %s run".formatted(MONTH.format(run.month())));
  }

  @Transactional
  public void sendBack(UUID company, String who, UUID id) {
    lock(company);
    Run run = run(company, id);
    if (!run.status().equals("SUBMITTED") && !run.status().equals("APPROVED")) throw Refused.conflict("Only a run that hasn't been paid can go back to draft.");
    db.sql("UPDATE pay_run SET status = 'DRAFT', submitted_by = NULL, approved_by = NULL WHERE id = ?").param(id).update();
    db.sql("DELETE FROM payslip WHERE run_id = ?").param(id).update();
    record(company, who, "Sent the %s run back to draft".formatted(MONTH.format(run.month())));
  }

  @Transactional
  public void markPaid(UUID company, String who, UUID id) {
    lock(company);
    Run run = expect(company, id, "APPROVED", "A run must be approved before it's paid.");
    db.sql("UPDATE pay_run SET status = 'PAID' WHERE id = ?").param(id).update();
    record(company, who, "Marked the %s run as paid".formatted(MONTH.format(run.month())));
  }

  private Run expect(UUID company, UUID id, String status, String otherwise) {
    Run run = run(company, id);
    if (!run.status().equals(status)) throw Refused.conflict(otherwise);
    return run;
  }

  /** A draft is worked out fresh each time. After that, the saved payslips are what counts. */
  @Transactional(readOnly = true)
  public RunView view(UUID company, UUID id) {
    Run run = run(company, id);
    List<ExtraRow> extras = extras(id);
    List<Slip> slips = run.status().equals("DRAFT") ? work(company, run, extras) : saved(company, run);
    Totals t = totals(run, slips);
    return new RunView(run, slips, extras, t, journal(slips, t));
  }

  private List<ExtraRow> extras(UUID run) {
    return db.sql("SELECT id, employee_id, kind, quantity, cents, note FROM extra WHERE run_id = ? ORDER BY id").param(run).query(ExtraRow.class).list();
  }

  private List<Employee> working(UUID company, LocalDate month) {
    LocalDate end = month.plusMonths(1).minusDays(1);
    return employees(company, month).stream().filter(e -> !e.started().isAfter(end) && (e.ended() == null || !e.ended().isBefore(month))).toList();
  }

  private List<Slip> work(UUID company, Run run, List<ExtraRow> extras) {
    TaxYear tax = TaxYear.of(run.month());
    Map<UUID, YearToDate> before = yearSoFar(company, tax, run.month());
    Map<UUID, Long> last = lastNet(company, run.month());
    Map<UUID, List<ExtraRow>> own = extras.stream().collect(Collectors.groupingBy(ExtraRow::employeeId));
    return working(company, run.month()).stream().map(e -> {
      Payslip pay = calculate(e, run.month(), own.getOrDefault(e.id(), List.of()), before.getOrDefault(e.id(), YearToDate.NONE));
      return new Slip(e.id(), e.name(), e.job(), e.bankLast4(), pay, last.get(e.id()), warnings(tax, e, pay, last.get(e.id())));
    }).toList();
  }

  Payslip calculate(Employee e, LocalDate month, List<ExtraRow> extras, YearToDate before) {
    LocalDate end = month.plusMonths(1).minusDays(1);
    LocalDate from = e.started().isAfter(month) ? e.started() : month;
    LocalDate to = e.ended() != null && e.ended().isBefore(end) ? e.ended() : end;
    int days = (int) ChronoUnit.DAYS.between(from, to) + 1;
    return PayCalculator.calculate(new PayInput(month, e.born(), e.monthlyCents(), e.hoursPerWeek(), days, month.lengthOfMonth(), e.retirementPercent(), e.medicalMembers(),
        extras.stream().map(x -> new Extra(x.kind(), x.quantity(), x.cents(), x.note())).toList(), before));
  }

  /** The mistakes that usually slip through, said before anyone is paid. */
  private static List<String> warnings(TaxYear tax, Employee e, Payslip pay, Long lastNet) {
    List<String> out = new ArrayList<>();
    if (PayCalculator.hourlyRate(e.monthlyCents(), e.hoursPerWeek()).compareTo(tax.minimumWage().movePointRight(2)) < 0) out.add("Below the minimum wage of R" + tax.minimumWage() + " an hour");
    if (e.bankLast4() == null) out.add("No bank account");
    if (pay.net() < 0) out.add("Deductions are more than the pay");
    if (lastNet == null) out.add("First payslip");
    else if (lastNet > 0 && Math.abs(pay.net() - lastNet) * 100 > lastNet * 20) out.add("Take-home is %d%% %s than last month".formatted(Math.round(Math.abs(pay.net() - lastNet) * 100.0 / lastNet), pay.net() > lastNet ? "more" : "less"));
    return out;
  }

  Map<UUID, YearToDate> yearSoFar(UUID company, TaxYear tax, LocalDate month) {
    record Row(UUID employeeId, int months, long gross, long bonus, long retirement, long credit, long paye) {}
    return db.sql("""
        SELECT p.employee_id, count(*)::int AS months, sum(gross)::bigint AS gross, sum(bonus)::bigint AS bonus, sum(retirement)::bigint AS retirement, sum(medical_credit)::bigint AS credit, sum(paye)::bigint AS paye
        FROM payslip p JOIN pay_run r ON r.id = p.run_id WHERE r.company_id = ? AND r.month >= ? AND r.month < ? GROUP BY p.employee_id""")
        .params(company, tax.start(), month).query(Row.class).list().stream()
        .collect(Collectors.toMap(Row::employeeId, r -> new YearToDate(r.months, r.gross, r.bonus, r.retirement, r.credit, r.paye)));
  }

  private Map<UUID, Long> lastNet(UUID company, LocalDate month) {
    record Row(UUID employeeId, long net) {}
    return db.sql("SELECT p.employee_id, p.net FROM payslip p JOIN pay_run r ON r.id = p.run_id WHERE r.company_id = ? AND r.month = ?")
        .params(company, month.minusMonths(1)).query(Row.class).list().stream().collect(Collectors.toMap(Row::employeeId, Row::net));
  }

  void save(UUID run, UUID employee, Payslip p) {
    db.sql("INSERT INTO payslip VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb)")
        .params(run, employee, p.gross(), p.bonus(), p.retirement(), p.medicalCredit(), p.paye(), p.net(), json.writeValueAsString(p)).update();
  }

  private List<Slip> saved(UUID company, Run run) {
    record Row(UUID employeeId, String name, String job, String bankLast4, String document) {}
    Map<UUID, Long> last = lastNet(company, run.month());
    Map<UUID, Employee> people = employees(company, run.month()).stream().collect(Collectors.toMap(Employee::id, Function.identity()));
    return db.sql("SELECT p.employee_id, e.name, e.job, e.bank_last4, p.document::text AS document FROM payslip p JOIN employee e ON e.id = p.employee_id WHERE p.run_id = ? ORDER BY e.name")
        .param(run.id()).query(Row.class).list().stream().map(r -> {
          Payslip pay = json.readValue(r.document, Payslip.class);
          return new Slip(r.employeeId, r.name, r.job, r.bankLast4, pay, last.get(r.employeeId), warnings(TaxYear.of(run.month()), people.get(r.employeeId), pay, last.get(r.employeeId)));
        }).toList();
  }

  private static Totals totals(Run run, List<Slip> slips) {
    long gross = 0, net = 0, paye = 0, uif = 0, sdl = 0, retirement = 0, cost = 0;
    for (Slip s : slips) {
      Payslip p = s.pay();
      gross += p.gross(); net += p.net(); paye += p.paye(); uif += p.uif() + p.employerUif(); sdl += p.employerSdl(); retirement += p.retirement(); cost += p.cost();
    }
    // The monthly return to SARS is due by the 7th, or the last weekday before it.
    LocalDate by = run.month().plusMonths(1).withDayOfMonth(7);
    while (by.getDayOfWeek().getValue() > 5) by = by.minusDays(1);
    return new Totals(gross, net, paye, uif, sdl, retirement, cost, paye + uif + sdl, by);
  }

  private static List<JournalLine> journal(List<Slip> slips, Totals t) {
    long uifOwn = slips.stream().mapToLong(s -> s.pay().employerUif()).sum();
    long repaid = t.cost() - t.gross() - uifOwn - t.sdl();
    long other = t.gross() + repaid - t.retirement() - t.paye() - (t.uif() - uifOwn) - t.net();
    return List.of(new JournalLine("Salaries and wages", t.gross(), 0), new JournalLine("UIF and SDL expense", uifOwn + t.sdl(), 0), new JournalLine("Staff repayments", repaid, 0),
        new JournalLine("Bank: staff salaries", 0, t.net()), new JournalLine("Owed to SARS: PAYE, UIF and SDL", 0, t.dueToSars()),
        new JournalLine("Owed to the retirement fund", 0, t.retirement()), new JournalLine("Other deductions held", 0, other))
        .stream().filter(l -> l.debit() + l.credit() != 0).toList();
  }

  // ─── Record of changes ───────────────────────────────────────────────────

  /** One change at a time for each company, so records stay in order and two clicks can't both win. */
  private void lock(UUID company) {
    db.sql("SELECT id FROM company WHERE id = ? FOR UPDATE").param(company).query(UUID.class).optional().orElseThrow(() -> Refused.missing("company"));
  }

  void record(UUID company, String who, String what) {
    AuditRow last = db.sql("SELECT n, at, who, what, hash FROM audit WHERE company_id = ? ORDER BY n DESC LIMIT 1").param(company).query(AuditRow.class).optional().orElse(null);
    int n = last == null ? 1 : last.n() + 1;
    OffsetDateTime at = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    db.sql("INSERT INTO audit VALUES (?, ?, ?, ?, ?, ?)").params(company, n, at, who, what, fingerprint(last == null ? "" : last.hash(), n, at, who, what)).update();
  }

  public AuditView audit(UUID company) {
    List<AuditRow> rows = db.sql("SELECT n, at, who, what, hash FROM audit WHERE company_id = ? ORDER BY n").param(company).query(AuditRow.class).list();
    String before = "";
    boolean intact = true;
    for (int i = 0; i < rows.size(); i++) {
      AuditRow r = rows.get(i);
      intact &= r.n() == i + 1 && r.hash().equals(fingerprint(before, r.n(), r.at(), r.who(), r.what()));
      before = r.hash();
    }
    return new AuditView(rows.reversed().stream().limit(100).toList(), intact);
  }

  private static String fingerprint(String before, int n, OffsetDateTime at, String who, String what) {
    return sha256(String.join("\n", before, "" + n, "" + at.toInstant().toEpochMilli(), who, what));
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  void forceStatus(UUID run, String status) {
    db.sql("UPDATE pay_run SET status = ?, submitted_by = ?, approved_by = ? WHERE id = ?").params(status, PREPARER, APPROVER, run).update();
  }
}
