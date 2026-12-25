package za.payroll;

import static org.junit.jupiter.api.Assertions.*;
import static za.payroll.engine.Money.rand;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import za.payroll.engine.*;
import za.payroll.engine.PayInput.*;

class PayCalculatorTest {
  static final LocalDate MARCH = LocalDate.of(2026, 3, 1), YOUNG = LocalDate.of(1990, 5, 5);
  static final TaxYear TAX = TaxYear.of(MARCH);

  static PayInput pay(LocalDate month, long salary, YearToDate before, Extra... extras) {
    return new PayInput(month, YOUNG, salary, new BigDecimal(40), 30, 30, BigDecimal.ZERO, 0, List.of(extras), before);
  }
  static YearToDate add(YearToDate y, Payslip p) {
    return new YearToDate(y.months() + 1, y.gross() + p.gross(), y.bonus() + p.bonus(), y.retirement() + p.retirement(), y.medicalCredit() + p.medicalCredit(), y.paye() + p.paye());
  }
  static Extra bonus(long rand) { return new Extra(Kind.BONUS, BigDecimal.ZERO, rand(rand), "Bonus"); }

  /** Each bracket's published base must equal the tax at the top of the one before, to the rand. */
  @Test void theTablesJoinUp() {
    for (int year : new int[] {2025, 2026}) {
      var tax = TaxYear.of(LocalDate.of(year, 6, 1));
      for (int i = 1; i < tax.brackets().size(); i++) {
        var low = tax.brackets().get(i - 1);
        var high = tax.brackets().get(i);
        double top = low.base() + (high.above() - low.above()) * low.percent() / 100.0;
        assertEquals(high.base(), top, 1.0, year + " bracket " + i);
      }
    }
  }

  @Test void nobodyPaysTaxAtThePublishedThresholds() {
    int[][] ages = {{40, 99_000}, {65, 153_250}, {75, 171_300}};
    for (int[] a : ages) {
      assertEquals(0, PayCalculator.yearlyTax(TAX, rand(a[1]), a[0]));
      assertTrue(PayCalculator.yearlyTax(TAX, rand(a[1] + 100), a[0]) > 0);
    }
  }

  @Test void aPlainMonthCheckedByHand() {
    // R30 000 a month is R360 000 a year: 44 118 + 26% of 114 900 = 73 992, less 17 820 = 56 172, a twelfth is 4 681.
    Payslip p = PayCalculator.calculate(pay(MARCH, rand(30_000), YearToDate.NONE));
    assertEquals(rand(4_681), p.paye());
    assertEquals(17_712, p.uif());
    assertEquals(rand(30_000) - rand(4_681) - 17_712, p.net());
    assertEquals(rand(300), p.employerSdl());
  }

  @Test void aBonusIsTaxedAtTheTopRateOnlyOnce() {
    var first = PayCalculator.calculate(pay(MARCH, rand(30_000), YearToDate.NONE, bonus(10_000)));
    assertEquals(rand(4_681 + 2_600), first.paye()); // 26% of the bonus
    var next = PayCalculator.calculate(pay(MARCH.plusMonths(1), rand(30_000), add(YearToDate.NONE, first)));
    assertEquals(rand(4_681), next.paye());
  }

  @Test void twelveMonthsAddUpToTheYearsTaxWhateverHappens() {
    var random = new Random(7);
    for (int round = 0; round < 500; round++) {
      var y = YearToDate.NONE;
      long salary = rand(random.nextInt(9_000, 200_000)), last = 0;
      for (int m = 0; m < 12; m++) {
        if (random.nextInt(5) == 0) salary = salary * random.nextInt(100, 130) / 100; // raises only: a cut late in the year is refunded by SARS
        var p = PayCalculator.calculate(pay(MARCH.plusMonths(m), salary, y, random.nextInt(6) == 0 ? new Extra[] {bonus(random.nextInt(50_000))} : new Extra[0]));
        y = add(y, p);
        last = p.paye();
      }
      long right = PayCalculator.yearlyTax(TAX, y.gross(), 36);
      assertTrue(last == 0 || Math.abs(right - y.paye()) <= 5, right + " but paid " + y.paye());
    }
  }

  @Test void everyPayslipAddsUp() {
    var random = new Random(11);
    for (int i = 0; i < 5_000; i++) {
      List<Extra> extras = new ArrayList<>();
      for (Kind k : Kind.values()) if (random.nextBoolean()) extras.add(new Extra(k, new BigDecimal(random.nextInt(1, 9)), rand(random.nextInt(1, 3_000)), k.name()));
      int days = random.nextInt(1, 31);
      var p = PayCalculator.calculate(new PayInput(MARCH, YOUNG, rand(random.nextInt(5_000, 300_000)), new BigDecimal(45), days, 30, new BigDecimal(random.nextInt(0, 28)), random.nextInt(6), extras, YearToDate.NONE));
      long in = p.earnings().stream().mapToLong(Payslip.Line::cents).sum(), out = p.deductions().stream().mapToLong(Payslip.Line::cents).sum();
      assertEquals(p.net(), in - out);
      assertTrue(p.paye() >= 0 && p.uif() >= 0 && p.uif() <= 17_712);
    }
  }

  @Test void overtimeMedicalRetirementAndAge() {
    var in = new PayInput(MARCH, LocalDate.of(1962, 2, 28).minusYears(1), rand(26_000), new BigDecimal(40), 30, 30, new BigDecimal("7.5"), 4,
        List.of(new Extra(Kind.OVERTIME, BigDecimal.TEN, 0, null), new Extra(Kind.SUNDAY, new BigDecimal(5), 0, null)), YearToDate.NONE);
    var p = PayCalculator.calculate(in);
    // 26 000 ÷ (40 × 52 ÷ 12) = R150 an hour.
    assertEquals(rand(2_250), p.earnings().get(1).cents());
    assertEquals(rand(1_500), p.earnings().get(2).cents());
    assertEquals(rand(1_950), p.retirement());
    assertEquals(rand(2 * 376 + 2 * 254), p.medicalCredit());
    // Taxable 27 800 × 12 = 333 600: 44 118 + 26% of 88 500 = 67 128, less both rebates 27 585 = 39 543, ÷ 12, less 1 260.
    assertEquals(203_525, p.paye());
  }

  @Test void theRetirementLimitIsRespected() {
    var in = new PayInput(MARCH, YOUNG, rand(200_000), new BigDecimal(40), 30, 30, new BigDecimal(27), 0, List.of(), YearToDate.NONE);
    // 54 000 goes in, but only 430 000 ÷ 12 = 35 833.33 comes off taxable pay.
    long yearly = (rand(200_000) - 3_583_333) * 12;
    assertEquals(PayCalculator.yearlyTax(TAX, yearly, 36) / 12.0, PayCalculator.calculate(in).paye(), 1);
  }

  @Test void findsTheSalaryForATakeHomeAmount() {
    java.util.function.LongUnaryOperator net = s -> PayCalculator.calculate(pay(MARCH, s, YearToDate.NONE)).net();
    for (long want : new long[] {rand(5_000), rand(25_000), rand(123_456)}) {
      long salary = PayCalculator.salaryForNet(want, net);
      assertTrue(net.applyAsLong(salary) >= want && net.applyAsLong(salary - 1) <= want);
      assertEquals(want, net.applyAsLong(salary), 1);
    }
  }

  @Test void refusesAYearWithoutTables() {
    assertThrows(IllegalArgumentException.class, () -> TaxYear.of(LocalDate.of(2027, 3, 1)));
    assertEquals(2027, TaxYear.of(LocalDate.of(2027, 2, 28)).year());
  }

  @Test void showsMoneyClearly() {
    assertEquals(List.of("R1 234 567.05", "-R12.00", "R0.99", "R100.00"), List.of(Money.show(123_456_705), Money.show(-1_200), Money.show(99), Money.show(10_000)));
  }
}
