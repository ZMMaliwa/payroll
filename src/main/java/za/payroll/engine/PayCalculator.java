package za.payroll.engine;

import static za.payroll.engine.Money.rand;
import static za.payroll.engine.Money.share;
import static za.payroll.engine.Money.show;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import za.payroll.engine.PayInput.Extra;
import za.payroll.engine.PayInput.YearToDate;
import za.payroll.engine.Payslip.Line;

/**
 * Works out one payslip. No database, no clock, no settings, so every rule can be tested on its own.
 *
 * <p>Tax is worked out on the year so far, not on the month alone: the average month is
 * stretched to a year, taxed, and what was already paid is taken off. A raise, a bonus or a
 * correction therefore sorts itself out over the following months, and the year ends right.
 */
public final class PayCalculator {
  private static final BigDecimal WEEKS_PER_MONTH = new BigDecimal(52).divide(new BigDecimal(12), 10, RoundingMode.HALF_UP);
  private static final BigDecimal WORKDAYS_PER_MONTH = WEEKS_PER_MONTH.multiply(new BigDecimal(5));

  private PayCalculator() {}

  public static Payslip calculate(PayInput in) {
    TaxYear tax = TaxYear.of(in.month());
    List<Line> earnings = new ArrayList<>();
    List<Line> deductions = new ArrayList<>();

    long basic = share(in.monthlySalary(), in.daysWorked(), in.daysInMonth());
    earnings.add(new Line("Basic salary", basic, in.daysWorked() == in.daysInMonth()
        ? "Your monthly salary"
        : "%d of %d days this month, on %s a month".formatted(in.daysWorked(), in.daysInMonth(), show(in.monthlySalary()))));

    long regular = basic, bonus = 0, untaxed = 0, taken = 0;
    BigDecimal hourly = hourlyRate(in.monthlySalary(), in.hoursPerWeek());
    for (Extra x : in.extras()) {
      switch (x.kind()) {
        case OVERTIME -> regular += earn(earnings, "Overtime", x, hourly, "1.5");
        case SUNDAY -> regular += earn(earnings, "Sunday work", x, hourly, "2");
        case UNPAID_LEAVE -> {
          long day = Money.round(BigDecimal.valueOf(in.monthlySalary()).divide(WORKDAYS_PER_MONTH, 10, RoundingMode.HALF_UP));
          long off = Math.min(regular, Money.times(day, x.quantity()));
          regular -= off;
          earnings.add(new Line("Unpaid leave", -off, "%s days at %s a day".formatted(plain(x.quantity()), show(day))));
        }
        case BONUS -> {
          bonus += x.cents();
          earnings.add(new Line(x.note(), x.cents(), "Taxed as a once-off, not as if you earn it every month"));
        }
        case REPAYMENT -> {
          untaxed += x.cents();
          earnings.add(new Line(x.note(), x.cents(), "Money you spent for work. Not taxed"));
        }
        case DEDUCTION -> {
          taken += x.cents();
          deductions.add(new Line(x.note(), x.cents(), "Taken after tax"));
        }
      }
    }

    long gross = regular + bonus;
    long retirement = Money.times(basic, in.retirementPercent().movePointLeft(2));
    if (retirement > 0) {
      deductions.addFirst(new Line("Retirement fund", retirement, "%s%% of basic salary. You pay no tax on this money now".formatted(plain(in.retirementPercent()))));
    }

    long credit = medicalCredit(tax, in.medicalMembers());
    long paye = paye(tax, in, regular, bonus, retirement, credit, deductions);
    long uif = Money.share(Math.min(gross, rand(tax.uifMonthlyCeiling())), 1, 100);
    deductions.add(new Line("UIF", uif, gross > rand(tax.uifMonthlyCeiling())
        ? "1%% of the first %s. Your employer pays the same".formatted(show(rand(tax.uifMonthlyCeiling())))
        : "1% of your pay. Your employer pays the same"));

    long net = gross + untaxed - retirement - paye - uif - taken;
    long sdl = share(gross, 1, 100);
    return new Payslip(List.copyOf(earnings), List.copyOf(deductions), gross, bonus, retirement, credit, paye, uif, net, uif, sdl, gross + untaxed + uif + sdl);
  }

  private static long paye(TaxYear tax, PayInput in, long regular, long bonus, long retirement, long credit, List<Line> out) {
    YearToDate was = in.before();
    int months = was.months() + 1;
    long grossSoFar = was.gross() + regular + bonus;
    long bonusSoFar = was.bonus() + bonus;
    // Contributions come off taxable pay up to 27.5% of it, and up to a yearly limit.
    long allowed = Math.min(was.retirement() + retirement, Math.min(share(grossSoFar, 275, 1000), share(rand(tax.retirementCap()), months, 12)));

    long yearly = share(Math.max(0, grossSoFar - bonusSoFar - allowed), 12, months);
    int age = tax.ageAtEnd(in.born());
    long onYear = yearlyTax(tax, yearly, age);
    long onBonus = yearlyTax(tax, yearly + bonusSoFar, age) - onYear;
    long credits = was.medicalCredit() + credit;
    long due = Math.max(0, share(onYear, months, 12) + onBonus - credits);
    // Too much paid earlier in the year comes back through smaller amounts, never as a negative tax.
    long now = Math.max(0, due - was.paye());

    StringBuilder why = new StringBuilder("At this rate you'd earn %s taxable in a year, and the tax on that is %s".formatted(show(yearly), show(onYear)));
    if (onBonus > 0) why.append(", plus %s on bonuses".formatted(show(onBonus)));
    why.append(". For %d %s that's %s".formatted(months, months == 1 ? "month" : "months", show(share(onYear, months, 12) + onBonus)));
    if (credits > 0) why.append(", less %s medical credit".formatted(show(credits)));
    if (was.paye() > 0) why.append(", less %s already paid".formatted(show(was.paye())));
    out.add(new Line("PAYE (income tax)", now, why.toString()));
    return now;
  }

  /** The published table, less the rebates for age. In cents. */
  public static long yearlyTax(TaxYear tax, long taxable, int age) {
    TaxYear.Bracket in = tax.brackets().getFirst();
    for (TaxYear.Bracket b : tax.brackets()) if (taxable > rand(b.above())) in = b;
    long before = rand(in.base()) + share(taxable - rand(in.above()), in.percent(), 100);
    long rebate = tax.primaryRebate() + (age >= 65 ? tax.secondaryRebate() : 0) + (age >= 75 ? tax.tertiaryRebate() : 0);
    return Math.max(0, before - rand(rebate));
  }

  public static long medicalCredit(TaxYear tax, int members) {
    return rand((long) Math.min(members, 2) * tax.medicalFirstTwo() + (long) Math.max(0, members - 2) * tax.medicalOthers());
  }

  public static BigDecimal hourlyRate(long monthlySalary, BigDecimal hoursPerWeek) {
    return BigDecimal.valueOf(monthlySalary).divide(hoursPerWeek.multiply(WEEKS_PER_MONTH), 10, RoundingMode.HALF_UP);
  }

  /** The salary that leaves at least {@code net} in the bank. Net never falls as salary rises, so halving finds it. */
  public static long salaryForNet(long net, java.util.function.LongUnaryOperator netOf) {
    long low = 0, high = Math.max(100, net);
    while (netOf.applyAsLong(high) < net) high = Math.multiplyExact(high, 2L);
    while (low < high) {
      long middle = (low + high) >>> 1;
      if (netOf.applyAsLong(middle) >= net) high = middle;
      else low = middle + 1;
    }
    return low;
  }

  private static long earn(List<Line> lines, String label, Extra x, BigDecimal hourly, String rate) {
    long cents = Money.round(hourly.multiply(new BigDecimal(rate)).multiply(x.quantity()));
    lines.add(new Line(label, cents, "%s hours at %s times your hourly rate of %s".formatted(plain(x.quantity()), rate, show(Money.round(hourly)))));
    return cents;
  }

  private static String plain(BigDecimal n) {
    return n.stripTrailingZeros().toPlainString();
  }
}
