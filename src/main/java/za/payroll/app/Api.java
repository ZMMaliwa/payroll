package za.payroll.app;

import static za.payroll.engine.Money.rand;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.dao.*;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import za.payroll.app.Payroll.*;
import za.payroll.engine.*;
import za.payroll.engine.PayInput.*;

@RestController
@RequestMapping("/api")
class Api {
  record NewEmployee(@NotBlank @Size(max = 60) String name, @NotBlank @Size(max = 60) String job, @NotNull @Past LocalDate born, @NotNull LocalDate started,
      @NotNull @DecimalMin("1") @DecimalMax("45") BigDecimal hoursPerWeek, @NotNull @DecimalMin("0") @DecimalMax("27.5") BigDecimal retirementPercent,
      @Min(0) @Max(20) int medicalMembers, @Pattern(regexp = "\\d{4}") String bankLast4, @Min(100) @Max(1_000_000_000) long monthlyCents) {}
  record NewSalary(@Min(100) @Max(1_000_000_000) long monthlyCents) {}
  record NewExtra(@NotNull UUID employeeId, @NotNull Kind kind, @DecimalMin("0") @DecimalMax("300") BigDecimal quantity, @Min(0) @Max(1_000_000_000) Long cents, @Size(max = 60) String note) {}
  record WhatIf(@Min(0) @Max(1_000_000_000) long cents, boolean fromNet, @Min(15) @Max(110) int age, @DecimalMin("0") @DecimalMax("27.5") @NotNull BigDecimal retirementPercent, @Min(0) @Max(20) int medicalMembers) {}

  private final Payroll payroll;
  private final AtomicInteger opened = new AtomicInteger();

  Api(Payroll payroll) { this.payroll = payroll; }

  private UUID company(String header) {
    return payroll.companyFor(header != null && header.startsWith("Bearer ") ? header.substring(7) : "");
  }
  /** The demo has no passwords. Visitors choose who to be, so they can see why two people are needed. */
  private static String who(String person) {
    return "approver".equals(person) ? Payroll.APPROVER : Payroll.PREPARER;
  }
  private static void preparerOnly(String person) {
    if ("approver".equals(person)) throw new Refused(HttpStatus.FORBIDDEN, "Finance checks and approves. Switch to payroll to make changes.");
  }

  @PostMapping("/companies")
  @ResponseStatus(HttpStatus.CREATED)
  Map<String, String> open() {
    if (opened.incrementAndGet() > 60) throw new Refused(HttpStatus.TOO_MANY_REQUESTS, "Too many new demos right now. Try again in a minute.");
    return Map.of("key", payroll.openDemo());
  }
  @Scheduled(fixedRate = 60_000) void tidy() { opened.set(0); payroll.closeIdle(Duration.ofHours(3)); }

  @GetMapping("/runs") List<Run> runs(@RequestHeader(value = "Authorization", required = false) String key) { return payroll.runs(company(key)); }
  @GetMapping("/runs/{id}") RunView run(@RequestHeader(value = "Authorization", required = false) String key, @PathVariable UUID id) { return payroll.view(company(key), id); }
  @PostMapping("/runs") Run next(@RequestHeader(value = "Authorization", required = false) String key, @RequestHeader(value = "X-Person", required = false) String person) {
    preparerOnly(person);
    return payroll.startNext(company(key), who(person));
  }
  @PostMapping("/runs/{id}/{step:submit|approve|send-back|paid}")
  void step(@RequestHeader(value = "Authorization", required = false) String key, @RequestHeader(value = "X-Person", required = false) String person, @PathVariable UUID id, @PathVariable String step) {
    UUID c = company(key);
    switch (step) {
      case "submit" -> { preparerOnly(person); payroll.submit(c, who(person), id); }
      case "approve" -> payroll.approve(c, who(person), id);
      case "send-back" -> payroll.sendBack(c, who(person), id);
      default -> payroll.markPaid(c, who(person), id);
    }
  }

  @PostMapping("/runs/{id}/extras")
  void extra(@RequestHeader(value = "Authorization", required = false) String key, @RequestHeader(value = "X-Person", required = false) String person, @PathVariable UUID id, @Valid @RequestBody NewExtra x) {
    preparerOnly(person);
    boolean counted = switch (x.kind()) { case OVERTIME, SUNDAY, UNPAID_LEAVE -> true; default -> false; };
    BigDecimal quantity = x.quantity() == null ? BigDecimal.ZERO : x.quantity();
    long cents = x.cents() == null ? 0 : x.cents();
    if (counted ? quantity.signum() <= 0 : cents <= 0) throw new Refused(HttpStatus.BAD_REQUEST, counted ? "Enter how many hours or days." : "Enter an amount.");
    String note = switch (x.kind()) { case OVERTIME -> "Overtime"; case SUNDAY -> "Sunday work"; case UNPAID_LEAVE -> "Unpaid leave"; case BONUS -> "Bonus"; case REPAYMENT -> "Repayment"; case DEDUCTION -> "Deduction"; };
    if (x.note() != null && !x.note().isBlank()) note = x.note().strip();
    payroll.addExtra(company(key), who(person), id, new ExtraRow(0, x.employeeId(), x.kind(), counted ? quantity : BigDecimal.ZERO, counted ? 0 : cents, note));
  }
  @DeleteMapping("/runs/{id}/extras/{extra}")
  void remove(@RequestHeader(value = "Authorization", required = false) String key, @RequestHeader(value = "X-Person", required = false) String person, @PathVariable UUID id, @PathVariable long extra) {
    preparerOnly(person);
    payroll.removeExtra(company(key), who(person), id, extra);
  }

  @GetMapping("/runs/{id}/payslips/{employee}")
  ResponseEntity<byte[]> pdf(@RequestHeader(value = "Authorization", required = false) String key, @PathVariable UUID id, @PathVariable UUID employee) {
    RunView v = payroll.view(company(key), id);
    Slip s = v.slips().stream().filter(x -> x.employeeId().equals(employee)).findFirst().orElseThrow(() -> Refused.missing("payslip"));
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore()).body(PayslipPdf.draw("Karoo Coffee Roasters", v.run(), s));
  }
  @GetMapping("/runs/{id}/bank-file")
  ResponseEntity<String> bank(@RequestHeader(value = "Authorization", required = false) String key, @PathVariable UUID id) {
    RunView v = payroll.view(company(key), id);
    if (!v.run().status().equals("APPROVED") && !v.run().status().equals("PAID")) throw Refused.conflict("The bank file is ready once the run is approved.");
    var csv = new StringBuilder("Name,Account ending,Amount,Reference\r\n");
    for (Slip s : v.slips()) csv.append("%s,%s,%d.%02d,SALARY %s\r\n".formatted(csv(s.name()), Objects.requireNonNullElse(s.bankLast4(), "MISSING"), s.pay().net() / 100, s.pay().net() % 100, v.run().month().toString().substring(0, 7)));
    return ResponseEntity.ok().contentType(new MediaType("text", "csv", java.nio.charset.StandardCharsets.UTF_8)).body(csv.toString());
  }
  /** Quoted, and kept from running as a formula when opened in a spreadsheet. */
  static String csv(String text) {
    String safe = text.matches("^[=+\\-@\\t\\r].*") ? "'" + text : text;
    return '"' + safe.replace("\"", "\"\"") + '"';
  }

  @GetMapping("/employees") List<Employee> employees(@RequestHeader(value = "Authorization", required = false) String key) {
    UUID c = company(key);
    return payroll.employees(c, payroll.runs(c).getFirst().month());
  }
  @PostMapping("/employees") @ResponseStatus(HttpStatus.CREATED)
  void hire(@RequestHeader(value = "Authorization", required = false) String key, @RequestHeader(value = "X-Person", required = false) String person, @Valid @RequestBody NewEmployee e) {
    preparerOnly(person);
    payroll.hire(company(key), who(person), new Employee(null, e.name().strip(), e.job().strip(), e.born(), e.started(), null, e.hoursPerWeek(), e.retirementPercent(), e.medicalMembers(), e.bankLast4(), e.monthlyCents()));
  }
  @PutMapping("/employees/{id}/salary")
  void raise(@RequestHeader(value = "Authorization", required = false) String key, @RequestHeader(value = "X-Person", required = false) String person, @PathVariable UUID id, @Valid @RequestBody NewSalary s) {
    preparerOnly(person);
    payroll.raise(company(key), who(person), id, s.monthlyCents());
  }
  @GetMapping("/audit") AuditView audit(@RequestHeader(value = "Authorization", required = false) String key) { return payroll.audit(company(key)); }

  /** For anyone: what a salary leaves you, or what salary leaves you that much. */
  @PostMapping("/what-if")
  Map<String, Object> whatIf(@Valid @RequestBody WhatIf w) {
    LocalDate now = LocalDate.now().isAfter(TaxYear.lastKnownDay()) ? TaxYear.lastKnownDay() : LocalDate.now();
    LocalDate born = TaxYear.lastKnownDay().minusYears(w.age());
    java.util.function.LongFunction<Payslip> pay = salary -> PayCalculator.calculate(new PayInput(now.withDayOfMonth(1), born, salary, new BigDecimal(40), 30, 30, w.retirementPercent(), w.medicalMembers(), List.of(), YearToDate.NONE));
    long salary = w.fromNet() ? PayCalculator.salaryForNet(w.cents(), s -> pay.apply(s).net()) : w.cents();
    return Map.of("salary", salary, "pay", pay.apply(salary));
  }

  record Problem(String error) {}
  @ExceptionHandler(Refused.class) ResponseEntity<Problem> refused(Refused e) { return ResponseEntity.status(e.status).body(new Problem(e.getMessage())); }
  @ExceptionHandler(MethodArgumentNotValidException.class) @ResponseStatus(HttpStatus.BAD_REQUEST) Problem invalid(MethodArgumentNotValidException e) {
    var f = e.getBindingResult().getFieldError();
    return new Problem(f == null ? "Something in the form isn't right." : f.getField() + " " + f.getDefaultMessage());
  }
  @ExceptionHandler({org.springframework.http.converter.HttpMessageNotReadableException.class, org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
  @ResponseStatus(HttpStatus.BAD_REQUEST) Problem unreadable(Exception e) { return new Problem("That request couldn't be read."); }
  @ExceptionHandler({DataIntegrityViolationException.class, PessimisticLockingFailureException.class}) @ResponseStatus(HttpStatus.CONFLICT) Problem clash(DataAccessException e) { return new Problem("That's no longer possible. Reload and try again."); }
}

@RestController
class Health {
  private final org.springframework.jdbc.core.simple.JdbcClient db;
  Health(org.springframework.jdbc.core.simple.JdbcClient db) { this.db = db; }
  @GetMapping("/healthz") Map<String, Boolean> ok() { return Map.of("ok", db.sql("SELECT 1").query(Integer.class).single() == 1); }
}
