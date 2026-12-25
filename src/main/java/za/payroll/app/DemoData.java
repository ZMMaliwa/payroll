package za.payroll.app;

import static za.payroll.engine.Money.rand;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import za.payroll.app.Payroll.*;
import za.payroll.engine.*;
import za.payroll.engine.PayInput.Kind;

/** A made-up coffee roaster with a paid history since March, and this month's run open. */
final class DemoData {
  private final Payroll payroll;
  DemoData(Payroll payroll) { this.payroll = payroll; }

  void fill(UUID company) {
    LocalDate today = LocalDate.now().isAfter(TaxYear.lastKnownDay()) ? TaxYear.lastKnownDay() : LocalDate.now();
    LocalDate current = today.withDayOfMonth(1), first = TaxYear.of(current).start();
    String who = Payroll.PREPARER;
    Map<String, UUID> ids = new HashMap<>();
    hire(ids, company, "Amahle Dlamini", "Head roaster", 1988, "2021-02-01", 45, "7.5", 3, "4417", 38_500);
    hire(ids, company, "Johan Botha", "Delivery driver", 1959, "2019-06-01", 45, "0", 2, "0932", 14_200);
    hire(ids, company, "Lindiwe Khumalo", "Managing director", 1979, "2018-01-01", 40, "15", 4, "7781", 112_000);
    hire(ids, company, "Pieter van Wyk", "Accountant", 1985, "2022-09-01", 40, "10", 1, "3306", 52_000);
    hire(ids, company, "Refilwe Mokoena", "Barista", 2001, "2024-11-01", 40, "0", 0, "5520", 7_900);
    hire(ids, company, "Yusuf Patel", "Sales lead", 1992, "2023-04-01", 40, "7.5", 2, "1189", 44_000);
    for (LocalDate m = first; m.isBefore(current); m = m.plusMonths(1)) {
      Run run = payroll.start(company, m);
      Map<UUID, PayInput.YearToDate> before = payroll.yearSoFar(company, TaxYear.of(m), m);
      for (Employee e : payroll.employees(company, m)) payroll.save(run.id(), e.id(), payroll.calculate(e, m, List.of(), before.getOrDefault(e.id(), PayInput.YearToDate.NONE)));
      payroll.forceStatus(run.id(), "PAID");
    }
    Run open = payroll.start(company, current);
    payroll.record(company, who, "Started the %s pay run".formatted(Payroll.MONTH.format(current)));
    // Paid under the minimum wage, joined mid-month and without a bank account: things the checks should catch.
    ids.put("Sizwe", payroll.hire(company, who, new Employee(null, "Sizwe Ndlovu", "Packer", LocalDate.of(2003, 8, 19), current.plusDays(14), null, new BigDecimal(45), BigDecimal.ZERO, 0, null, rand(5_600))));
    payroll.addExtra(company, who, open.id(), new ExtraRow(0, ids.get("Yusuf Patel"), Kind.BONUS, BigDecimal.ZERO, rand(20_000), "Sales bonus"));
    payroll.addExtra(company, who, open.id(), new ExtraRow(0, ids.get("Amahle Dlamini"), Kind.OVERTIME, new BigDecimal("6.5"), 0, "Overtime"));
    payroll.addExtra(company, who, open.id(), new ExtraRow(0, ids.get("Johan Botha"), Kind.REPAYMENT, BigDecimal.ZERO, 64_250, "Fuel repaid"));
  }

  private void hire(Map<String, UUID> ids, UUID company, String name, String job, int born, String started, int hours, String retirement, int medical, String bank, long salary) {
    ids.put(name, payroll.hire(company, Payroll.PREPARER, new Employee(null, name, job, LocalDate.of(born, 4, 12), LocalDate.parse(started), null, new BigDecimal(hours), new BigDecimal(retirement), medical, bank, rand(salary))));
  }
}
